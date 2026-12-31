import Foundation

let a = TitleID(source: "a", comic: "42")
let b = TitleID(source: "b", comic: "42")
var left = ReaderNavigation()
let right = ReaderNavigation()
left.active = .categories
left[.categories].path = [.category("旅行")]
left[.categories].query = "山"
left[.categories].firstVisible = b
left[.categories].path.append(.work(b))
left.active = .favorites
left[.favorites].path = [.work(a)]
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
precondition(ReaderNavigation.restore(saved, valid: []).trails.values.allSatisfy {
    !$0.path.contains(.work(a)) && !$0.path.contains(.work(b))
})
precondition(ReaderTab.allCases == [.home, .favorites, .explore, .categories, .search])
print("Navigation: five tabs, independent paths/windows, search, scroll, invalid and revoked targets passed")
