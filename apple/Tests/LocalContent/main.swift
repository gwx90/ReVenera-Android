import Foundation
import ReVeneraCore

var layout = LocalLayout()
layout.add(.shortcuts)
layout.add(.daily)
layout.add(.ranking)
layout.add(.ranking)
precondition(layout.slots.count == 5 && layout.valid)
let first = layout.slots[3].id
let second = layout.slots[4].id
precondition(first != second && !layout.slots[3].authorized && !layout.slots[4].authorized)
layout.slots[3].collection = .favorites
layout.slots[4].collection = .history
layout.slots[4].style = .grid
layout.slots[3].authorize(true)
layout.slots[4].authorize(true)
let firstGrant = layout.slots[3], secondGrant = layout.slots[4]
precondition(layout.permits("open-details", for: firstGrant))
precondition(!layout.permits("open-details", for: firstGrant, editing: true))
precondition(!layout.permits("refresh", for: secondGrant))
layout.slots[3].authorize(false)
precondition(!layout.permits("read", for: firstGrant))
precondition(!layout.permits("open-details", for: firstGrant))
precondition(layout.permits("open-details", for: secondGrant))
layout.slots[3].authorize(true)
precondition(!layout.permits("open-details", for: firstGrant))
precondition(layout.permits("read", for: layout.slots[3]))
layout.move(first, by: -1)
precondition(layout.slots[2].id == first)
layout.slots[2].collection = .library
precondition(!layout.slots[2].authorized && layout.slots[4].authorized)
layout.slots[2].authorize(true)
layout.slots[2].authorize(false)
layout.setEnabled(false, for: first)
let saved = try JSONEncoder().encode(layout)
let restored = try JSONDecoder().decode(LocalLayout.self, from: saved)
precondition(restored == layout && restored.visible.count == 4)
precondition(restored.slots[4].style == .grid && restored.slots[4].collection == .history)
var copy = restored
copy.duplicate(second)
let duplicate = copy.slots.last!
precondition(duplicate.id != second && duplicate.style == .grid && duplicate.collection == .history)
precondition(!duplicate.authorized && copy.slots[4].authorized)
copy.setEnabled(false, for: second)
copy.move(duplicate.id, by: -5)
copy.remove(first)
precondition(copy.slots.first?.id == duplicate.id && !copy.visible.contains { $0.id == second })
precondition(!copy.slots.contains { $0.id == first } && copy.slots.last?.authorized == true)
copy.remove(duplicate.id)
copy.setEnabled(true, for: second)
precondition(copy.visible.last?.id == second && copy.visible.last?.authorized == true)
var legacy = try JSONSerialization.jsonObject(with: saved) as! [String: Any]
legacy.removeValue(forKey: "schemaVersion")
let older = try JSONDecoder().decode(LocalLayout.self, from: JSONSerialization.data(withJSONObject: legacy))
precondition(older.visible == restored.visible && older.valid)
legacy["schemaVersion"] = 99
var newer = try JSONDecoder().decode(LocalLayout.self, from: JSONSerialization.data(withJSONObject: legacy))
newer.remove(first)
newer.setEnabled(false, for: second)
newer.add(.ranking)
precondition(!newer.valid && !newer.canAdd(.ranking) && newer.slots == restored.slots)
precondition(!LocalLayout([layout.slots[0], layout.slots[0]]).valid)
for slot in layout.slots { layout.setEnabled(false, for: slot.id) }
precondition(layout.visible.isEmpty)
for _ in 0...LocalLayout.maximumInstances { layout.add(.ranking) }
precondition(layout.slots.count == 128 && !layout.canAdd(.ranking) && layout.valid)
layout.slots.append(LocalModule(.ranking))
precondition(!layout.valid)
print("Local modules: order, grants, source switches, restart, all hidden and 128-slot cap passed")

// Each host replays these same source IDs, counts, date, seed and batch numbers.
let books = ["d", "a", "c", "b"].map { id -> HomeBook in
    let read = id == "a" || id == "c"
    return HomeBook(source: "local", id: id, favorite: id != "a", history: read, read: read, opens: id == "d" ? 1 : 2)
}
let date = Date(timeIntervalSince1970: 20_000 * 86_400)
precondition(LocalModule.day(date, zone: TimeZone(secondsFromGMT: -28_800)!) == 19_999)
precondition(LocalModule.day(date, zone: TimeZone(secondsFromGMT: 28_800)!) == 20_000)
precondition(LocalModule.day(Date(timeIntervalSince1970: -1), zone: TimeZone(secondsFromGMT: 0)!) == -1)
var daily = LocalModule(.daily)
precondition(!daily.authorized)
daily.authorize(true)
precondition(LocalLayout([daily]).permits("refresh", for: daily))
let selection = homeLocal(books: books, scope: daily.collection.scope, unreadOnly: false, ranking: false,
                          day: 20_000, seed: 1, limit: 2, batch: 0)
precondition(selection.indices == [3, 2] && selection.total == 4)
precondition(homeLocal(books: books, scope: "library", unreadOnly: false, ranking: false,
                       day: 20_000, seed: 1, limit: 2, batch: 1).indices == [0, 1])
daily.limit = 3
precondition(daily.selection(books, day: 20_000, batch: 0, seed: 1).indices == [3, 2, 0])
precondition(daily.selection(books, day: 20_000, batch: 1, seed: 1).indices == [1, 3, 2])
daily.unreadOnly = true
precondition(daily.selection(books, day: 20_000, batch: 0).indices == [3, 0])
daily.collection = .history
precondition(!daily.authorized && !daily.unreadOnly)
daily.authorize(true)
precondition(daily.selection(books, day: 20_000, batch: 0).indices == [1, 2])
var ranked = LocalModule(.ranking)
precondition(ranked.selection(books, day: 0, batch: 0).indices == [1, 3, 2, 0])
ranked.collection = .favorites
precondition(ranked.selection(books, day: 0, batch: 1).indices == [3, 2, 0])
let oldDaily = #"{"id":"local.daily","kind":"daily","enabled":true,"collection":"收藏","style":"列表","unreadOnly":true}"#
var migrated = try JSONDecoder().decode(LocalModule.self, from: Data(oldDaily.utf8))
precondition(migrated.authorized && migrated.limit == 10 && migrated.collection == .favorites)
migrated.authorize(false)
let revoked = try JSONDecoder().decode(LocalModule.self, from: JSONEncoder().encode(migrated))
precondition(!revoked.authorized)
print("Rust Home: civil day, batches, ties, filter, legacy access and stale grants passed")

let file = URL(fileURLWithPath: CommandLine.arguments[1])
let catalog = try ComicFile.index(file, verify: true)
precondition(catalog.cover == "cover.png" && catalog.pages.count == 4 && catalog.chapters == [0, 2])
precondition(catalog.pages.map(\.chapterStart) == [true, false, true, false])
let repeatedHeadings = ComicIndex(title: "", cover: "", missing: false, resume: 0, pages: catalog.pages.map {
    ComicIndex.Page(key: $0.key, group: "", chapter: "序", chapterStart: $0.chapterStart)
})
precondition(repeatedHeadings.chapters == [0, 2])
precondition(catalog.pages.map(\.key) == ["卷一/第2话/1.png", "卷一/第2话/2.png", "卷二/第10话/2.png", "卷二/第10话/10.png"])
precondition(catalog.position(at: 2, chapters: catalog.chapters) == "卷二 · 第10话 · 第 1 / 2 页")
let images = try catalog.pages.map { try ComicFile.bytes(file, key: $0.key) }
precondition(Set(images).count == 4)
let resumed = try ComicFile.index(file, key: catalog.pages[2].key, fallback: 0)
precondition(!resumed.missing && resumed.resume == 2)
let page = try ComicFile.bytes(file, key: resumed.pages[resumed.resume].key)
precondition(page == images[2])
let missing = try ComicFile.index(file, key: "deleted.png", fallback: Int.max)
precondition(missing.missing && missing.resume == 3)
precondition((try? ComicFile.bytes(file, key: "deleted.png")) == nil)
let retry = try ComicFile.bytes(file, key: catalog.pages[2].key)
precondition(retry == page)
print("Swift reader: two groups, four distinct pages, stable key, missing fallback and retry passed")

for flow in ReadingFlow.allCases {
    let indices = (0..<4).map { flow.index(at: $0, count: 4) }
    precondition(indices == (flow.mirrored ? [3, 2, 1, 0] : [0, 1, 2, 3]))
    if !flow.strip {
        let horizontal: CGFloat = flow.vertical ? 0 : (flow.mirrored ? 50 : -50)
        let vertical: CGFloat = flow.vertical ? -50 : 0
        precondition(flow.swipe(x: horizontal, y: vertical) == 1)
        precondition(flow.swipe(x: -horizontal, y: -vertical) == -1)
        precondition(flow.swipe(x: vertical, y: horizontal) == 0)
    }
}
print("Reader modes: three directions for paging and continuous scrolling passed")

let inserted = URL(fileURLWithPath: CommandLine.arguments[2])
let shifted = try ComicFile.index(inserted, key: catalog.pages[2].key, fallback: 2)
precondition(shifted.title == "新篇章")
precondition(shifted.resume == 3 && shifted.chapters == [0, 1, 3])
let shiftedPage = try ComicFile.bytes(inserted, key: shifted.pages[shifted.resume].key)
precondition(shiftedPage == page)
print("Reader position: same image bytes after inserting a chapter before the saved page")

precondition(catalog.spread(at: 0, chapters: catalog.chapters).pages(mirrored: false) == [0, 1])
precondition(catalog.spread(at: 2, chapters: catalog.chapters).pages(mirrored: true) == [3, 2])
let tail = catalog.spread(at: 1, chapters: catalog.chapters)
precondition(tail.pages(mirrored: false) == [1] && tail.next == 2 && tail.autoNext == -1)
precondition(catalog.spread(at: 2, chapters: catalog.chapters).previous == 0)
precondition(shifted.spread(at: 0, chapters: shifted.chapters).pages(mirrored: true) == [0])
precondition(shifted.spread(at: 1, chapters: shifted.chapters).previous == 0)
precondition(shifted.spread(at: 3, chapters: shifted.chapters).previous == 1)
precondition(shifted.spread(at: 0, chapters: shifted.chapters).previous == -1)
precondition(shifted.spread(at: 3, chapters: shifted.chapters, paired: false).next == 4)
precondition(shifted.spread(at: 3, chapters: shifted.chapters).next == -1)
print("Facing pages: reading order, odd chapters, explicit jumps and backward navigation passed")

let manager = FileManager.default
let directory = manager.temporaryDirectory.appendingPathComponent(UUID().uuidString)
defer { try? manager.removeItem(at: directory) }
let originals = directory.appendingPathComponent("照片书")
let destination = directory.appendingPathComponent("照片书.cbz")
for (index, item) in catalog.pages.enumerated() {
    let source = originals.appendingPathComponent(item.key)
    try manager.createDirectory(at: source.deletingLastPathComponent(), withIntermediateDirectories: true)
    try images[index].write(to: source)
}
try Data(#"{"title":"目录标题"}"#.utf8).write(to: originals.appendingPathComponent("metadata.json"))
try ComicFile.collect(originals, to: destination)
let assembled = try ComicFile.index(destination)
precondition(assembled.pages == catalog.pages && assembled.title == "目录标题")
let collected = try assembled.pages.map { try ComicFile.bytes(destination, key: $0.key) }
precondition(collected == images)
let untouched = try Data(contentsOf: originals.appendingPathComponent(catalog.pages[2].key))
precondition(untouched == page)
print("Folder conversion: one CBZ, original groups, four identical pages and untouched originals")
