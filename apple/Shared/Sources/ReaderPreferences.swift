import Foundation
import ReVeneraCore

/// The Apple views, PDFKit and their local position store are zero-based.
/// Imported and exported positions and the numbers shown to readers start at one.
enum ReaderPage {
    static func number(_ index: Int) -> Int {
        Int(readerPageNumber(page: Int32(clamping: index), fromOne: false, toOne: true))
    }

    static func index(_ number: Int) -> Int {
        Int(readerPageNumber(page: Int32(clamping: number), fromOne: true, toOne: false))
    }

    static func clamped(_ index: Int, count: Int) -> Int {
        Int(readerPage(page: Int32(clamping: index), total: Int32(clamping: count)))
    }

    static func step(from index: Int, count: Int, by delta: Int,
                     canPrevious: Bool = false, canNext: Bool = false, automatic: Bool = false) -> Int? {
        readerStep(page: Int32(clamping: index), total: Int32(clamping: count), delta: Int32(clamping: delta),
                   automatic: automatic, canPrevious: canPrevious, canNext: canNext).map(Int.init)
    }
}

/// Missing values inherit from the next layer. A book can override just the
/// direction and still follow a future device change to tap or page numbers.
struct ReadingOption: Codable, Equatable {
    var flow: String?
    var paired, turnOnTap, reverseTap, showNumber, doubleZoom, fitWidth: Bool?

    private static let toggles: [WritableKeyPath<Self, Bool?>] = [
        \.paired, \.turnOnTap, \.reverseTap, \.showNumber, \.doubleZoom, \.fitWidth
    ]

    private var fields: [String?] {
        [flow] + Self.toggles.map { self[keyPath: $0].map(String.init) }
    }

    static func resolve(global: Self, device: Self? = nil, book: Self? = nil) -> Self {
        let fields = readerPreferences(global: global.fields, device: device?.fields ?? [], book: book?.fields ?? [])
        var options = defaults
        if let value = fields[0] { options.flow = value }
        for (key, value) in zip(toggles, fields.dropFirst()) {
            if let value { options[keyPath: key] = Bool(value) }
        }
        return options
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
        switch scope {
        case .global: return .resolve(global: global)
        case .device: return .resolve(global: global, device: device)
        case let .work(id): return .resolve(global: global, device: device, book: works[id])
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
        return ReadingOption.resolve(global: global, book: option).mode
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

    func requiredCopies(mapping: [String: String]) -> Set<String> {
        let entries = (host.local ?? []) + (host.pictures ?? [])
        return Set((entries.map(\.id) + (localFavorites ?? [])).map { mapping[$0] ?? $0 })
    }
}

struct BackupText: Decodable { let content: String; var etag: String? }
struct RemoteVersion: Decodable { let etag: String }
struct NetworkPolicy: Decodable { let offline: Bool; let timeout: Int }

extension Data {
    // A reader request may carry up to 2048 existing chapter digests.
    private static let digits = Array("0123456789abcdef".utf8)
    var lowercaseHex: String {
        var bytes = [UInt8]()
        bytes.reserveCapacity(2 * count)
        for byte in self {
            bytes.append(Self.digits[Int(byte >> 4)])
            bytes.append(Self.digits[Int(byte & 15)])
        }
        return String(decoding: bytes, as: UTF8.self)
    }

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

/// Exists only while the sync form is open. A preview token is never an
/// upload credential. Only its successfully applied plan can promote it.
struct WebDAVSession {
    var address = "" { didSet { if !oldValue.utf8.elementsEqual(address.utf8) { invalidate() } } }
    var user = "" { didSet { if !oldValue.utf8.elementsEqual(user.utf8) { invalidate() } } }
    var password = "" { didSet { if !oldValue.utf8.elementsEqual(password.utf8) { invalidate() } } }

    private struct Version {
        let plan: UUID
        let tag: String
        let excluded: [String]
        let copies: Set<String>
    }
    private(set) var generation = UUID()
    private var pending: Version?
    private var appliedVersion: Version?

    mutating func invalidate() {
        generation = UUID()
        pending = nil
        appliedVersion = nil
    }

    mutating func begin() -> UUID {
        invalidate()
        return generation
    }

    mutating func preview(request: UUID, id: UUID, etag: String?, excluding: [String],
                          complete: Bool, copies: Set<String> = []) {
        guard request == generation else { return }
        pending = nil
        guard complete, let etag, (2...512).contains(etag.utf8.count),
              etag.utf8.first == 34, etag.utf8.last == 34,
              etag.utf8.dropFirst().dropLast().allSatisfy({ $0 == 33 || (35...126).contains($0) }) else { return }
        pending = Version(plan: id, tag: etag, excluded: excluding, copies: copies)
    }

    mutating func dismiss() { pending = nil }

    mutating func applied(_ plan: UUID, excluding: [String]) {
        let candidate = pending
        invalidate()
        guard let candidate, candidate.plan == plan, candidate.excluded == excluding else { return }
        appliedVersion = candidate
    }

    func etag(excluding: [String]) -> String? {
        guard let appliedVersion, appliedVersion.excluded == excluding else { return nil }
        return appliedVersion.tag
    }

    var requiredCopies: Set<String> { appliedVersion?.copies ?? [] }

    // syncPull returns the complete, core-validated archive. A filtered
    // import must not authorize a PUT that would erase unselected data.
    static func covers(_ content: String, excluding: [String]) -> Bool {
        guard !excluding.isEmpty else { return true }
        guard let raw = try? JSONSerialization.jsonObject(with: Data(content.utf8)),
              let file = raw as? [String: Any], let host = file["host"] as? [String: Any] else { return false }
        func has(_ key: String, in object: [String: Any]) -> Bool {
            (object[key] as? [Any])?.isEmpty == false
        }
        return excluding.allSatisfy { key in
            switch key {
            case "history": return !has("local", in: host) && !has("online", in: host)
            case "favorites": return !has("favorites", in: file) && !has("folders", in: file)
            case "pictures": return !has("pictures", in: host) && !has("pictures", in: file)
            case "downloads": return !has("downloads", in: file)
            case "preferences":
                guard host["preferences"] == nil, file["order"] == nil, file["insert"] == nil else { return false }
                return ["local", "pictures"].allSatisfy { key in
                    (host[key] as? [[String: Any]])?.allSatisfy { $0["mode"] == nil } ?? true
                }
            default: return false
            }
        }
    }
}
