import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Requests and replies for the shared shelf. Only the core knows the script format.
struct SourceRequest: Encodable {
    let op: String
    var key: String?
    var url: String?
    var minimum: String?
    var script: String?
    var builtin: String?
    var server: String?
    var ticket: String?
    var origins: [String]?
    var value: SettingValue?
    var username: String?
    var password: String?
    var values: [String]?
    var cookies: String?
    var title: String?
    var storage: [String: String]?
    var period: String?
    var field: String?
    var input: String?
    var kind: String?
    var keyword: String?
    var channel: String?
    var options: [String]?
    var language: String?
    var page: Int?
    var cursor: String?
    var id: String?
    var chapter: ChapterArgument?
    var group: String?
    var lane: String?
    var book: BrowseBook?
    var chapters: [BrowseChapter]?
    var positions: [Int]?
    var folder: String?
    var name: String?
    var order: String?
    var index: Int?
    var enabled: Bool?
    var job: String?
    var copy: Bool?
    var from: String?
    var favoriteId: String?
    var updateTime: String?
    var content: String?
    var limit: Int?
    var books: [SavedBookID]?
    var host: BackupHost?
    var exclude: [String]?
    var localMap: [String: String]?
    var revision: Int?
    var etag: String?
    var offline: Bool?
    var timeout: Int?

    enum SettingValue: Encodable, ExpressibleByBooleanLiteral {
        case flag(Bool)
        case position(String)

        init(booleanLiteral value: Bool) { self = .flag(value) }

        func encode(to encoder: Encoder) throws {
            switch self {
            case .flag(let enabled): try enabled.encode(to: encoder)
            case .position(let order): try order.encode(to: encoder)
            }
        }
    }

    enum ChapterArgument: Encodable {
        case id(String)
        case info(BrowseChapter)

        func encode(to encoder: Encoder) throws {
            switch self {
            case .id(let id): try id.encode(to: encoder)
            case .info(let chapter): try chapter.encode(to: encoder)
            }
        }
    }

    func json() throws -> String { String(decoding: try JSONEncoder().encode(self), as: UTF8.self) }

    static func read(_ url: URL) throws -> Self {
        #if os(macOS) || os(iOS)
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        #endif
        guard try url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true else {
            throw SourceFailure("invalid_source")
        }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let limit = 4 * 1024 * 1024
        let data = try handle.read(upToCount: limit + 1) ?? Data()
        guard data.count <= limit else { throw SourceFailure("limit") }
        guard !data.isEmpty, let script = String(data: data, encoding: .utf8) else {
            throw SourceFailure("invalid_source")
        }
        return Self(op: "prepare", script: script)
    }
}

/// A different wire type keeps approved source identities separate from the
/// list of allowed network origins in an installation request.
struct HomeDailyRequest: Encodable {
    struct Origin: Encodable, Hashable {
        let key, scriptDigest, channel: String
        let logged: Bool
    }

    let op = "homeDaily"
    let lane: String
    let origins: [Origin]
    let tags: [String]
    let day: Int32
    let language: String
    let seed: Int32 = 0
    let batch: Int32

    func accepts(_ page: BrowsePage) -> Bool {
        let keys = Set(origins.map(\.key))
        return !page.more && page.cursor.isEmpty && page.comics.count <= 24 &&
            page.comics.allSatisfy { keys.contains($0.key) }
    }
}

struct SourceReply<Output: Decodable>: Decodable {
    let ok: Bool
    let data: Output?
    let error: String?

    static func decode(_ json: String) throws -> Output {
        let reply = try JSONDecoder().decode(Self.self, from: Data(json.utf8))
        guard reply.ok, let result = reply.data else { throw SourceFailure(reply.error ?? "source_error") }
        return result
    }
}

struct SourceFailure: Error, Equatable {
    let code: String

    init(_ code: String) { self.code = code }

    var needsLogin: Bool { code == "login_required" || code == "login_expired" }

    var message: String {
        switch code {
        case "no_source": return "暂无漫画源"
        case "missing_channel": return NSLocalizedString("这个发现频道已不可用，请在首页模块设置中重新选择。", comment: "")
        case "no_discovery": return NSLocalizedString("这个漫画源没有发现频道，请更换漫画源。", comment: "")
        case "disabled": return "漫画源已停用，请先启用。"
        case "login_required": return "需要登录漫画源才能继续。"
        case "login_expired": return "登录已过期，请重新登录。"
        case "denied": return "尚未允许排行榜使用这个漫画源。"
        case "no_ranking": return "这个漫画源不提供对应的排行榜，请切换漫画源或周期。"
        case "network": return "网络请求失败，请检查地址、权限和连接后重试。"
        case "offline": return "无法连接漫画源，请检查网络后重试。"
        case "cancelled": return "请求已取消。"
        case "timeout": return "请求超时，请稍后重试。"
        case "busy": return "漫画源正在处理其他请求，请稍后重试。"
        case "invalid_source": return "无法读取漫画源，请检查脚本是否有效。"
        case "invalid_arguments": return "输入格式不正确，请检查后重试。"
        case "unsupported": return "此版本不支持这项操作。"
        case "limit": return "内容超出限制，请减少所选内容后重试。"
        case "conflict": return "已有同名文件夹，请换一个名称。只有同一来源关联的文件夹可以合并。"
        case "missing_folder": return "文件夹已移除，请重新选择。"
        case "duplicate": return "名称已存在，请换一个名称。"
        case "no_space": return "存储空间不足，释放空间后可重试。"
        case "missing_page", "not_downloaded", "incomplete": return "这一话还未下载完成，请在下载管理中继续下载。"
        case "storage": return "无法读取或保存数据，请检查存储空间与访问权限。"
        case "older_version": return "已安装的版本更新。"
        case "login_failed": return "登录未成功，请检查凭据后重试。"
        case "wrong_source": return "下载的漫画源与所选来源不符。"
        case "stale": return "漫画源已变更，请重新检查。"
        case "invalid_origin": return "请检查 HTTPS 地址与允许访问的网站。"
        default: return "漫画源未返回有效结果，请检查更新或稍后重试。"
        }
    }
}

struct SourceState: Decodable, Equatable {
    let external, persistent: Bool
    let selected: String
    let items: [ManagedSource]

    func item(_ key: String) -> ManagedSource? { items.first { $0.key == key } }
    var current: ManagedSource? { item(selected) }
}

struct ManagedSource: Decodable, Identifiable, Equatable {
    let key, name, version, url: String
    let enabled, granted, logged, login: Bool
    let cookies: [String]
    let website, register: String
    let ranking: [String]
    let search: Bool
    let builtin: String
    let origins: [String]
    var scriptDigest: String?

    var id: String { key }
    var canLogin: Bool { login || !cookies.isEmpty || !website.isEmpty }

    var periods: [RankingPeriod] {
        var seen = Set<String>()
        return ranking.map(RankingPeriod.init).filter { seen.insert($0.id).inserted }
    }

    /// Never assume a source supports a weekly ranking.
    var rankingProblem: SourceFailure? {
        if !enabled { return SourceFailure("disabled") }
        if periods.isEmpty { return SourceFailure("no_ranking") }
        if !granted { return SourceFailure("denied") }
        return nil
    }

    func allowsLoginCapture(_ url: URL?) -> Bool {
        guard approved(url), let initial = URL(string: website), let site = WebsiteScope(initial) else { return false }
        return site == url.flatMap(WebsiteScope.init)
    }

    func approved(_ url: URL?) -> Bool {
        guard let url, let origin = WebsiteScope(url) else { return false }
        return origins.contains { origin == URL(string: $0).flatMap(WebsiteScope.init) }
    }
}

struct RankingPeriod: Identifiable, Equatable {
    let id, name: String

    init(_ option: String) {
        let parts = option.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        id = String(parts[0])
        name = parts.count == 2 && !parts[1].isEmpty ? String(parts[1]) : id
    }
}

struct SourceComic: Decodable, Equatable {
    let id, title: String
}

struct SourceRanking: Decodable {
    let comics: [SourceComic]
}

struct SourceEntry: Decodable {
    let key, name, version, url: String

    func newer(than installed: ManagedSource) -> Bool {
        key == installed.key && Self.isNewer(version, than: installed.version)
    }

    /// Match the core's semantic-version precedence for catalog indicators.
    /// Reinstalling an equal version would unnecessarily discard credentials.
    static func isNewer(_ version: String, than installed: String) -> Bool {
        func components(_ value: String) -> (String, [Substring]) {
            let parts = value.drop(while: { $0 == "v" }).prefix(while: { $0 != "+" })
                .split(separator: "-", maxSplits: 1)
            let suffix = parts.count == 2 ? parts[1].split(separator: ".") : []
            return (String(parts.first ?? ""), suffix)
        }
        let (next, pre) = components(version)
        let (old, prior) = components(installed)
        let order = next.compare(old, options: .numeric)
        if order != .orderedSame { return order == .orderedDescending }
        if pre.isEmpty || prior.isEmpty { return pre.isEmpty && !prior.isEmpty }
        for (a, b) in zip(pre, prior) where a != b {
            let numeric = a.allSatisfy { $0.isNumber }
            if numeric != b.allSatisfy({ $0.isNumber }) { return !numeric }
            return numeric && a.count != b.count ? a.count > b.count : a > b
        }
        return pre.count > prior.count
    }
}

struct SourceSetting: Decodable, Identifiable {
    struct Option: Decodable {
        let value, text: String
    }

    let key, title, type, value, buttonText: String
    let options: [Option]
    var id: String { key }

    func saving(_ input: String, in source: String) -> SourceRequest {
        SourceRequest(op: "setting", key: source, field: key, input: input)
    }
}

struct SourceScript: Decodable {
    let script: String
}

struct SourceUpdates: Decodable {
    let items: [SourceEntry]
    let failed: [String]
}

struct SourcePreview: Decodable, Identifiable {
    let ticket, key, name, version: String
    let origins: [String]
    let update: Bool
    var id: String { ticket }
}

/// Scope web login to an approved HTTPS origin, then limit cookies to this URL.
struct WebsiteScope: Equatable {
    let host: String
    let port: Int

    init?(_ url: URL) {
        guard url.scheme?.lowercased() == "https", url.user == nil, url.password == nil,
              let host = url.host, !host.isEmpty else { return nil }
        self.host = host.lowercased()
        port = url.port ?? 443
    }

    static func validOrigin(_ input: String) -> Bool {
        guard input.utf8.count <= 8192, !input.contains("\\"), !input.contains("\t"),
              let url = URL(string: input), WebsiteScope(url) != nil else { return false }
        return (url.path.isEmpty || url.path == "/") && url.query == nil && url.fragment == nil
    }

    static func header(for url: URL, cookies: [HTTPCookie]) -> String {
        guard let scope = WebsiteScope(url) else { return "" }
        let path = URLComponents(url: url, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
        return cookies.filter { cookie in
            if let expiry = cookie.expiresDate, expiry <= Date() { return false }
            if let ports = cookie.portList, !ports.isEmpty,
               !ports.contains(where: { $0.intValue == scope.port }) { return false }
            let domain = cookie.domain.lowercased()
            let matches = domain == scope.host || (domain.hasPrefix(".") &&
                (scope.host == domain.dropFirst() || scope.host.hasSuffix(domain)))
            guard matches else { return false }
            let prefix = cookie.path.hasSuffix("/") ? cookie.path : cookie.path + "/"
            return cookie.path == "/" || path == cookie.path || path.hasPrefix(prefix)
        }.sorted { $0.path.count > $1.path.count }
            .map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
    }
}

/// The core allows one active operation per source. Share an in-flight
/// request between windows, but queue a different period behind it.
@MainActor
final class RankingRequests {
    private struct Pending {
        let source: ManagedSource
        let period: String
        let task: Task<SourceRanking, Error>
    }

    private var running: [String: Pending] = [:]

    func load(_ source: ManagedSource, period: String,
              run: @escaping @MainActor () async throws -> SourceRanking) async throws -> SourceRanking {
        while let pending = running[source.key] {
            try Task.checkCancellation()
            if pending.source == source && pending.period == period { return try await pending.task.value }
            _ = await pending.task.result
        }
        try Task.checkCancellation()
        let task = Task {
            defer { running[source.key] = nil }
            return try await run()
        }
        running[source.key] = Pending(source: source, period: period, task: task)
        return try await task.value
    }
}
