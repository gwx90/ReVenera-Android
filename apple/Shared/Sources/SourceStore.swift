import SwiftUI

@MainActor
final class SourceStore: ObservableObject {
    static let shared = SourceStore()

    @Published private(set) var state: SourceState?
    @Published private(set) var unavailable = false
    @Published private(set) var expired = Set<String>()
    private var client: SourceClient?
    private let rankings = RankingRequests()

    private init() { open() }

    func open() {
        unavailable = false
        Task {
            do {
                let client = try await Task.detached { try SourceClient.open() }.value
                let loaded: SourceState = try client.perform(SourceRequest(op: "state"))
                self.client = client
                state = loaded
            } catch {
                unavailable = true
            }
        }
    }

    func ranking(_ source: ManagedSource, period: String) async throws -> SourceRanking {
        try await rankings.load(source, period: period) {
            guard self.state?.current == source else { throw SourceFailure("cancelled") }
            return try await self.perform(SourceRequest(op: "rank", key: source.key, period: period))
        }
    }

    func perform<T: Decodable>(_ request: SourceRequest) async throws -> T {
        guard let client else { throw SourceFailure("storage") }
        defer {
            // Another window may already have changed the same source. Read
            // the latest in-memory state, even if this window has gone away.
            if let latest: SourceState = try? client.perform(SourceRequest(op: "state")), latest != state {
                state = latest
            }
        }
        do {
            let result = try await Task.detached(priority: .userInitiated) {
                try Task.checkCancellation()
                return try client.perform(request) as T
            }.value
            if let key = request.key, ["login", "cookies", "web", "logout", "remove"].contains(request.op) {
                expired.remove(key)
            } else if request.op == "commit", let installed = result as? SourceState {
                expired.remove(installed.selected)
            }
            return result
        } catch let issue as SourceFailure {
            if issue.code == "login_expired", let key = request.key, !Task.isCancelled {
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
