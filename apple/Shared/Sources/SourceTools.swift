import SwiftUI

struct SourcePreferences: View {
    let source: ManagedSource
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var settings: [SourceSetting]?
    @State private var savedSource: ManagedSource?
    @State private var executed: String?
    @State private var drafts: [String: String] = [:]

    var body: some View {
        Form {
            if store.state?.item(source.key) == (savedSource ?? source), source.enabled && source.builtin.isEmpty,
               store.state?.external == true {
                if store.state?.persistent != true {
                    Label("钥匙串不可用，源设置仅在本次会话有效。", systemImage: "key")
                }
                if let settings {
                    if settings.isEmpty {
                        Text("这个漫画源没有可用设置。")
                    } else {
                        ForEach(settings) { item in field(item) }
                    }
                }
                if job.problem != nil && settings == nil {
                    Button("重试", action: load)
                }
            } else {
                Text(SourceFailure("stale").message)
            }
        }
        .formStyle(.grouped)
        .disabled(job.busy)
        .navigationTitle("源设置")
        .safeAreaInset(edge: .bottom) { SourceStatusBar(job: job) }
        .onAppear(perform: load)
        .onDisappear { job.stop(); drafts.removeAll(); settings = nil }
    }

    @ViewBuilder private func field(_ item: SourceSetting) -> some View {
        switch item.type {
        case "switch":
            Toggle(item.title, isOn: Binding(get: { item.value == "true" }, set: {
                save(item, $0 ? "true" : "false")
            }))
        case "select":
            Picker(item.title, selection: Binding(get: {
                item.options.firstIndex { $0.value == item.value } ?? 0
            }, set: { index in
                if item.options.indices.contains(index) { save(item, item.options[index].value) }
            })) {
                ForEach(item.options.indices, id: \.self) { index in
                    Text(item.options[index].text).tag(index)
                }
            }.pickerStyle(.menu)
        case "input":
            Section(item.title) {
                TextField(item.title, text: Binding(get: { drafts[item.key] ?? item.value },
                                                    set: { drafts[item.key] = $0 }))
                    .autocorrectionDisabled()
                    .privacySensitive()
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    #endif
                Button("保存") { save(item, drafts[item.key] ?? item.value) }
                    .disabled((drafts[item.key] ?? item.value) == item.value)
                    .accessibilityLabel("保存" + item.title)
            }
        case "callback":
            Section(item.title) {
                Button(item.buttonText.isEmpty ? "执行" : item.buttonText) { save(item, "") }
                if executed == item.key { Label("操作已完成", systemImage: "checkmark.circle") }
            }
        default:
            EmptyView()
        }
    }

    private func load() {
        let current = savedSource ?? source
        job.send(SourceRequest(op: "settings", key: source.key, scriptDigest: source.scriptDigest,
                               sessionId: current.sessionId)) { (items: [SourceSetting]) in
            settings = items
        }
    }

    private func save(_ field: SourceSetting, _ input: String) {
        executed = nil
        var request = field.saving(input, in: source.key, digest: source.scriptDigest)
        request.sessionId = (savedSource ?? source).sessionId
        job.send(request) { (items: [SourceSetting]) in
            savedSource = store.state?.item(source.key)
            if field.type == "callback" { executed = field.key }
            drafts[field.key] = nil
            settings = items
        }
    }
}

struct SourceScriptEditor: View {
    let source: ManagedSource
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var original: String?
    @State private var draft = ""
    @State private var preview: SourcePreview?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: Space.item) {
            if store.state?.item(source.key) != source {
                Text(SourceFailure("stale").message)
            } else if let original {
                Text("标识需保持为 \(source.key)。保存前需确认允许访问的网站，更新会清除登录信息与授权。")
                    .font(ReadingFont.metadata)
                TextEditor(text: $draft)
                    .font(.system(.body, design: .monospaced))
                    .autocorrectionDisabled()
                    .privacySensitive()
                    .accessibilityLabel("漫画源脚本")
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    #endif
                SourcePrimary(title: "检查并保存", symbol: "checkmark") {
                    guard draft.utf8.count <= 4 * 1024 * 1024 else {
                        job.problem = SourceFailure("limit")
                        return
                    }
                    job.send(SourceRequest(op: "prepare", key: source.key, script: draft)) {
                        (review: SourcePreview) in preview = review
                    }
                }
                .disabled(original == draft || draft.isEmpty)
                .accessibilityIdentifier("source.edit.save")
            } else if job.problem != nil {
                Button("重试", action: load)
            }
            SourceActivity(job: job)
        }
        .padding(Space.inset)
        .disabled(job.busy)
        .onAppear { if original == nil { load() } }
        .onDisappear(perform: job.stop)
        .navigationDestination(isPresented: Binding(get: { preview != nil }, set: { if !$0 { preview = nil } })) {
            if let preview {
                SourceReview(preview: preview, script: true) { dismiss() }.navigationTitle("确认修改")
            }
        }
    }

    private func load() {
        job.send(SourceRequest(op: "script", key: source.key, scriptDigest: source.scriptDigest)) { (result: SourceScript) in
            original = result.script
            draft = result.script
        }
    }
}

struct SourceUpdateList: View {
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var updates: SourceUpdates?
    @State private var preview: SourcePreview?

    var body: some View {
        List {
            if let updates {
                let available = updates.items.filter { entry in
                    guard let installed = store.state?.item(entry.key), installed.builtin.isEmpty,
                          installed.url == entry.url else { return false }
                    return entry.newer(than: installed)
                }
                if !updates.failed.isEmpty {
                    Label("有 \(updates.failed.count) 个漫画源检查失败。", systemImage: "exclamationmark.triangle")
                }
                if available.isEmpty {
                    Text(updates.failed.isEmpty ? "所有漫画源均为最新版本。" : "已检查的漫画源暂无更新。")
                } else {
                    Section("可用更新") {
                        ForEach(available, id: \.key) { entry in
                            Button {
                                let request = SourceRequest(op: "prepare", key: entry.key, url: entry.url,
                                                            minimum: entry.version)
                                job.send(request) { (value: SourcePreview) in preview = value }
                            } label: {
                                VStack(alignment: .leading, spacing: Space.tight) {
                                    Text(entry.name).font(ReadingFont.title)
                                    Text("更新到 \(entry.version)").font(ReadingFont.metadata)
                                }
                            }
                        }
                    }
                }
            }
            Button("重新检查", action: check)
        }
        .safeAreaInset(edge: .bottom) { SourceStatusBar(job: job) }
        .disabled(job.busy)
        .onAppear { if updates == nil { check() } }
        .onDisappear(perform: job.stop)
        .navigationDestination(isPresented: Binding(get: { preview != nil }, set: { if !$0 { preview = nil } })) {
            if let preview {
                SourceReview(preview: preview, script: true) { self.preview = nil }
                    .navigationTitle("更新漫画源")
            }
        }
    }

    private func check() {
        job.send(SourceRequest(op: "updates")) { (response: SourceUpdates) in updates = response }
    }
}
