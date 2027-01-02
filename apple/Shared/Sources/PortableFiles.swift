import Foundation
import ReVeneraCore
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

    func unchanged(_ expected: [String: String]) -> Bool {
        expected.allSatisfy { name, hash in
            guard let file = files[name] else { return false }
            return (try? digest(file)) == hash
        }
    }

    func forExport(_ host: BackupHost) throws -> BackupHost {
        var names = [String: String]()
        var hashes = [String: String]()
        for point in (host.local ?? []) + (host.pictures ?? []) where names[point.id] == nil {
            guard let file = files[point.id] else { throw CocoaError(.fileReadNoSuchFile) }
            names[point.id] = point.id
            hashes[point.id] = try digest(file)
        }
        return try resolve(host, names: names, hashes: hashes)
    }

    struct Review {
        let mapping, fingerprints: [String: String]
        let local, pictures: [LocalPosition]
        let missing: Bool
    }

    func forImport(_ host: BackupHost, favorites: Set<String> = [], hints: [String: String] = [:]) throws -> Review {
        let points = (host.local ?? []) + (host.pictures ?? [])
        var entries = points.map { BackupCopy(id: $0.id, digest: $0.digest ?? "") }
        entries += favorites.map { BackupCopy(id: $0, digest: "") }
        entries += hints.map { BackupCopy(id: $0.key, digest: $0.value) }
        var copies = files.keys.map { BackupCopy(id: $0, digest: "") }
        var mapping = [String: String]()
        var hashes = [String: String]()
        var missing = false
        while true {
            let plan = backupCopyPlan(entries: entries, copies: copies)
            if plan.fingerprint.isEmpty {
                for (entry, target) in zip(entries, plan.targets) {
                    guard target >= 0 else {
                        if favorites.contains(entry.id), files[entry.id] != nil {
                            throw PortableFileProblem.conflictingFavorite
                        }
                        missing = true
                        continue
                    }
                    let name = copies[Int(target)].id
                    mapping[entry.id] = name
                    hashes[name] = copies[Int(target)].digest
                }
                break
            }
            for target in plan.fingerprint {
                try Task.checkCancellation()
                let id = copies[Int(target)].id
                guard let file = files[id] else { throw CocoaError(.fileReadNoSuchFile) }
                copies[Int(target)] = BackupCopy(id: id, digest: try digest(file))
            }
        }
        let result = try resolve(host, names: mapping, hashes: hashes)
        return Review(mapping: mapping, fingerprints: hashes, local: result.local ?? [],
                      pictures: result.pictures ?? [], missing: missing)
    }

    // One archive index per book, even for a large set of picture bookmarks.
    private func resolve(_ host: BackupHost, names: [String: String], hashes: [String: String]) throws -> BackupHost {
        let points = (host.local ?? []) + (host.pictures ?? [])
        var resolved = [LocalPosition?](repeating: nil, count: points.count)
        let groups = Dictionary(grouping: points.indices) { points[$0].id }
        for (id, indices) in groups {
            try Task.checkCancellation()
            guard let name = names[id] else { continue }
            guard let file = files[name], try ComicFile.regular(file) else { throw CocoaError(.fileReadNoSuchFile) }
            let pages: [ComicIndex.Page]
            let count: Int
            if file.pathExtension.lowercased() == "pdf" {
                guard let pdf = PDFDocument(url: file), !pdf.isLocked else { throw CocoaError(.fileReadCorruptFile) }
                pages = []
                count = pdf.pageCount
            } else {
                pages = try ComicFile.index(file).pages
                count = pages.count
            }
            let entries = indices.map {
                BackupPageRef(key: points[$0].pageKey ?? "", page: Int32(clamping: points[$0].page))
            }
            let targets = backupPages(keys: pages.map(\.key), total: Int32(clamping: count), entries: entries)
            for (i, target) in zip(indices, targets) {
                guard target >= 0 else { throw CocoaError(.fileReadCorruptFile) }
                let page = pages.isEmpty ? nil : pages[Int(target)]
                resolved[i] = LocalPosition(id: name, digest: hashes[name], title: points[i].title,
                                            page: Int(target) + 1, total: count, pageKey: page?.key,
                                            group: page?.group, chapter: page?.chapter, mode: points[i].mode)
            }
        }
        let localCount = host.local?.count ?? 0
        var result = host
        if host.local != nil { result.local = resolved.prefix(localCount).compactMap { $0 } }
        if host.pictures != nil { result.pictures = resolved.dropFirst(localCount).compactMap { $0 } }
        return result
    }
}
