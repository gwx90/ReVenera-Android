import Foundation

let a = TitleID(source: "a", comic: "42")
let b = TitleID(source: "b", comic: "42")
var left = ReaderNavigation()
let right = ReaderNavigation()
left.active = .categories
left[.categories].path = [.category("旅行")]
left[.categories].query = "山"
left[.categories].firstVisible = b
left[.categories].endOfList = b
// The last title on an iPad at accessibility sizes can extend below
// the viewport even though scrolling to the end does not hide row one.
precondition(!ReaderTrail.reachedEnd(offset: -86, height: 1140, viewport: 1180, top: 86, bottom: 64))
precondition(ReaderTrail.reachedEnd(offset: 24, height: 1140, viewport: 1180, top: 86, bottom: 64))
precondition(!ReaderTrail.reachedEnd(offset: 0, height: 250, viewport: 1180, top: 86, bottom: 64))
left[.categories].path.append(.work(b))
left.active = .favorites
// Keep one binding key path across sidebar changes, as the iPad detail does.
let detail = \ReaderNavigation.activePath
precondition(left[keyPath: detail].isEmpty)
left[keyPath: detail] = [.work(a)]
left.active = .categories
precondition(left[keyPath: detail] == [.category("旅行"), .work(b)])
left.active = .favorites
precondition(left[keyPath: detail] == [.work(a)])
precondition(right == ReaderNavigation())
precondition(left[.categories].query == "山" && left[.categories].firstVisible == b)
let saved = try JSONEncoder().encode(left)
let restored = ReaderNavigation.restore(saved, valid: [a,b])
precondition(restored == left)
precondition(ReaderNavigation.restore(Data("{}".utf8), valid: [a]) == right)
let revoked = ReaderNavigation.restore(saved, valid: [a])
precondition(revoked[.favorites].path == [.work(a)])
precondition(revoked[.categories].path == [.category("旅行")])
precondition(revoked[.categories].firstVisible == nil)
precondition(revoked[.categories].endOfList == nil)
precondition(ReaderNavigation.restore(saved, valid: []).trails.values.allSatisfy {
    !$0.path.contains(.work(a)) && !$0.path.contains(.work(b))
})
precondition(ReaderTab.allCases == [.home, .favorites, .explore, .categories, .search])
print("Navigation: five tabs, independent paths/windows, search, scroll, invalid and revoked targets passed")
