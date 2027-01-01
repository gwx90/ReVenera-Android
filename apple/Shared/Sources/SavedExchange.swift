import SwiftUI
import UniformTypeIdentifiers

struct SavedFile: FileDocument {
    static let readableContentTypes: [UTType] = [.json, .png, .jpeg]
    let data: Data

    init(_ data: Data) { self.data = data }

    init(configuration: ReadConfiguration) throws {
        guard let bytes = configuration.file.regularFileContents else { throw SourceFailure("storage") }
        data = bytes
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }

    static func readFolder(_ url: URL) throws -> String {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let properties = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        guard properties.isRegularFile == true, properties.isSymbolicLink != true else { throw SourceFailure("storage") }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let limit = 16 * 1024 * 1024
        let bytes = try handle.read(upToCount: limit + 1) ?? Data()
        guard bytes.count <= limit else { throw SourceFailure("limit") }
        guard let json = String(data: bytes, encoding: .utf8) else { throw SourceFailure("invalid_arguments") }
        return json
    }
}

struct FolderExchange: ViewModifier {
    @Binding var importing: Bool
    @Binding var exporting: String?
    @Binding var selected: String
    @State private var document: SavedFile?
    @State private var saving = false
    @State private var message: String?

    func body(content: Content) -> some View {
        content
            .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { result in
                Task {
                    do {
                        let url = try result.get()
                        let json = try await Task.detached { try SavedFile.readFolder(url) }.value
                        let response = try await SavedStore.shared.apply(SourceRequest(op: "importFolder", content: json))
                        if let name = response.imported { selected = name }
                    } catch { report(error) }
                }
            }
            .onChange(of: exporting) { folder in
                guard let folder else { return }
                Task {
                    do {
                        let request = SourceRequest(op: "exportFolder", folder: folder)
                        let reply: ExportedFolder = try await SourceStore.shared.perform(request)
                        document = SavedFile(Data(reply.content.utf8))
                        saving = true
                    } catch { report(error) }
                    exporting = nil
                }
            }
            .fileExporter(isPresented: $saving, document: document, contentType: .json, defaultFilename: "ReVenera-收藏") { result in
                if case .failure(let error) = result { report(error) }
                document = nil
            }
            .alert("无法交换收藏夹", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("好") {}
            } message: { Text(message ?? "") }
    }

    private func report(_ error: Error) {
        if let error = error as? CocoaError, error.code == .userCancelled { return }
        message = (error as? SourceFailure)?.message ?? "请选择不超过 16 MiB 的收藏夹 JSON 文件，并检查文件权限。"
    }
}

struct FavoriteTransfer: View {
    let folder: String
    @ObservedObject private var store = SavedStore.shared
    @StateObject private var job = SourceJob()
    @Environment(\.dismiss) private var dismiss
    @State private var destination = ""
    @State private var copy = false
    @State private var selected = Set<BrowseIdentity>()

    var body: some View {
        List {
            if let library = store.value {
                let targets = library.folders.filter { $0 != folder }
                let current = targets.contains(destination) ? destination : targets.first ?? ""
                let rows = library.inFolder(folder)
                let selectedBooks = rows.filter { selected.contains($0.book.identity) }
                Section {
                    Picker("目标文件夹", selection: Binding(get: { current }, set: { destination = $0 })) {
                        ForEach(targets, id: \.self) { Text($0).tag($0) }
                    }.pickerStyle(.menu)
                    Picker("操作", selection: $copy) {
                        Text("移动").tag(false)
                        Text("复制").tag(true)
                    }.pickerStyle(.segmented)
                    Button("确定（\(selectedBooks.count)）") {
                        let books = selectedBooks.map { SavedBookID($0.book.identity) }
                        let request = SourceRequest(op: "transfer", folder: current, copy: copy, from: folder, books: books)
                        job.start({ try await store.apply(request) }) { _ in dismiss() }
                    }.disabled(current.isEmpty || selectedBooks.isEmpty || job.busy)
                    SourceActivity(job: job)
                }
                Section(folder) {
                    Button(selectedBooks.count == rows.count ? "取消全选" : "全选") {
                        selected = selectedBooks.count == rows.count ? [] : Set(rows.map { $0.book.identity })
                    }
                    ForEach(rows, id: \.book.identity) { row in
                        let id = row.book.identity
                        Toggle(row.book.title + " · " + (row.book.local ? "本地漫画" : row.book.key),
                               isOn: Binding(get: { selected.contains(id) }, set: { value in
                            if value { selected.insert(id) } else { selected.remove(id) }
                        }))
                    }
                }
            }
        }
    }
}
