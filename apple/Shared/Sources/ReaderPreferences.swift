import Foundation

/// Missing values inherit from the next layer. A book can override just the
/// direction and still follow a future device change to tap or page numbers.
struct ReadingOption: Codable, Equatable {
    var flow: String?
    var paired, turnOnTap, reverseTap, showNumber, doubleZoom, fitWidth: Bool?

    func over(_ base: Self) -> Self {
        Self(flow: flow ?? base.flow, paired: paired ?? base.paired, turnOnTap: turnOnTap ?? base.turnOnTap,
             reverseTap: reverseTap ?? base.reverseTap, showNumber: showNumber ?? base.showNumber,
             doubleZoom: doubleZoom ?? base.doubleZoom, fitWidth: fitWidth ?? base.fitWidth)
    }

    static let defaults = Self(flow: "向右分页", paired: false, turnOnTap: false, reverseTap: false,
                               showNumber: true, doubleZoom: true, fitWidth: false)

    static let directions = ["ltr": "向右分页", "rtl": "向左分页", "vertical": "向下连续", "paged-vertical": "向下分页",
                             "scroll-ltr": "向右连续", "scroll-rtl": "向左连续"]
    var mode: String? {
        guard let flow else { return nil }
        if paired == true {
            if flow == "向右分页" { return "spread" }
            if flow == "向左分页" { return "spread-rtl" }
        }
        return Self.directions.first { $0.value == flow }?.key
    }

    mutating func apply(mode: String?) {
        guard let mode else { return }
        switch mode {
        case "spread", "spread-rtl":
            flow = mode == "spread" ? "向右分页" : "向左分页"
            paired = true
        default:
            if let direction = Self.directions[mode] { flow = direction; paired = false }
        }
    }
}

enum PreferenceScope: Equatable {
    case global, device, work(String)
}

struct ReaderPreferences: Codable, Equatable {
    var global = ReadingOption()
    var device = ReadingOption()
    var works = [String: ReadingOption]()
    var start = "home"
    var theme = "system"
    var tint = "default"
    var language = "system"
    var filterLanguage = ""
    var blocked = ""
    var hiddenComments = ""
    var compact = false
    var showFavorites = true
    var showHistory = false
    var reverse = false
    var timeout = 20
    var offline = false
    var parallel = 1
    var cache = 48
    var catalog = ""
    var excluded = [String]()

    static let starts = ["home", "favorites", "explore", "categories", "follow", "library", "history"]
    static let themes = ["system", "light", "dark"]

    func layer(_ scope: PreferenceScope) -> ReadingOption {
        switch scope {
        case .global: return global
        case .device: return device
        case let .work(id): return works[id] ?? ReadingOption()
        }
    }

    func options(_ scope: PreferenceScope) -> ReadingOption {
        let all = global.over(.defaults)
        let here = device.over(all)
        switch scope {
        case .global: return all
        case .device: return here
        case .work: return layer(scope).over(here)
        }
    }

    mutating func set(_ scope: PreferenceScope, to option: ReadingOption) {
        switch scope {
        case .global: global = option
        case .device: device = option
        case let .work(key): works[key] = option == ReadingOption() ? nil : option
        }
    }

    mutating func clear(_ scope: PreferenceScope) { set(scope, to: ReadingOption()) }

    func excludes(_ value: String, comments: Bool = false) -> Bool {
        (comments ? hiddenComments : blocked).split(whereSeparator: \.isNewline).contains {
            let token = $0.trimmingCharacters(in: .whitespaces)
            return !token.isEmpty && value.localizedStandardContains(token)
        }
    }

    static func validCatalog(_ text: String) -> Bool {
        guard let url = URLComponents(string: text), url.scheme?.lowercased() == "https",
              let host = url.host, !host.isEmpty, url.user == nil, url.password == nil, url.query == nil,
              url.fragment == nil else { return false }
        return true
    }

    func portableMode(for id: String) -> String? {
        // A tap or page-number override must not freeze an inherited direction
        // when the backup is restored on a device with different defaults.
        guard let option = works[id], option.flow != nil || option.paired != nil else { return nil }
        return option.over(options(.global)).mode
    }

    var portable: PortablePreferences {
        PortablePreferences(mode: options(.global).mode, start: start, theme: theme)
    }

    mutating func merge(_ data: PortablePreferences) {
        if let start = data.start, Self.starts.contains(start) { self.start = start }
        if let theme = data.theme, Self.themes.contains(theme) { self.theme = theme }
        global.apply(mode: data.mode)
    }
}

// The only types that cross the backup boundary. Never encode UserDefaults,
// the source registry, access tokens, locks, local paths or layout grants.
struct PortablePreferences: Codable {
    var mode, start, theme: String?
}

struct LocalPosition: Codable, Equatable {
    let id: String
    var digest, title: String?
    let page: Int
    var total: Int?
    var pageKey, group, chapter, mode: String?
}

struct OnlinePosition: Codable, Equatable {
    let book, chapter: String
    let page: Int
    var total: Int?
}

struct BackupHost: Codable {
    var local: [LocalPosition]?
    var pictures: [LocalPosition]?
    var online: [OnlinePosition]?
    var preferences: PortablePreferences?
}

struct BackupPreview: Decodable {
    struct Summary: Decodable { let local, online, folders, favorites, downloads, pictures: Int }
    let host: BackupHost
    let localFavorites: [String]?
    let revision: Int
    let summary: Summary
}

struct BackupText: Decodable { let content: String; var etag: String? }
struct RemoteVersion: Decodable { let etag: String }
struct NetworkPolicy: Decodable { let offline: Bool; let timeout: Int }

extension Data {
    var lowercaseHex: String { map { String(format: "%02x", $0) }.joined() }

    init?(positionHex value: String) {
        let bytes = Array(value.utf8)
        guard bytes.count == 64 else { return nil }
        self.init(capacity: 32)
        for index in stride(from: 0, to: 64, by: 2) {
            guard let byte = UInt8(String(decoding: bytes[index...index + 1], as: UTF8.self), radix: 16)
            else { return nil }
            append(byte)
        }
    }
}
