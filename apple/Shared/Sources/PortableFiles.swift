import Foundation
import CryptoKit
import PDFKit

enum PortableFileProblem: Error { case conflictingFavorite }

/// Pure file work runs away from the main actor. Only URLs already granted
/// and imported into ReaderLibrary can be opened here.
struct BookFiles {
    let files: [String: URL]

    init(_ books: [ShelfTitle]) {
        files = Dictionary(books.compactMap { book in book.file.map { (book.id.comic, $0) } },
                           uniquingKeysWith: { first, _ in first })
    }

    func containsCopies(_ ids: Set<String>) -> Bool {
        ids.allSatisfy { id in
            guard let file = files[id], FileManager.default.fileExists(atPath: file.path) else { return false }
            return (try? ComicFile.regular(file)) == true
        }
    }

    private func digest(_ file: URL) throws -> String {
        guard try ComicFile.regular(file) else { throw CocoaError(.fileReadCorruptFile) }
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
            guard let file = files[point.id] else { throw CocoaError(.fileReadNoSuchFile) }
            if digests[point.id] == nil { digests[point.id] = try digest(file) }
            return try resolve(point, file: file, digest: digests[point.id])
        }
        value.local = try host.local?.map(annotate)
        value.pictures = try host.pictures?.map(annotate)
        return value
    }

    func forImport(_ host: BackupHost, favorites: Set<String> = []) throws
        -> ([String: String], [LocalPosition], [LocalPosition]) {
        let entries = (host.local ?? []) + (host.pictures ?? [])
        let wanted = Set(entries.compactMap(\.digest).filter { !$0.isEmpty })
        var names = [String: String]()
        var digests = [String: String]()
        if !wanted.isEmpty {
            let preferred = Set(entries.map(\.id))
            // Prefer a same-name copy, then a deterministic match by content.
            for name in files.keys.sorted(by: {
                if preferred.contains($0) != preferred.contains($1) { return preferred.contains($0) }
                return $0 < $1
            }) {
                if !preferred.contains(name), names.count == wanted.count { break }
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
            guard point.page > 0 else { throw CocoaError(.fileReadCorruptFile) }
            let name: String
            if let hash = point.digest, !hash.isEmpty {
                if digests[point.id] == hash { name = point.id }
                else if let match = names[hash] { name = match }
                else if files[point.id] != nil && favorites.contains(point.id) {
                    // Returning a bare filename here would star a different book.
                    throw PortableFileProblem.conflictingFavorite
                } else { return nil }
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
        guard try ComicFile.regular(file) else { throw CocoaError(.fileReadCorruptFile) }
        let id = file.lastPathComponent
        if file.pathExtension.lowercased() == "pdf" {
            guard let pdf = PDFDocument(url: file), !pdf.isLocked, pdf.pageCount > 0 else { throw CocoaError(.fileReadCorruptFile) }
            let index = ReaderPage.clamped(ReaderPage.index(point.page), count: pdf.pageCount)
            return LocalPosition(id: id, digest: digest, title: point.title, page: ReaderPage.number(index),
                                 total: pdf.pageCount, mode: point.mode)
        }
        let index = try ComicFile.index(file, key: point.pageKey ?? "", fallback: ReaderPage.index(point.page))
        guard index.pages.indices.contains(index.resume) else { throw CocoaError(.fileReadCorruptFile) }
        let page = index.pages[index.resume]
        return LocalPosition(id: id, digest: digest, title: point.title, page: ReaderPage.number(index.resume),
                             total: index.pages.count, pageKey: page.key, group: page.group, chapter: page.chapter,
                             mode: point.mode)
    }
}
