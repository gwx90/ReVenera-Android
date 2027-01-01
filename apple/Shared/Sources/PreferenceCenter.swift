import CryptoKit
import SwiftUI

extension BrowseIdentity {
    var preferenceID: String {
        let data = Data("\(source.utf8.count):\(source)\(comic)".utf8)
        return Data(SHA256.hash(data: data)).lowercaseHex
    }
}

@MainActor
final class PreferenceCenter: ObservableObject {
    static let shared = PreferenceCenter()
    let defaults: UserDefaults
    @Published var model: ReaderPreferences {
        didSet {
            if let data = try? JSONEncoder().encode(model) { defaults.set(data, forKey: "reader.preferences.v1") }
            if oldValue.cache != model.cache { BrowseImages.shared.resize(to: model.cache) }
            if oldValue.parallel != model.parallel { SavedStore.shared.reschedule() }
        }
    }

    init() {
        var storage = UserDefaults.standard
        #if DEBUG && os(macOS)
        if ReaderReview.enabled || MacReview.enabled { storage = ReaderReview.defaults }
        #elseif DEBUG && targetEnvironment(simulator)
        let env = ProcessInfo.processInfo.environment
        if let raw = env["REVENERA_ARCHIVE_TEST"] ?? env["REVENERA_PDF_TEST"], let id = UUID(uuidString: raw),
           let isolated = UserDefaults(suiteName: "PreferenceReview-" + id.uuidString) { storage = isolated }
        #endif
        defaults = storage
        if let data = storage.data(forKey: "reader.preferences.v1"),
           let decoded = try? JSONDecoder().decode(ReaderPreferences.self, from: data) {
            model = decoded
        } else {
            var migrated = ReaderPreferences()
            if let old = storage.string(forKey: "comic.readingFlow"), ReadingFlow(rawValue: old) != nil {
                migrated.global.flow = old
            }
            migrated.global.paired = storage.object(forKey: "comic.paired") as? Bool
            migrated.global.fitWidth = storage.object(forKey: "pdf.fitWidth") as? Bool
            model = migrated
        }
    }

    func field<T>(_ scope: PreferenceScope, _ key: WritableKeyPath<ReadingOption, T?>, fallback: T) -> Binding<T> {
        Binding(get: { self.model.options(scope)[keyPath: key] ?? fallback }, set: { new in
            var layer = self.model.layer(scope)
            layer[keyPath: key] = new
            self.model.set(scope, to: layer)
        })
    }

    var locale: Locale {
        guard model.language == "system" else { return Locale(identifier: model.language) }
        #if DEBUG
        if CommandLine.arguments.contains("-freshScene") { return Locale(identifier: "zh-Hans") }
        #if os(macOS)
        if ReaderReview.enabled || MacReview.enabled { return Locale(identifier: "zh-Hans") }
        #endif
        #endif
        return .autoupdatingCurrent
    }

    // LocalAuthentication and UserNotifications receive plain strings. They
    // cannot see the SwiftUI environment's per-window locale.
    func systemMessage(_ key: String) -> String {
        let localized = model.language == "system" ? nil :
            Bundle.main.path(forResource: model.language, ofType: "lproj").flatMap(Bundle.init(path:))
        return (localized ?? .main).localizedString(forKey: key, value: key, table: nil)
    }

    var colorScheme: ColorScheme? {
        #if DEBUG
        if CommandLine.arguments.contains("-reviewDark") { return .dark }
        #endif
        switch model.theme {
        case "dark": return .dark
        case "light": return .light
        default: return nil
        }
    }

    var tint: Color? {
        switch model.tint {
        case "blue": return .blue
        case "green": return .green
        case "indigo": return .indigo
        case "red": return .red
        case "orange": return .orange
        default: return nil
        }
    }
}

struct ReadingSettings: View {
    let scope: PreferenceScope
    @ObservedObject private var settings = PreferenceCenter.shared

    var body: some View {
        Form {
            Section {
                Picker("阅读方向", selection: settings.field(scope, \.flow, fallback: ReadingFlow.forward.rawValue)) {
                    ForEach(ReadingFlow.allCases, id: \.self) { Text(LocalizedStringKey($0.rawValue)).tag($0.rawValue) }
                }.pickerStyle(.menu).accessibilityIdentifier("preferences.flow")
                flag("双页显示", \.paired)
                flag("PDF 适应页宽", \.fitWidth)
                flag("点击边缘翻页", \.turnOnTap)
                flag("反向点击翻页", \.reverseTap).disabled(settings.model.options(scope).turnOnTap != true)
                flag("双击缩放", \.doubleZoom)
                flag("显示页码", \.showNumber)
            } footer: {
                Text("单本设置优先，其余选项依次使用此设备和全局值。连续滚动与双页仅用于本地归档。")
            }
            Section {
                Button("重置此层设置", role: .destructive) { settings.model.clear(scope) }
                    .disabled(settings.model.layer(scope) == ReadingOption())
                    .accessibilityIdentifier("preferences.reset")
            }
        }
        .formStyle(.grouped)
    }

    private func flag(_ label: LocalizedStringKey, _ key: WritableKeyPath<ReadingOption, Bool?>) -> some View {
        Toggle(label, isOn: settings.field(scope, key, fallback: false))
            .accessibilityValue(settings.model.options(scope)[keyPath: key] == true ? Text("开") : Text("关"))
    }
}

struct PreferenceLinks: View {
    let library: ReaderLibrary
    @ObservedObject private var settings = PreferenceCenter.shared

    var body: some View {
        Section("偏好设置") {
            NavigationLink { discovery.navigationTitle("发现与外观") } label: {
                Label("发现与外观", systemImage: "paintpalette")
            }.accessibilityIdentifier("preferences.display")
            NavigationLink { ReadingSettings(scope: .global).navigationTitle("全局阅读") } label: {
                Label("全局阅读", systemImage: "text.book.closed")
            }.accessibilityIdentifier("preferences.global")
            NavigationLink { ReadingSettings(scope: .device).navigationTitle("此设备阅读") } label: {
                Label("此设备阅读", systemImage: "display")
            }.accessibilityIdentifier("preferences.device")
            NavigationLink { NetworkSettings().navigationTitle("网络与存储") } label: {
                Label("网络与存储", systemImage: "network")
            }.accessibilityIdentifier("preferences.network")
            NavigationLink { PrivacySettings().navigationTitle("隐私与安全") } label: {
                Label("隐私与安全", systemImage: "lock.shield")
            }.accessibilityIdentifier("preferences.privacy")
            NavigationLink { MigrationSettings(library: library).navigationTitle("备份与同步") } label: {
                Label("备份与同步", systemImage: "arrow.triangle.2.circlepath")
            }.accessibilityIdentifier("preferences.backup")
        }
        Section("关于") {
            LabeledContent("ReVenera", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")
            Link("项目与更新", destination: URL(string: "https://github.com/gwx90/ReVenera-Android/releases")!)
            Link("软件许可", destination: URL(string: "https://github.com/gwx90/ReVenera-Android/blob/main/LICENSE")!)
        }
    }

    private var discovery: some View {
        Form {
            Section("启动与外观") {
                Picker("启动页", selection: $settings.model.start) {
                    Text("首页").tag("home")
                    Text("收藏").tag("favorites")
                    Text("发现").tag("explore")
                    Text("分类").tag("categories")
                    Text("本地漫画").tag("library")
                    Text("阅读历史").tag("history")
                    Text("追更").tag("follow")
                }.accessibilityIdentifier("preferences.start")
                Picker("应用语言", selection: $settings.model.language) {
                    Text("跟随系统").tag("system")
                    Text(verbatim: "简体中文").tag("zh-Hans")
                    Text(verbatim: "繁體中文").tag("zh-Hant")
                    Text(verbatim: "English").tag("en")
                }
                Picker("颜色模式", selection: $settings.model.theme) {
                    Text("跟随系统").tag("system")
                    Text("浅色").tag("light")
                    Text("深色").tag("dark")
                }
                Picker("主题色", selection: $settings.model.tint) {
                    Text("默认").tag("default")
                    Text("蓝色").tag("blue")
                    Text("绿色").tag("green")
                    Text("靛蓝").tag("indigo")
                    Text("红色").tag("red")
                    Text("橙色").tag("orange")
                }
            }
            Section("发现") {
                Toggle("简洁列表", isOn: $settings.model.compact)
                Toggle("显示收藏状态", isOn: $settings.model.showFavorites)
                Toggle("显示阅读状态", isOn: $settings.model.showHistory)
                Toggle("默认倒序显示章节", isOn: $settings.model.reverse)
                Picker("默认搜索语言", selection: $settings.model.filterLanguage) {
                    Text("不限").tag("")
                    Text("中文").tag("zh")
                    Text("英语").tag("en")
                    Text("日语").tag("ja")
                }
                TextField("漫画屏蔽词，每行一个", text: $settings.model.blocked, axis: .vertical)
                TextField("评论屏蔽词，每行一个", text: $settings.model.hiddenComments, axis: .vertical)
            }
        }.formStyle(.grouped)
    }
}

private struct NetworkSettings: View {
    @ObservedObject private var settings = PreferenceCenter.shared
    @ObservedObject private var sources = SourceStore.shared
    @ObservedObject private var store = SavedStore.shared
    @StateObject private var job = SourceJob()
    @State private var catalog = ""

    var body: some View {
        Form {
            Section {
                Toggle("离线模式", isOn: Binding(get: { settings.model.offline },
                                               set: { change(offline: $0, timeout: settings.model.timeout) }))
                    .accessibilityIdentifier("preferences.offline")
                Picker("请求超时", selection: Binding(get: { settings.model.timeout },
                                                    set: { change(offline: settings.model.offline, timeout: $0) })) {
                    ForEach([5, 10, 20, 30], id: \.self) { Text("\($0) 秒").tag($0) }
                }
                SourceActivity(job: job)
            } footer: {
                Text("离线时仅打开本机内容和已下载章节。代理和 DNS 使用系统设置。")
            }.disabled(job.busy || sources.state == nil)
            Section("下载与缓存") {
                Stepper("同时下载 \(settings.model.parallel) 章", value: $settings.model.parallel, in: 1...4)
                Stepper("图片内存上限 \(settings.model.cache) MiB", value: $settings.model.cache, in: 8...128, step: 8)
                Button("清除图片缓存") { store.send(SourceRequest(op: "clearCache")) }
                SavedStatus()
            }
            if sources.state?.external == true {
                Section {
                    TextField("HTTPS 漫画源目录地址", text: $catalog)
                        .autocorrectionDisabled()
                    Button("保存目录") { settings.model.catalog = catalog }
                        .disabled(!catalog.isEmpty && !ReaderPreferences.validCatalog(catalog))
                } footer: { Text("留空可恢复默认。请勿输入带登录信息或查询参数的地址。") }
            }
        }
        .formStyle(.grouped)
        .onAppear { catalog = settings.model.catalog }
    }

    private func change(offline: Bool, timeout: Int) {
        let request = SourceRequest(op: "networkOptions", offline: offline, timeout: timeout)
        job.send(request) { (response: NetworkPolicy) in
            settings.model.offline = response.offline
            settings.model.timeout = response.timeout
            store.reschedule()
        }
    }
}

struct WorkReadingButton: View {
    let book: BrowseBook
    @State private var open = false

    var body: some View {
        Button { open = true } label: { Label("单本阅读设置", systemImage: "book.closed") }
            .accessibilityIdentifier("preferences.work")
            .sheet(isPresented: $open) {
                SourceSheet(title: book.title) { ReadingSettings(scope: .work(book.identity.preferenceID)) }
            }
    }
}
