import SwiftUI
import UniformTypeIdentifiers

/// Native presentation on phone, tablet and desktop. Glass is reserved for
/// actions. The source list and credentials use the system's opaque forms.
struct SourceSheet<Content: View>: View {
    let title: String
    @ViewBuilder let content: () -> Content
    @ObservedObject private var transfer = LibraryTransfer.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            content()
                .navigationTitle(LocalizedStringKey(title))
                #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("关闭") { dismiss() }.keyboardShortcut(.cancelAction)
                            .disabled(transfer.applying)
                    }
                }
        }
        #if os(macOS)
        .frame(minWidth: 440, idealWidth: 560, minHeight: 400, idealHeight: 540)
        #endif
    }
}

struct SourceActivity: View {
    @ObservedObject var job: SourceJob

    var body: some View {
        if job.busy {
            ProgressView("正在处理")
        } else if let issue = job.problem {
            Label(issue.message, systemImage: "exclamationmark.triangle")
                .accessibilityIdentifier("source.problem")
        }
    }
}

struct SourceStatusBar: View {
    @ObservedObject var job: SourceJob

    var body: some View {
        if job.busy || job.problem != nil {
            SourceActivity(job: job).padding(Space.inset)
                .frame(maxWidth: .infinity).background(ReadingColors.surface)
        }
    }
}

struct SourcePrimary: View {
    let title: String
    let symbol: String
    let action: () -> Void
    @Environment(\.opaqueControls) private var opaque

    private var button: some View {
        Button(action: action) { Label(title, systemImage: symbol) }
            .controlSize(.large)
    }

    var body: some View {
        #if compiler(>=6.2)
        if #available(iOS 26, macOS 26, *), !opaque {
            button.buttonStyle(.glassProminent)
        } else {
            button.buttonStyle(.borderedProminent)
        }
        #else
        button.buttonStyle(.borderedProminent)
        #endif
    }
}

struct SourceManager<Local: View>: View {
    @ViewBuilder let local: () -> Local
    @ObservedObject private var store = SourceStore.shared
    @State private var adding = false
    @State private var updates = false
    @State private var selected: ManagedSource?

    var body: some View {
        List {
            if let state = store.state {
                Section {
                    if state.items.isEmpty {
                        Label("暂无漫画源", systemImage: "globe").font(ReadingFont.title)
                        local()
                    }
                    SourcePrimary(title: "添加漫画源", symbol: "plus") { adding = true }
                        .accessibilityIdentifier("source.add")
                    if state.external, state.items.contains(where: { $0.builtin.isEmpty && !$0.url.isEmpty }) {
                        Button { updates = true } label: {
                            Label("检查更新", systemImage: "arrow.triangle.2.circlepath")
                        }.accessibilityIdentifier("source.updates")
                    }
                } footer: {
                    if !state.external { Text("这个版本仅支持内置漫画源。") }
                }
                if !state.items.isEmpty {
                    Section("已安装") {
                        ForEach(state.items) { source in
                            Button { selected = source } label: {
                                HStack(spacing: Space.item) {
                                    VStack(alignment: .leading, spacing: Space.tight) {
                                        Text(source.name).font(ReadingFont.title)
                                        Text(summary(source, active: source.key == state.selected))
                                            .font(ReadingFont.metadata).foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Image(systemName: "chevron.forward").foregroundStyle(.secondary)
                                        .accessibilityHidden(true)
                                }
                                .frame(minHeight: Metric.target).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("source.detail." + source.key)
                        }
                    }
                }
                if !state.persistent {
                    Label("钥匙串不可用，登录状态仅保留到本次退出应用。", systemImage: "key")
                        .foregroundStyle(.secondary)
                }
            } else if store.unavailable {
                Text(SourceFailure("storage").message)
                Button("重试", action: store.open)
                local()
            } else {
                ProgressView("正在打开漫画源")
            }
        }
        .sheet(isPresented: $adding) {
            SourceSheet(title: "添加漫画源") { SourceAdd() }
        }
        .sheet(isPresented: $updates) {
            SourceSheet(title: "检查更新") { SourceUpdateList() }
        }
        .sheet(item: $selected) { source in
            SourceSheet(title: source.name) { SourceDetail(key: source.key) }
        }
    }

    private func summary(_ source: ManagedSource, active: Bool) -> String {
        var parts = [source.version]
        if !source.enabled { parts.append("已停用") }
        else if active { parts.append("发现页使用中") }
        if source.canLogin { parts.append(source.logged ? "已登录" : "未登录") }
        return parts.joined(separator: " · ")
    }
}

struct SourceDetail: View {
    let key: String
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var removal: ManagedSource?
    @State private var login = false
    @State private var update: SourcePreview?
    @State private var editing: ManagedSource?
    @State private var verification: String?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Form {
            if let state = store.state, let source = state.item(key) {
                Section {
                    LabeledContent("标识", value: source.key)
                    LabeledContent("版本", value: source.version)
                    Toggle("启用漫画源", isOn: toggle("enable", source.enabled, source))
                        .accessibilityIdentifier("source.enable")
                    if state.selected == key {
                        Label("发现页使用中", systemImage: "checkmark")
                    } else {
                        Button("在发现页使用") { job.change(SourceRequest(op: "select", key: key, scriptDigest: source.scriptDigest)) }
                            .disabled(!source.enabled)
                    }
                }
                if !source.ranking.isEmpty {
                    Section {
                        Toggle("允许排行榜使用此漫画源", isOn: toggle("grant", source.granted, source))
                            .disabled(!source.enabled)
                            .accessibilityIdentifier("source.grant")
                    } footer: {
                        Text("允许后，发现页可向此源请求榜单。关闭后将停止该源的榜单请求。")
                    }
                } else {
                    Text("这个漫画源没有排行榜。").foregroundStyle(.secondary)
                }
                if state.external && source.builtin.isEmpty {
                    Section {
                        NavigationLink {
                            SourcePreferences(source: source)
                        } label: {
                            Label("源设置", systemImage: "slider.horizontal.3")
                        }.accessibilityIdentifier("source.settings")
                        Button { editing = source } label: {
                            Label("编辑脚本", systemImage: "square.and.pencil")
                        }.accessibilityIdentifier("source.edit")
                    }.disabled(!source.enabled)
                }
                if source.canLogin || source.logged {
                    Section("账号") {
                        if source.logged && !store.expired.contains(key) {
                            if source.canLogin {
                                Button("切换账号") { login = true }.disabled(!source.enabled)
                                    .accessibilityIdentifier("source.switchAccount")
                            }
                            Button("退出登录", role: .destructive) {
                                verification = nil
                                job.change(SourceRequest(op: "logout", key: key, scriptDigest: source.scriptDigest,
                                                         sessionId: source.sessionId))
                            }.accessibilityIdentifier("source.logout")
                        } else {
                            Button(store.expired.contains(key) ? "重新登录" : "登录") { login = true }.disabled(!source.enabled)
                                .accessibilityIdentifier("source.login")
                        }
                    }
                }
                Section {
                    Button("测试连接") {
                        verification = nil
                        job.send(SourceRequest(op: "probe", key: key, scriptDigest: source.scriptDigest)) { (result: SourceComic) in
                            verification = result.title.isEmpty ? "连接成功" : "连接成功 · " + result.title
                        }
                    }.disabled(!source.enabled)
                    if let verification { Label(verification, systemImage: "checkmark.circle") }
                    if state.external && source.builtin.isEmpty && !source.url.isEmpty {
                        Button("检查更新") {
                            verification = nil
                            job.send(SourceRequest(op: "prepare", key: key, url: source.url)) { (preview: SourcePreview) in
                                if SourceEntry.isNewer(preview.version, than: source.version) {
                                    update = preview
                                } else {
                                    verification = "已是最新版本。"
                                }
                            }
                        }
                    }
                    SourceActivity(job: job)
                }
                if !source.origins.isEmpty {
                    Section("允许访问的网站") {
                        ForEach(source.origins, id: \.self) { Text($0).textSelection(.enabled) }
                    }
                }
                Section {
                    Button("删除漫画源", role: .destructive) { removal = source }
                        .accessibilityIdentifier("source.remove")
                }
            } else {
                Text("漫画源已删除。")
            }
        }
        .formStyle(.grouped)
        .disabled(job.busy)
        .onDisappear(perform: job.stop)
        .onChange(of: store.state?.item(key)) { _ in verification = nil }
        .confirmationDialog("删除漫画源及其登录信息和授权？", isPresented: Binding(
            get: { removal != nil }, set: { if !$0 { removal = nil } }
        ), titleVisibility: .visible, presenting: removal) { source in
            Button("删除", role: .destructive) {
                job.change(SourceRequest(op: "remove", key: key, scriptDigest: source.scriptDigest)) { dismiss() }
            }
        }
        .sheet(isPresented: $login) {
            SourceSheet(title: "登录") { SourceLogin(key: key) }
        }
        .sheet(item: $editing) { source in
            SourceSheet(title: "编辑脚本") { SourceScriptEditor(source: source) }
        }
        .sheet(item: $update) { preview in
            SourceSheet(title: "检查更新") { SourceReview(preview: preview, script: true) { update = nil } }
        }
    }

    private func toggle(_ op: String, _ value: Bool, _ source: ManagedSource) -> Binding<Bool> {
        Binding(get: { value }, set: { job.change(SourceRequest(op: op, key: key, scriptDigest: source.scriptDigest, value: .flag($0))) })
    }
}

private struct SourceAdd: View {
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var server = ""
    @State private var address = ""
    @State private var catalog = PreferenceCenter.shared.model.catalog
    @State private var picking = false
    @State private var script = false
    @State private var preview: SourcePreview?
    @State private var entries: [SourceEntry]?
    @State private var filter = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Form {
            if let entries {
                catalogList(entries)
            } else {
                Section("内置漫画源") {
                    Button("xkcd") { prepare(SourceRequest(op: "prepare", builtin: "xkcd")) }
                        .accessibilityIdentifier("source.xkcd")
                    addressField("Komga 服务器", text: $server)
                    Button("添加 Komga") {
                        prepare(SourceRequest(op: "prepare", builtin: "komga", server: clean(server)))
                    }.disabled(clean(server).isEmpty)
                }
                if store.state?.external == true {
                    Section("漫画源目录") {
                        Button("Venera 原版") { load("official") }
                        Button("社区目录") { load("community") }
                        addressField("自定义目录地址", text: $catalog)
                        Button("浏览自定义目录") { load(clean(catalog)) }.disabled(clean(catalog).isEmpty)
                    }
                    Section("从脚本添加") {
                        addressField("脚本地址", text: $address)
                        Button("检查脚本") {
                            prepare(SourceRequest(op: "prepare", url: clean(address)))
                        }.disabled(clean(address).isEmpty)
                        Button("从文件导入…") { picking = true }
                    }
                }
            }
        }
        .formStyle(.grouped)
        .disabled(job.busy)
        .safeAreaInset(edge: .bottom) { SourceStatusBar(job: job) }
        .onDisappear(perform: job.stop)
        .fileImporter(isPresented: $picking, allowedContentTypes: [.javaScript, .plainText]) { result in
            guard case .success(let url) = result else { job.problem = SourceFailure("storage"); return }
            script = true
            job.start({
                let request = try await Task.detached { try SourceRequest.read(url) }.value
                try Task.checkCancellation()
                return try await store.perform(request) as SourcePreview
            }) { preview = $0 }
        }
        .navigationDestination(isPresented: Binding(get: { preview != nil }, set: { if !$0 { preview = nil } })) {
            if let preview {
                SourceReview(preview: preview, script: script) { dismiss() }
                    .navigationTitle(preview.update ? "更新漫画源" : "添加漫画源")
            }
        }
    }

    private func catalogList(_ entries: [SourceEntry]) -> some View {
        let matches = entries.filter { filter.isEmpty || $0.name.localizedStandardContains(filter)
            || $0.key.localizedStandardContains(filter) }
        return Section {
            Button("返回添加方式") { self.entries = nil; job.stop() }
            TextField("搜索目录", text: $filter)
            if matches.isEmpty { Text("没有找到漫画源。") }
            ForEach(Array(matches.enumerated()), id: \.offset) { _, entry in
                let installed = store.state?.item(entry.key)
                let newer = installed.map { entry.newer(than: $0) } ?? false
                Button {
                    prepare(SourceRequest(op: "prepare", key: entry.key, url: entry.url, minimum: entry.version))
                } label: {
                    VStack(alignment: .leading, spacing: Space.tight) {
                        Text(entry.name).font(ReadingFont.title)
                        Text(entry.version + " · " + (installed == nil ? "安装" : newer ? "更新" : "已安装"))
                            .font(ReadingFont.metadata)
                    }
                }
                .disabled(installed != nil && !newer)
            }
        }
    }

    private func addressField(_ title: String, text: Binding<String>) -> some View {
        TextField(title, text: text, prompt: Text(title + " · https://…"))
            .autocorrectionDisabled()
            #if os(iOS)
            .textInputAutocapitalization(.never).keyboardType(.URL)
            #endif
    }

    private func clean(_ address: String) -> String {
        address.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func load(_ address: String) {
        filter = ""
        job.send(SourceRequest(op: "catalog", url: address)) { (items: [SourceEntry]) in entries = items }
    }

    private func prepare(_ request: SourceRequest) {
        script = request.builtin == nil
        job.send(request) { (value: SourcePreview) in preview = value }
    }
}

struct SourceReview: View {
    let preview: SourcePreview
    let script: Bool
    let done: () -> Void
    @State private var origins: String
    @StateObject private var job = SourceJob()

    init(preview: SourcePreview, script: Bool, done: @escaping () -> Void) {
        self.preview = preview
        self.script = script
        self.done = done
        _origins = State(initialValue: preview.origins.joined(separator: "\n"))
    }

    var body: some View {
        Form {
            Section {
                Text(preview.name).font(ReadingFont.title)
                LabeledContent("标识", value: preview.key)
                LabeledContent("版本", value: preview.version)
                if preview.update {
                    Label("更新会清除原有的登录信息与授权。", systemImage: "arrow.triangle.2.circlepath")
                }
                if script {
                    Label("脚本可访问你提供给它的登录信息，并与下列网站通信。请仅安装你信任的脚本。",
                          systemImage: "exclamationmark.triangle")
                }
            }
            Section("允许访问的网站") {
                if script {
                    TextField("每行一个 HTTPS 站点", text: $origins, axis: .vertical)
                        .autocorrectionDisabled().lineLimit(2...8)
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        #endif
                } else {
                    ForEach(preview.origins, id: \.self) { Text($0).textSelection(.enabled) }
                }
            }
            Section {
                SourcePrimary(title: preview.update ? "确认更新" : "确认添加", symbol: "checkmark") {
                    let sites = origins.split(whereSeparator: \.isNewline)
                        .map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
                    guard sites.count <= 64, sites.allSatisfy(WebsiteScope.validOrigin) else {
                        job.problem = SourceFailure("invalid_origin")
                        return
                    }
                    job.change(SourceRequest(op: "commit", ticket: preview.ticket, origins: script ? sites : nil),
                               done: done)
                }.accessibilityIdentifier("source.confirm")
                SourceActivity(job: job)
            }
        }
        .formStyle(.grouped)
        .disabled(job.busy)
        .onDisappear(perform: job.stop)
    }
}
