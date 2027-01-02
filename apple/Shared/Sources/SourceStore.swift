import SwiftUI

@MainActor
final class SourceStore: ObservableObject {
    static let shared = SourceStore()

    @Published private(set) var state: SourceState?
    @Published var homeMenus = HomeSourceMenus()
    @Published private(set) var unavailable = false
    @Published private(set) var expired = Set<String>()
    @Published private(set) var revisions = [String: Int]()
    private var client: SourceClient?
    private let rankings = RankingRequests()

    private init() { open() }

    func open() {
        unavailable = false
        Task {
            do {
                #if DEBUG && os(macOS)
                let profile = ReaderReview.enabled ? ReaderReview.directory.appendingPathComponent("Sources") : nil
                #else
                let profile: URL? = nil
                #endif
                var client = try await Task.detached { try SourceClient.open(reviewDirectory: profile) }.value
                client.uiLanguage = PreferenceCenter.shared.locale.identifier
                let preferences = PreferenceCenter.shared.model
                let _: NetworkPolicy = try client.perform(SourceRequest(op: "networkOptions", offline: preferences.offline,
                                                                         timeout: preferences.timeout))
                let loaded: SourceState = try client.perform(SourceRequest(op: "state"))
                self.client = client
                state = loaded
                SavedStore.shared.load()
            } catch {
                unavailable = true
            }
        }
    }

    func ranking(_ source: ManagedSource, period: String) async throws -> SourceRanking {
        try await rankings.load(source, period: period) {
            guard self.state?.current == source else { throw SourceFailure("cancelled") }
            return try await self.perform(SourceRequest(op: "rank", key: source.key, scriptDigest: source.scriptDigest, period: period))
        }
    }

    func revision(_ key: String) -> Int { revisions[key, default: 0] }

    func changeLanguage(_ language: String) {
        guard var client, client.uiLanguage != language else { return }
        client.uiLanguage = language
        self.client = client
        // Invalidate in-flight menus and details from every open window.
        for source in state?.items ?? [] { revisions[source.key, default: 0] += 1 }
        if let latest: SourceState = try? client.perform(SourceRequest(op: "state")) { state = latest }
    }

    /// Detail and aggregate-search navigation must never change the source used
    /// by Discover. Validate the origin again after crossing the async bridge.
    func browse<T: Decodable>(_ request: SourceRequest, revision: Int) async throws -> T {
        if request.op == "offlinePages" || request.op == "offlineDetail" ||
            (request.op == "image" && request.url?.hasPrefix("offline:") == true) {
            try Task.checkCancellation()
            return try await perform(request)
        }
        guard let key = request.key, let source = state?.item(key) else { throw SourceFailure("no_source") }
        guard source.enabled else { throw SourceFailure("disabled") }
        try Task.checkCancellation()
        guard self.revision(key) == revision else { throw SourceFailure("stale") }
        var bound = request
        // The actor can yield before the worker starts. Pin the script seen by
        // this window so a replacement never receives the previous query.
        bound.scriptDigest = source.scriptDigest
        bound.sessionId = source.sessionId
        let result: T = try await perform(bound)
        try Task.checkCancellation()
        guard state?.item(key) == source && self.revision(key) == revision else { throw SourceFailure("stale") }
        return result
    }

    /// Mixed feeds have no single source key. The Home feed rechecks the
    /// revision and script of every participating source across this await.
    func homeDaily(_ request: HomeDailyRequest) async throws -> BrowsePage {
        guard let client else { throw SourceFailure("storage") }
        try Task.checkCancellation()
        do {
            let page = try await Task.detached(priority: .userInitiated) {
                try Task.checkCancellation()
                return try client.perform(request)
            }.value
            try Task.checkCancellation()
            return page
        } catch let issue as SourceFailure where issue.code == "login_expired" {
            // The secondary source may have expired. Read back the core state
            // instead of showing the primary source's account form.
            let latest: SourceState = try (self.client ?? client).perform(SourceRequest(op: "state"))
            for origin in request.origins where origin.logged {
                guard let current = latest.item(origin.key), !current.logged,
                      current.scriptDigest == origin.scriptDigest,
                      state?.item(origin.key)?.logged == true else { continue }
                revisions[origin.key, default: 0] += 1
                expired.insert(origin.key)
            }
            state = latest
            throw issue
        }
    }

    func perform<T: Decodable>(_ request: SourceRequest) async throws -> T {
        guard let client else { throw SourceFailure("storage") }
        var refresh = ["enable", "grant", "setting", "login", "cookies", "web", "logout", "remove",
                       "commit", "select", "probe", "rank", "checkUpdates"].contains(request.op)
        defer {
            // Another window may already have changed the same source. Read
            // the latest in-memory state, even if this window has gone away.
            if refresh, let latest: SourceState = try? self.client?.perform(SourceRequest(op: "state")), latest != state {
                state = latest
            }
        }
        do {
            let result = try await Task.detached(priority: .userInitiated) {
                try Task.checkCancellation()
                return try client.perform(request) as T
            }.value
            if let key = request.key, ["enable", "grant", "setting", "login", "cookies", "web", "logout", "remove"].contains(request.op) {
                revisions[key, default: 0] += 1
            }
            if let key = request.key, ["login", "cookies", "web", "logout", "remove"].contains(request.op) {
                expired.remove(key)
            } else if request.op == "commit", let installed = result as? SourceState {
                revisions[installed.selected, default: 0] += 1
                expired.remove(installed.selected)
            }
            return result
        } catch let issue as SourceFailure {
            if issue.code == "login_expired", let key = request.key, !expired.contains(key) {
                refresh = true
                revisions[key, default: 0] += 1
                expired.insert(key)
            }
            throw issue
        }
    }
}

/// Sheet-local activity. Core cancels a source on disable/removal/revocation.
/// Closing a sheet drops just this response, leaving other windows alone.
@MainActor
final class SourceJob: ObservableObject {
    @Published private(set) var busy = false
    @Published var problem: SourceFailure?
    private var task: Task<Void, Never>?

    func stop() {
        task?.cancel()
        task = nil
        busy = false
        problem = nil
    }

    func start<T>(_ work: @escaping () async throws -> T, done: @escaping (T) -> Void) {
        stop()
        busy = true
        task = Task {
            do {
                let result = try await work()
                if !Task.isCancelled { done(result) }
            } catch {
                if !Task.isCancelled { problem = error as? SourceFailure ?? SourceFailure("storage") }
            }
            if !Task.isCancelled {
                busy = false
                task = nil
            }
        }
    }

    func send<T: Decodable>(_ request: SourceRequest, done: @escaping (T) -> Void) {
        start({ try await SourceStore.shared.perform(request) }, done: done)
    }

    func change(_ request: SourceRequest, done: @escaping () -> Void = {}) {
        send(request) { (_: SourceState) in done() }
    }
}
