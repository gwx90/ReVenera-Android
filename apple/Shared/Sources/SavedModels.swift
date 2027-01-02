import Foundation
import ReVeneraCore

struct SavedBookID: Encodable {
    let key, id: String
    init(_ item: BrowseIdentity) { key = item.source; id = item.comic }
}

struct ExportedFolder: Decodable { let content: String }

struct SavedLibrary: Decodable {
    let revision: Int
    let folders: [String]
    let order: String
    let favorites: [SavedFavorite]
    let pictures: [SavedPicture]
    let downloads: [SavedDownload]
    let cacheBytes: Int
    var failures: Int?
    var insert: String?
    var imported: String?
    var added: Int?
    var queuedJobs: [String]?

    func inFolder(_ folder: String) -> [SavedFavorite] {
        if !folder.isEmpty { return favorites.filter { $0.folder == folder } }
        var seen = Set<BrowseIdentity>()
        return favorites.filter { seen.insert($0.book.identity).inserted }
    }

    func containing(_ book: BrowseBook) -> [String] {
        favorites.filter { $0.book.identity == book.identity }.map(\.folder)
    }

    func offline(_ book: BrowseBook, chapter: BrowseChapter? = nil) -> SavedDownload? {
        downloads.first {
            job in job.complete && job.book.identity == book.identity && (chapter.map { job.chapter.matches($0) } ?? true)
        }
    }

    func picture(_ book: BrowseBook, chapter: BrowseChapter, page: Int) -> SavedPicture? {
        let candidates = pictures.filter { $0.page == page && $0.book.identity == book.identity }
        guard let index = readerBookmark(keys: candidates.map { $0.chapter.positionKey }, saved: chapter.positionKey)
        else { return nil }
        return candidates[Int(index)]
    }

    // A folder-scoped check can flag one copy while another is read or
    // isn't being followed. Do not drop that update when combining folders.
    func following(in folder: String) -> [SavedFavorite] {
        let entries = favorites.filter { $0.following && (folder.isEmpty || $0.folder == folder) }
        guard folder.isEmpty else { return entries }
        var seen = Set<BrowseIdentity>()
        return [true, false].flatMap { unread in
            entries.filter { $0.updated == unread && seen.insert($0.book.identity).inserted }
        }
    }

    func unread(in folder: String) -> [SavedFavorite] { following(in: folder).filter(\.updated) }

    var updates: [SavedFavorite] { unread(in: "") }

    var pending: [SavedDownload] {
        let waiting = downloads.filter { $0.status == "queued" }
        guard let queuedJobs else { return waiting }
        var byID = Dictionary(waiting.map { ($0.job, $0) }, uniquingKeysWith: { item, _ in item })
        return queuedJobs.compactMap { byID.removeValue(forKey: $0) }
    }

    var queued: SavedDownload? { pending.first }
}

struct ArchiveChoices: Decodable {
    struct Item: Decodable, Identifiable {
        let id, title, description: String
    }
    let items: [Item]
    let scriptDigest: String

    func enqueue(_ item: Item, book: BrowseBook) -> SourceRequest {
        SourceRequest(op: "enqueue", scriptDigest: scriptDigest, book: book, archive: item.id)
    }
}

struct SavedFavorite: Decodable {
    let book: BrowseBook
    let folder: String
    let updated, following: Bool
    let latest: String

    func move(to destination: String, copy: Bool = false) -> SourceRequest {
        SourceRequest(op: "favorite", book: book, folder: destination, copy: copy, from: folder)
    }

    var removal: SourceRequest {
        SourceRequest(op: "unfavorite", key: book.key, id: book.id, folder: folder)
    }
}

struct SavedPicture: Decodable {
    let book: BrowseBook
    let chapter: BrowseChapter
    let page: Int
    let cover: String

    var removal: SourceRequest {
        SourceRequest(op: "removePicture", key: book.key, page: page, id: book.id, chapter: .info(chapter))
    }
}

struct SavedDownload: Decodable, Identifiable {
    let job: String
    let book: BrowseBook
    let chapter: BrowseChapter
    let status, error: String
    let done, total, bytes: Int
    var archive: Bool?
    var totalBytes: Int?

    var id: String { job }
    var complete: Bool { status == "complete" && total > 0 && done == total }

    func command(_ op: String) -> SourceRequest { SourceRequest(op: op, job: job) }
}

struct RemoteFolders: Decodable {
    struct Folder: Decodable, Identifiable {
        let id, title: String
        let selected: Bool
    }
    let folders: [Folder]
    let multiple, canCreate, canDelete, canModify: Bool
    let allId: String?
}

struct RemoteSaved: Decodable { let saved: Bool }

extension BrowseChapter {
    // A chapter may be renamed and two volumes can use the same id.
    func matches(_ other: Self) -> Bool { positionKey == other.positionKey }
}

extension BrowseBook {
    var local: Bool { key == "@local" }
    func readRequest(visit: UUID = UUID()) -> SourceRequest {
        SourceRequest(op: "read", key: key, id: id, visit: visit.uuidString)
    }

    func matches(_ search: String, origin: String) -> Bool {
        let term = search.trimmingCharacters(in: .whitespacesAndNewlines)
        return term.isEmpty || ([title, subtitle, origin] + tags).contains { $0.localizedStandardContains(term) }
    }
}
