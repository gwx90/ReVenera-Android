import SwiftUI
import UniformTypeIdentifiers

struct MigrationSettings: View {
    @ObservedObject var library: ReaderLibrary
    @ObservedObject private var settings = PreferenceCenter.shared
    @ObservedObject private var transfer = LibraryTransfer.shared
    @State private var plan: RestorePlan?
    @State private var opening = false
    @State private var writing = false
    @State private var document: SavedFile?
    @State private var busy = false
    @State private var notice: String?
    @State private var session = WebDAVSession()
    @State private var pushing = false

    private var excluded: [String] { settings.model.excluded }
    private var webAddress: String { session.address.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var etag: String? { session.etag(excluding: excluded) }

    var body: some View {
        Form {
            Section {
                if busy || transfer.applying { ProgressView("正在处理书库") }
                if let notice { Text(LocalizedStringKey(notice)).accessibilityIdentifier("backup.notice") }
                Button("导出备份") {
                    run {
                        let json = try await transfer.export(library, excluding: excluded)
                        document = SavedFile(Data(json.utf8))
                        writing = true
                    }
                }.accessibilityIdentifier("backup.export")
                Button("导入备份") { opening = true }.accessibilityIdentifier("backup.open")
                #if DEBUG && targetEnvironment(simulator)
                if let fixture {
                    Button("导出到测试目录") {
                        run {
                            let text = try await transfer.export(library, excluding: excluded)
                            try Data(text.utf8).write(to: fixture, options: .atomic)
                            notice = "已导出"
                        }
                    }.accessibilityIdentifier("backup.test.save")
                    Button("读取测试目录") { inspect(fixture) }.accessibilityIdentifier("backup.test.load")
                }
                #endif
            } footer: {
                Text("ReVenera JSON 最大 16 MiB，未加密。请妥善保管。漫画原件、离线正文、账号、脚本和本机授权不会导出。")
            }
            Section {
                include("阅读历史与页码", key: "history")
                include("本地收藏夹", key: "favorites")
                include("图片收藏", key: "pictures")
                include("下载计划", key: "downloads")
                include("阅读模式、启动页与主题", key: "preferences")
            } header: { Text("导入、导出与同步范围") } footer: {
                Text("导入前请将本地漫画副本加入书库。图片过多时可关闭图片收藏后重试。")
            }
            remote
        }
        .formStyle(.grouped)
        .disabled(busy || transfer.applying)
        .fileImporter(isPresented: $opening, allowedContentTypes: [.json]) { result in
            do { inspect(try result.get()) } catch { report(error) }
        }
        .fileExporter(isPresented: $writing, document: document, contentType: .json, defaultFilename: "ReVenera") { result in
            document = nil
            switch result {
            case .success: notice = "已导出备份。"
            case let .failure(error): report(error)
            }
        }
        .onChange(of: excluded) { _ in session.invalidate() }
        .onChange(of: library.books) { _ in session.invalidate() }
        .onChange(of: session.generation) { _ in pushing = false }
        .sheet(item: $plan, onDismiss: { session.dismiss() }) { plan in
            SourceSheet(title: "确认恢复") {
                RestoreConfirmation(plan: plan, library: library) { text in
                    session.applied(plan.id, excluding: excluded)
                    self.plan = nil
                    notice = text
                }
            }.interactiveDismissDisabled(transfer.applying)
        }
        .alert(LocalizedStringKey(etag == nil ? "新建远程备份？" : "替换远程备份？"), isPresented: $pushing) {
            Button(LocalizedStringKey(etag == nil ? "新建" : "替换"), role: .destructive) { push() }
            Button("取消", role: .cancel) { session.invalidate() }
        } message: {
            Text("远程文件将包含所选数据，系统不会自动合并未导入的远程内容。")
        }
    }

    private func include(_ label: LocalizedStringKey, key: String) -> some View {
        Toggle(label, isOn: Binding(get: { !excluded.contains(key) }, set: { enabled in
            var set = Set(excluded)
            if enabled { set.remove(key) } else { set.insert(key) }
            session.invalidate()
            settings.model.excluded = set.sorted()
        }))
    }

    private var remote: some View {
        Section {
            Group {
                TextField("HTTPS 文件地址", text: $session.address)
                TextField("用户名", text: $session.user)
                SecureField("密码或应用专用密码", text: $session.password)
            }
            .autocorrectionDisabled()
            #if os(iOS)
            .textInputAutocapitalization(.never)
            #endif
            Group {
                Button("拉取并预览") { pull() }
                Button(LocalizedStringKey(etag == nil ? "上传为新文件" : "更新远程备份")) { pushing = true }
            }
            .disabled(!ReaderPreferences.validCatalog(webAddress) || settings.model.offline)
        } header: { Text("WebDAV") } footer: {
            Text("请输入完整 HTTPS 文件地址。密码仅本次使用。替换前须拉取并成功合并全部远程数据，服务器需支持强 ETag。更改地址、账号、密码或同步范围后请重新拉取。")
        }
    }

    private func inspect(_ url: URL) {
        session.invalidate()
        run {
            let data = try await Task.detached { try SavedFile.readFolder(url) }.value
            plan = try await transfer.prepare(data, for: library, excluding: excluded)
        }
    }

    private func pull() {
        let generation = session.begin()
        let scope = excluded
        let request = SourceRequest(op: "syncPull", url: webAddress, username: session.user, password: session.password)
        run {
            let result: BackupText = try await SourceStore.shared.perform(request)
            let review = try await transfer.prepare(result.content, for: library, excluding: scope, remote: true)
            guard generation == session.generation, scope == excluded else { throw SourceFailure("conflict") }
            session.preview(request: generation, id: review.id, etag: result.etag, excluding: scope,
                            complete: review.complete, copies: review.requiredCopies)
            plan = review
        }
    }

    private func push() {
        let scope = excluded
        let required = session.requiredCopies
        let target = SourceRequest(op: "syncPush", url: webAddress, username: session.user,
                                   password: session.password, exclude: scope, etag: etag ?? "")
        // Spend the approval once, including when export or PUT fails.
        let generation = session.begin()
        run {
            var request = target
            request.content = try await transfer.export(library, excluding: scope)
            let files = BookFiles(library.books)
            let present = await Task.detached { files.containsCopies(required) }.value
            guard generation == session.generation, scope == excluded, present,
                  required.isSubset(of: BookFiles(library.books).files.keys) else { throw SourceFailure("conflict") }
            let _: RemoteVersion = try await SourceStore.shared.perform(request)
            notice = "远程备份已保存。"
        }
    }

    private func run(_ task: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        notice = nil
        Task {
            defer { busy = false }
            do { try await task() } catch { report(error) }
        }
    }

    private func report(_ error: Error) {
        if let error = error as? CocoaError, error.code == .userCancelled { return }
        if case PortableFileProblem.conflictingFavorite = error {
            notice = "同名漫画内容不同。请先导入正确的副本，或关闭本地收藏夹选项后重试。"
            return
        }
        switch (error as? SourceFailure)?.code {
        case "conflict":
            session.invalidate()
            notice = "远程文件已存在或已更改，请重新拉取并确认。"
        case "limit": notice = "备份超出限制，请减少数据范围或排除图片收藏。"
        case "invalid_arguments", "unsupported": notice = "备份格式或版本不受支持，请选择 ReVenera 书库 JSON 文件。"
        default: notice = (error as? SourceFailure)?.message ?? "无法访问备份，请检查文件权限和可用空间。"
        }
    }

    #if DEBUG && targetEnvironment(simulator)
    private var fixture: URL? {
        guard let value = ProcessInfo.processInfo.environment["REVENERA_TRANSFER_TEST"],
              let id = UUID(uuidString: value), ProcessInfo.processInfo.environment["REVENERA_ARCHIVE_TEST"] != nil
        else { return nil }
        return FileManager.default.temporaryDirectory.appendingPathComponent("Transfer-" + id.uuidString + ".json")
    }
    #endif
}

private struct RestoreConfirmation: View {
    let plan: RestorePlan
    let library: ReaderLibrary
    let complete: (String) -> Void
    @ObservedObject private var transfer = LibraryTransfer.shared
    @State private var problem: String?

    var body: some View {
        let totals = plan.preview.summary
        List {
            Section {
                if let problem { Text(LocalizedStringKey(problem)) }
                else {
                    Button("确认合并书库") { restore() }
                        .disabled(transfer.applying).accessibilityIdentifier("backup.apply")
                }
                if transfer.applying { ProgressView("正在恢复") }
            } footer: {
                Text("同一作品使用备份中的进度。保留其他书目和已下载章节，新加入的下载任务保持暂停。")
            }
            Section("将要导入") {
                LabeledContent("匹配的本地记录", value: "\(plan.local.count) / \(totals.local)")
                LabeledContent("在线章节进度", value: "\(totals.online)")
                if totals.online > 0 {
                    Text("在线进度按分卷和章节合并。相同章节使用备份页码，其他章节保留。只有摘要的记录需打开作品详情后匹配目录。")
                        .font(ReadingFont.note).foregroundStyle(.secondary)
                }
                LabeledContent("收藏夹", value: "\(totals.folders)")
                LabeledContent("收藏作品", value: "\(totals.favorites)")
                LabeledContent("图片收藏", value: "\(totals.pictures)")
                LabeledContent("下载任务", value: "\(totals.downloads)")
                if let count = plan.preview.androidOnly, count > 0 {
                    Text("有 \(count) 本书的 Android 旧版已读标记或章序号无法移植，请保留原备份。")
                }
                if let skipped = plan.preview.skipped, skipped > 0 {
                    LabeledContent("不在所选范围内或重复的项目", value: "\(skipped)")
                }
                if plan.preview.host.preferences != nil { Label("含阅读与外观偏好", systemImage: "gear") }
                if plan.missingCopies {
                    Text("缺少本地漫画副本，请先将副本加入书库再恢复。")
                }
                if plan.omittedRemoteData {
                    Text("部分远程数据将被跳过，无法覆盖原文件。请检查传输范围和重复项，或上传为新文件。")
                }
                if plan.unmatched > 0 {
                    Text("有 \(plan.unmatched) 条进度或书签尚未匹配文件，导入漫画后请重新恢复。")
                }
            }
            if !plan.local.isEmpty {
                Section("本地位置") {
                    ForEach(plan.local.indices, id: \.self) { i in
                        let point = plan.local[i]
                        Text([point.id, point.group ?? "", point.chapter ?? "", "第 \(point.page) 页"]
                            .filter { !$0.isEmpty }.joined(separator: " · "))
                    }
                }
            }
        }
    }

    private func restore() {
        Task {
            do {
                try await transfer.apply(plan, to: library)
                complete(plan.complete ? "恢复完成，可以从上次阅读的位置继续。" : "已合并匹配的记录。其余数据请在补齐副本或调整范围后重新导入。")
            } catch {
                problem = (error as? SourceFailure)?.code == "conflict"
                    ? "预览后书库发生了变化。请关闭并重新预览。"
                    : "恢复失败，已保留原有进度。请检查文件和存储空间。"
            }
        }
    }
}
