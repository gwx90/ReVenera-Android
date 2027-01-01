import Foundation

var model = ReaderPreferences()
model.global.paired = true
model.global.flow = "向左分页"
model.device.paired = false
model.set(.work("book-a"), to: ReadingOption(flow: "向下分页"))
precondition(model.options(.work("book-a")).paired == false)
precondition(model.options(.work("book-b")).flow == "向左分页")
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
