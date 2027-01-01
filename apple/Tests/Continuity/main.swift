import Foundation
#if canImport(ImageIO)
import ImageIO
#endif

// Each command owns exactly one temporary profile, in a fresh process. A
// previous-version process only sends requests understood by the B3 shelf.
let step = CommandLine.arguments[1]
let root = URL(fileURLWithPath: CommandLine.arguments[2], isDirectory: true)
let live = root.lastPathComponent == "live"
let key = live ? "xkcd" : "f5_a"
let comic = live ? "614" : "007"
let expected = root.appendingPathComponent("reference")
let progress = root.appendingPathComponent("position")
let source = try SourceClient(directory: root, external: !live, vaultKey: Data())

func digest(_ data: Data) -> Data {
    #if canImport(CryptoKit)
    return BrowsePreferences.fingerprint(data)
    #else
    // Linux builds of this host have Foundation but no CryptoKit.
    let hash = Process(), input = Pipe(), output = Pipe()
    hash.executableURL = URL(fileURLWithPath: "/usr/bin/sha256sum")
    hash.standardInput = input
    hash.standardOutput = output
    try! hash.run()
    input.fileHandleForWriting.write(data)
    input.fileHandleForWriting.closeFile()
    let line = output.fileHandleForReading.readDataToEndOfFile()
    hash.waitUntilExit()
    precondition(hash.terminationStatus == 0)
    return Data(positionHex: String(decoding: line.prefix(64), as: UTF8.self))!
    #endif
}

func history() throws -> BrowsePreferences {
    BrowsePreferences(saved: try Data(contentsOf: progress), digest: digest)
}

func policy(offline: Bool) throws {
    let policy: NetworkPolicy = try source.perform(SourceRequest(op: "networkOptions", offline: offline, timeout: 20))
    precondition(policy.offline == offline && policy.timeout == 20)
}

func page(_ detail: BrowseDetail, chapter: BrowseChapter, offline: Bool) throws -> Data {
    let op = offline ? "offlinePages" : "pages"
    let pages: BrowsePages = try source.perform(SourceRequest(op: op, key: key, id: comic,
        chapter: .id(chapter.id), group: chapter.group))
    precondition(pages.images.count == (live ? 1 : 2))
    let reference = pages.images.last!
    precondition(reference.hasPrefix("offline:") == offline && detail.book.key == key)
    let response: BrowseImage = try source.perform(SourceRequest(op: "image", key: key, url: reference))
    let bytes = Data(base64Encoded: response.bytes)!
    precondition(bytes.starts(with: [137, 80, 78, 71]))
    #if canImport(ImageIO)
    let file = CGImageSourceCreateWithData(bytes as CFData, nil)!
    let image = CGImageSourceCreateImageAtIndex(file, 0, nil)!
    precondition(image.width > 0 && image.height > 0)
    #endif
    return bytes
}

func paused() throws -> SavedDownload {
    let previous: SavedLibrary = try source.perform(SourceRequest(op: "library"))
    let job = previous.downloads[0]
    precondition(job.status == "paused" && job.done == 1 && job.chapter.group == "下卷")
    precondition(previous.inFolder("旅途").first?.book.identity == job.book.identity)
    return job
}

func finish(_ job: String) throws {
    let done: SavedLibrary = try source.perform(SourceRequest(op: "step", job: job))
    precondition(done.downloads[0].complete)
    let _: SavedLibrary = try source.perform(SourceRequest(op: "clearCache"))
}

switch step {
case "seed", "online":
    if live { try policy(offline: false) }
    let fixture = URL(fileURLWithPath: "../protocol/source/v1/browse.js")
    let request = live ? SourceRequest(op: "prepare", builtin: key) : try SourceRequest.read(fixture)
    let preview: SourcePreview = try source.perform(request)
    let state: SourceState = try source.perform(SourceRequest(op: "commit", ticket: preview.ticket))
    precondition(state.external == !live && state.selected == key)
    let search: BrowsePage = try source.perform(SourceRequest(op: "feed", key: key, kind: "search",
        keyword: live ? comic : "风", options: live ? [] : ["forward"], page: 1))
    precondition(search.comics.first?.id == comic)
    let detail: BrowseDetail = try source.perform(SourceRequest(op: "detail", key: key, id: comic))
    if live { precondition(detail.book.title == "Woodpecker" && detail.author == "Randall Munroe") }
    let chapter = detail.chapters.last!
    let bytes = try page(detail, chapter: chapter, offline: false)
    try bytes.write(to: expected)
    var reader = BrowsePreferences(digest: digest)
    reader.record(detail.book.identity, chapter: chapter, page: live ? 0 : 1)
    try reader.encoded!.write(to: progress)
    let _: SavedLibrary = try source.perform(SourceRequest(op: "folder", folder: "旅途"))
    let _: SavedLibrary = try source.perform(SourceRequest(op: "favorite", book: detail.book,
        chapters: detail.chapters, folder: "旅途"))
    let start: SavedLibrary = try source.perform(SourceRequest(op: "enqueue", book: detail.book, chapters: [chapter]))
    let id = start.downloads[0].job
    if live {
        try finish(id)
        print("Store profile searched and downloaded xkcd 614 (\(bytes.count) bytes).")
    } else {
        let _: SavedLibrary = try source.perform(SourceRequest(op: "step", job: id))
        let _: SavedLibrary = try source.perform(SourceRequest(op: "pause", job: id))
        _ = try paused()
        print("Previous process left the second grouped chapter half downloaded.")
    }
case "upgrade":
    let prior = try paused()
    let _: SavedLibrary = try source.perform(SourceRequest(op: "resume", job: prior.job))
    try finish(prior.job)
    let original = try history()
    let text: BackupText = try source.perform(SourceRequest(op: "backupExport", host: BackupHost(online: original.positions)))
    let destination = try SourceClient(directory: root.appendingPathComponent("new"), external: false, vaultKey: Data())
    let inspection: BackupPreview = try destination.perform(SourceRequest(op: "backupInspect", content: text.content))
    let detail: BrowseDetail = try source.perform(SourceRequest(op: "detail", key: key, id: comic))
    var restored = BrowsePreferences(digest: digest)
    restored.merge(positions: inspection.host.online ?? [])
    let mark = restored.last(in: detail)
    precondition(mark?.index == 1 && mark?.page == 1 && inspection.host.online?.first?.page == 2)
    let merged: SavedLibrary = try destination.perform(SourceRequest(op: "backupApply", content: text.content,
        revision: inspection.revision))
    let state: SourceState = try destination.perform(SourceRequest(op: "state"))
    precondition(state.items.isEmpty && merged.downloads.first?.status == "paused")
    precondition(merged.inFolder("旅途").first?.book.identity == prior.book.identity)
    print("New process resumed the B3 job and transferred the plan without any source grants.")
case "offline":
    try policy(offline: true)
    let saved: SavedLibrary = try source.perform(SourceRequest(op: "library"))
    let favorite = saved.inFolder("旅途").first!.book
    let episode = saved.offline(favorite)!.chapter
    let detail: BrowseDetail = try source.perform(SourceRequest(op: "offlineDetail", key: key, id: comic))
    precondition(detail.book.identity == favorite.identity && detail.chapters == [episode])
    let mark = try history().last(in: detail, fullCatalog: false)
    precondition(mark?.index == 0 && mark?.page == (live ? 0 : 1))
    let bytes = try page(detail, chapter: episode, offline: true)
    let original = try Data(contentsOf: expected)
    precondition(bytes == original)
    print("After restart with network disabled, the saved favorite opened byte-identical content.")
case "reconnect":
    try policy(offline: false)
    let online: BrowseDetail = try source.perform(SourceRequest(op: "detail", key: key, id: comic))
    let saved: SavedLibrary = try source.perform(SourceRequest(op: "library"))
    precondition(saved.offline(online.book, chapter: online.chapters[0]) != nil)
    let mark = try history().last(in: online)
    precondition(mark?.index == 0 && mark?.page == 0)
    print("Reconnected. The public issue still resolves to the saved chapter and page.")
case "rollback":
    _ = try paused()
    print("Previous process reopened the untouched rollback copy with the original partial job.")
default: fatalError("Unknown continuity test")
}
