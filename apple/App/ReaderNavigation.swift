import Foundation

enum ReaderTab: String, Codable, CaseIterable, Identifiable {
    case home, favorites, explore, categories, search
    var id: Self { self }

    var title: String {
        switch self {
        case .home: return "首页"
        case .favorites: return "收藏"
        case .explore: return "发现"
        case .categories: return "分类"
        case .search: return "搜索"
        }
    }

    var icon: String {
        switch self {
        case .home: return "house"
        case .favorites: return "star"
        case .explore: return "safari"
        case .categories: return "square.grid.2x2"
        case .search: return "magnifyingglass"
        }
    }
}

struct TitleID: Hashable, Codable {
    let source, comic: String
}

enum ShelfLink: String, CaseIterable, Identifiable, Codable {
    case local, history, updates, pictures, downloads, sources, settings
    var id: Self { self }

    var title: String {
        switch self {
        case .local: return "本地漫画"
        case .history: return "阅读历史"
        case .updates: return "追更"
        case .pictures: return "图片收藏"
        case .downloads: return "下载管理"
        case .sources: return "管理漫画源"
        case .settings: return "设置"
        }
    }

    var icon: String {
        switch self {
        case .local: return "books.vertical"
        case .history: return "clock"
        case .updates: return "bell"
        case .pictures: return "photo.on.rectangle"
        case .downloads: return "arrow.down.circle"
        case .sources: return "globe"
        case .settings: return "gearshape"
        }
    }
}

enum ReaderRoute: Hashable, Codable {
    case shelf(ShelfLink)
    case category(String)
    case work(TitleID)
}

struct ReaderTrail: Equatable, Codable {
    var path: [ReaderRoute] = []
    var query = ""
    var firstVisible: TitleID?
    // A list can scroll by less than one row. In that case firstVisible
    // alone cannot distinguish its initial position from its lower edge.
    var endOfList: TitleID?

    static func reachedEnd(offset: CGFloat, height: CGFloat, viewport: CGFloat,
                           top: CGFloat, bottom: CGFloat) -> Bool {
        let travel = height + top + bottom - viewport
        return travel > 1 && offset + top >= travel - 1
    }
}

// SceneStorage holds only navigation. Re-resolve the book against today's library on restore.
struct ReaderNavigation: Codable, Equatable {
    var active = ReaderTab.home
    var trails: [ReaderTab: ReaderTrail] = [:]

    subscript(tab: ReaderTab) -> ReaderTrail {
        get { trails[tab] ?? ReaderTrail() }
        set { trails[tab] = newValue }
    }

    // Sidebar commands operate on the selected destination without replacing
    // search or scroll state, or mutating any other tab's return path.
    var activePath: [ReaderRoute] {
        get { self[active].path }
        set { self[active].path = newValue }
    }

    static func restore(_ saved: Data?, valid: Set<TitleID>) -> Self {
        guard let saved, var state = try? JSONDecoder().decode(Self.self, from: saved) else { return Self() }
        for (tab, var trail) in state.trails {
            if let first = trail.firstVisible, !valid.contains(first) { trail.firstVisible = nil }
            if let end = trail.endOfList, !valid.contains(end) { trail.endOfList = nil }
            trail.path = Array(trail.path.prefix { route in
                if case let .work(id) = route { return valid.contains(id) }
                return true
            })
            state[tab] = trail
        }
        return state
    }
}
