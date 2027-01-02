import Foundation

var model = ReaderPreferences()
model.global.paired = true
model.global.flow = "向左分页"
model.device.paired = false
model.set(.work("book-a"), to: ReadingOption(flow: "向下分页"))
precondition(model.options(.work("book-a")).paired == false)
precondition(model.options(.work("book-b")).flow == "向左分页")
var layered = model
layered.global.doubleZoom = false
layered.device.turnOnTap = true
layered.device.fitWidth = true
layered.set(.work("book-a"), to: ReadingOption(turnOnTap: false, showNumber: false))
let options = layered.options(.work("book-a"))
precondition(options.turnOnTap == false && options.showNumber == false && options.doubleZoom == false)
precondition(options.fitWidth == true && options.flow == "向左分页")
layered.clear(.work("book-a"))
precondition(layered.options(.work("book-a")).turnOnTap == true)
model.global.paired = false
model.global.turnOnTap = true
precondition(model.options(.work("book-a")).turnOnTap == true)
model.set(.work("book-a"), to: ReadingOption())
precondition(model.works.isEmpty && model.options(.work("book-a")).flow == "向左分页")
model.device = ReadingOption()
model.global.paired = true
precondition(model.options(.device).paired == true)
model.set(.work("book-a"), to: ReadingOption(paired: false))
precondition(model.portableMode(for: "book-a") == "rtl")
model.set(.work("book-a"), to: ReadingOption(showNumber: false))
precondition(model.portableMode(for: "book-a") == nil)
model.clear(.work("book-a"))
precondition(model.options(.work("book-a")).paired == true)
model.blocked = "  广告\n \npromo "
precondition(model.excludes("包含广告") && model.excludes("PROMO") && !model.excludes("海风"))
let persisted = try JSONEncoder().encode(model)
let loaded = try JSONDecoder().decode(ReaderPreferences.self, from: persisted)
precondition(loaded == model)
precondition(ReaderPreferences.validCatalog("https://example.org/catalog.json"))
for invalid in ["http://test.invalid", "https://user:pass@example.org", "https://example.org/file?k=token", "file:///etc/passwd"] {
    precondition(!ReaderPreferences.validCatalog(invalid))
}
print("Preferences: global/device/book inheritance, per-field reset, filters, storage and URL validation passed.")
for direction in ["ltr", "rtl", "paged-vertical", "vertical", "spread", "spread-rtl", "scroll-ltr", "scroll-rtl"] {
    model.merge(PortablePreferences(mode: direction, start: "history", theme: "dark"))
    precondition(model.portable.mode == direction && model.theme == "dark" && model.start == "history")
}
model.offline = true
model.catalog = "https://example.org/private"
let backup = String(decoding: try JSONEncoder().encode(BackupHost(preferences: model.portable)), as: UTF8.self)
precondition(!backup.contains("example") && !backup.contains("offline") && !backup.contains("works"))
let raw = Data(0..<32)
precondition(Data(positionHex: raw.lowercaseHex) == raw)
print("Portable settings: eight reader modes round-trip without exporting local permissions or network settings.")

let reviewID = UUID()
let tag = #""v1""#
var session = WebDAVSession()
func preview(_ version: String? = tag, complete: Bool = true) {
    let request = session.begin()
    session.preview(request: request, id: reviewID, etag: version, excluding: ["pictures"], complete: complete)
    precondition(session.etag(excluding: ["pictures"]) == nil)
}
func merge() {
    preview()
    session.applied(reviewID, excluding: ["pictures"])
    precondition(session.etag(excluding: ["pictures"]) == tag)
    precondition(session.etag(excluding: []) == nil)
}
for field in [\WebDAVSession.address, \WebDAVSession.user, \WebDAVSession.password] {
    merge()
    session[keyPath: field] = "changed"
    session[keyPath: field] = ""
    precondition(session.etag(excluding: ["pictures"]) == nil)
}
merge()
session.invalidate()
precondition(session.etag(excluding: ["pictures"]) == nil)
merge()
_ = session.begin()
precondition(session.etag(excluding: ["pictures"]) == nil)
preview()
session.dismiss()
session.applied(reviewID, excluding: ["pictures"])
precondition(session.etag(excluding: ["pictures"]) == nil)
preview()
session.applied(UUID(), excluding: ["pictures"])
precondition(session.etag(excluding: ["pictures"]) == nil)
preview()
session.applied(reviewID, excluding: [])
precondition(session.etag(excluding: ["pictures"]) == nil)
preview(complete: false)
session.applied(reviewID, excluding: ["pictures"])
precondition(session.etag(excluding: ["pictures"]) == nil)
for invalid: String? in [nil, "", "*", "W/" + tag, "\"x\"\r\n\"", tag + ", " + tag] {
    preview(invalid)
    session.applied(reviewID, excluding: ["pictures"])
    precondition(session.etag(excluding: ["pictures"]) == nil)
}
let stale = session.begin()
session.password = "edited"
session.preview(request: stale, id: reviewID, etag: tag, excluding: ["pictures"], complete: true)
session.applied(reviewID, excluding: ["pictures"])
precondition(session.etag(excluding: ["pictures"]) == nil)
print("WebDAV replacement requires a complete, successful merge for the same request, destination and selection.")
let emptyCoverage = #"{"host":{},"folders":[],"pictures":[],"downloads":[],"favorites":[]}"#
precondition(WebDAVSession.covers(emptyCoverage, excluding: ["history", "favorites", "pictures", "downloads", "preferences"]))
for (scope, content) in [
    ("history", #"{"host":{"local":[{"id":"a"}]}}"#),
    ("history", #"{"host":{"online":[{"book":"a"}]}}"#),
    ("preferences", #"{"host":{},"order":"first"}"#),
    ("preferences", #"{"host":{"local":[{"mode":"rtl"}]}}"#),
    ("preferences", #"{"host":{"preferences":{"theme":"dark"}}}"#),
    ("pictures", #"{"host":{"pictures":[{}]}}"#),
    ("pictures", #"{"host":{},"pictures":[{}]}"#),
    ("favorites", #"{"host":{},"favorites":[{}]}"#),
    ("favorites", #"{"host":{},"folders":["shelf"]}"#),
    ("downloads", #"{"host":{},"downloads":[{}]}"#)
] {
    precondition(!WebDAVSession.covers(content, excluding: [scope]))
}
let previewData = BackupPreview(host: BackupHost(local: [LocalPosition(id: "a.cbz", page: 1)],
                                                pictures: [LocalPosition(id: "b.pdf", page: 3)]),
                                localFavorites: ["a.cbz", "c.cbz"], revision: 3,
                                summary: .init(local: 1, online: 0, folders: 1, favorites: 2, downloads: 0, pictures: 1))
let required = previewData.requiredCopies(mapping: ["a.cbz": "renamed.cbz"])
precondition(required == ["renamed.cbz", "b.pdf", "c.cbz"])
session.preview(request: session.begin(), id: reviewID, etag: tag, excluding: [], complete: true, copies: required)
session.applied(reviewID, excluding: [])
session.dismiss()
precondition(session.requiredCopies == required && session.etag(excluding: []) == tag)
print("Remote replacement preserves unselected data and rechecks all local copies, including bookmarks and favorites.")
