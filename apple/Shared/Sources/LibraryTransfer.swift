import Foundation
import CryptoKit
import PDFKit

/// Pure file work runs away from the main actor. Only URLs already granted
/// and imported into ReaderLibrary can be opened here.
private struct BookFiles {
    let files: [String: URL]

    init(_ books: [ShelfTitle]) {
        files = Dictionary(books.compactMap { book in book.file.map { (book.id.comic, $0) } },
                           uniquingKeysWith: { first, _ in first })
    }

    private func digest(_ file: URL) throws -> String {
        guard try ComicFile.regular(file) else { throw SourceFailure("storage") }
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        var hash = SHA256()
        while let bytes = try handle.read(upToCount: 256 * 1024), !bytes.isEmpty {
            try Task.checkCancellation()
            hash.update(data: bytes)
        }
        return Data(hash.finalize()).lowercaseHex
    }

    func forExport(_ host: BackupHost) throws -> BackupHost {
        var value = host
        var digests = [String: String]()
        func annotate(_ point: LocalPosition) throws -> LocalPosition {
            guard let file = files[point.id] else { throw SourceFailure("stale") }
            if digests[point.id] == nil { digests[point.id] = try digest(file) }
            return try resolve(point, file: file, digest: digests[point.id])
        }
        value.local = try host.local?.map(annotate)
        value.pictures = try host.pictures?.map(annotate)
        return value
    }

    func forImport(_ host: BackupHost) throws -> ([String: String], [LocalPosition], [LocalPosition]) {
        let entries = (host.local ?? []) + (host.pictures ?? [])
        let wanted = Set(entries.compactMap(\.digest).filter { !$0.isEmpty })
        var names = [String: String]()
        var digests = [String: String]()
        if !wanted.isEmpty {
            let preferred = Set(entries.map(\.id))
            for name in files.keys.sorted(by: { preferred.contains($0) && !preferred.contains($1) }) {
                guard let file = files[name] else { continue }
                if let hash = try? digest(file), wanted.contains(hash) {
                    digests[name] = hash
                    if names[hash] == nil { names[hash] = name }
                }
                try Task.checkCancellation()
            }
        }
        var mapping = [String: String]()
        func match(_ point: LocalPosition) throws -> LocalPosition? {
            guard point.page > 0 else { throw SourceFailure("invalid_arguments") }
            let name: String
            if let hash = point.digest, !hash.isEmpty {
                if digests[point.id] == hash { name = point.id }
                else if let match = names[hash] { name = match }
                else { return nil }
            } else { name = point.id }
            guard let file = files[name] else { return nil }
            if name != point.id { mapping[point.id] = name }
            return try resolve(point, file: file, digest: point.digest)
        }
        let local = try host.local?.compactMap(match) ?? []
        let pictures = try host.pictures?.compactMap(match) ?? []
        return (mapping, local, pictures)
    }

    private func resolve(_ point: LocalPosition, file: URL, digest: String?) throws -> LocalPosition {
        guard try ComicFile.regular(file) else { throw SourceFailure("storage") }
        let id = file.lastPathComponent
        if file.pathExtension.lowercased() == "pdf" {
            guard let pdf = PDFDocument(url: file), !pdf.isLocked, pdf.pageCount > 0 else { throw SourceFailure("storage") }
            return LocalPosition(id: id, digest: digest, title: point.title, page: min(pdf.pageCount, point.page),
                                 total: pdf.pageCount, mode: point.mode)
        }
        let index = try ComicFile.index(file, key: point.pageKey ?? "", fallback: point.page - 1)
        guard index.pages.indices.contains(index.resume) else { throw SourceFailure("storage") }
        let page = index.pages[index.resume]
        return LocalPosition(id: id, digest: digest, title: point.title, page: index.resume + 1,
                             total: index.pages.count, pageKey: page.key, group: page.group, chapter: page.chapter,
                             mode: point.mode)
    }
}

struct RestorePlan: Identifiable {
    let id = UUID()
    let content: String
    let excluded: [String]
    let preview: BackupPreview
    let mapping: [String: String]
    let local, pictures: [LocalPosition]
    let previousLocal, previousPictures: [LocalPosition]
    let previousOnline: [OnlinePosition]
    let previousBooks: [ShelfTitle]
    let previousPreferences: ReaderPreferences

    var unmatched: Int {
        (preview.host.local?.count ?? 0) - local.count + (preview.host.pictures?.count ?? 0) - pictures.count
    }
}

@MainActor
final class LibraryTransfer: ObservableObject {
    static let shared = LibraryTransfer()
    @Published private(set) var applying = false

    func export(_ library: ReaderLibrary, excluding: [String]) async throws -> String {
        let settings = PreferenceCenter.shared.model
        let prefs = !excluding.contains("preferences")
        let history = !excluding.contains("history")
        let positions = library.localPositions.map { point in
            var point = point
            let key = BrowseIdentity(source: "@local", comic: point.id).preferenceID
            if prefs, let option = settings.works[key] {
                point.mode = option.over(settings.options(.global)).mode
            }
            return point
        }
        let online = BrowseHistory.shared.value.positions
        let host = BackupHost(local: history ? positions : nil,
                              pictures: excluding.contains("pictures") ? nil : library.localPictures,
                              online: history ? online : nil, preferences: prefs ? settings.portable : nil)
        let files = BookFiles(library.books)
        let result = try await Task.detached { try files.forExport(host) }.value
        let request = SourceRequest(op: "backupExport", host: result, exclude: excluding)
        let data: BackupText = try await SourceStore.shared.perform(request)
        return data.content
    }

    func prepare(_ content: String, for library: ReaderLibrary, excluding: [String]) async throws -> RestorePlan {
        let request = SourceRequest(op: "backupInspect", content: content, exclude: excluding)
        let preview: BackupPreview = try await SourceStore.shared.perform(request)
        let books = library.books
        let files = BookFiles(books)
        let (mapping, local, pictures) = try await Task.detached { try files.forImport(preview.host) }.value
        return RestorePlan(content: content, excluded: excluding, preview: preview, mapping: mapping,
                           local: local, pictures: pictures, previousLocal: library.localPositions,
                           previousPictures: library.localPictures, previousOnline: BrowseHistory.shared.value.positions,
                           previousBooks: books, previousPreferences: PreferenceCenter.shared.model)
    }

    func apply(_ plan: RestorePlan, to library: ReaderLibrary) async throws {
        let settings = PreferenceCenter.shared
        let history = BrowseHistory.shared
        guard !applying, library.books == plan.previousBooks, settings.model == plan.previousPreferences,
              history.value.positions == plan.previousOnline, library.localPositions == plan.previousLocal,
              library.localPictures == plan.previousPictures else { throw SourceFailure("conflict") }
        applying = true
        defer { applying = false }
        let rollback = try library.mergePositions(plan.local, marks: plan.pictures)
        let previous = history.value
        let host = plan.preview.host
        if let online = host.online { history.value.merge(positions: online) }
        var updated = settings.model
        if let prefs = host.preferences { updated.merge(prefs) }
        if !plan.excluded.contains("preferences") {
            for position in plan.local where position.mode != nil {
                let key = BrowseIdentity(source: "@local", comic: position.id).preferenceID
                var layer = updated.layer(.work(key))
                layer.apply(mode: position.mode)
                updated.set(.work(key), to: layer)
            }
        }
        settings.model = updated
        do {
            let request = SourceRequest(op: "backupApply", content: plan.content, exclude: plan.excluded,
                                        localMap: plan.mapping, revision: plan.preview.revision)
            try await SavedStore.shared.apply(request)
        } catch {
            rollback()
            history.value = previous
            settings.model = plan.previousPreferences
            throw error
        }
    }
}
