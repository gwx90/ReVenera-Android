import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Requests and replies for the shared shelf. Only the core knows the script format.
struct SourceRequest: Encodable {
    let op: String
    var key: String?
    var url: String?
    var script: String?
    var builtin: String?
    var server: String?
    var ticket: String?
    var origins: [String]?
    var value: Bool?
    var username: String?
    var password: String?
    var values: [String]?
    var cookies: String?
    var title: String?
    var storage: [String: String]?
    var period: String?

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
        case "disabled": return "漫画源已停用，请先启用。"
        case "login_required": return "需要登录漫画源才能继续。"
        case "login_expired": return "登录已过期，请重新登录。"
        case "denied": return "尚未允许排行榜使用这个漫画源。"
        case "no_ranking": return "这个漫画源不提供对应的排行榜，请切换漫画源或周期。"
        case "offline": return "无法连接漫画源，请检查网络后重试。"
        case "cancelled": return "请求已取消。"
        case "timeout": return "请求超时，请稍后重试。"
        case "busy": return "漫画源正在处理其他请求，请稍后重试。"
        case "invalid_source": return "无法读取漫画源，请检查脚本是否有效。"
        case "invalid_arguments": return "请检查输入的内容。"
        case "unsupported": return "此版本不支持这项操作。"
        case "limit": return "内容超出限制。脚本最大为 4 MB。"
        case "storage": return "无法读取或保存漫画源，请检查存储空间与访问权限。"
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
        key == installed.key && version.compare(installed.version, options: .numeric) == .orderedDescending
    }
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

    static func header(for url: URL, cookies: [HTTPCookie]) -> String {
        guard let scope = WebsiteScope(url) else { return "" }
        let path = URLComponents(url: url, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
        return cookies.filter { cookie in
            if let expiry = cookie.expiresDate, expiry <= Date() { return false }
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
