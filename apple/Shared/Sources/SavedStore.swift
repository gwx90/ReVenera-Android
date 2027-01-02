import SwiftUI
#if os(iOS)
import UIKit
#endif

extension ShelfTitle {
    var savedBook: BrowseBook {
        BrowseBook(key: "@local", id: id.comic, title: name, subtitle: origin, cover: "", tags: [], details: false)
    }
}

extension BrowseBook {
    var localID: TitleID { TitleID(source: "local", comic: id) }
}

/// One per profile. Windows can pause or cancel a job while its page request
/// is in flight. A late reply cannot replace a newer persisted revision.
@MainActor
final class SavedStore: ObservableObject {
    static let shared = SavedStore()
    @Published private(set) var value: SavedLibrary?
    @Published private(set) var problem: SourceFailure?
    @Published private(set) var running = Set<String>()
    @Published private(set) var checking = false
    @Published private(set) var failures: Int?
    private weak var library: ReaderLibrary?
    private var stalled = Set<String>()
    private var suspended = false
    #if os(iOS)
    private var allowance: UIBackgroundTaskIdentifier = .invalid
    #endif

    @Published private(set) var preferredFolder = UserDefaults.standard.string(forKey: "saved.folder") ?? ""

    @Published private var selectedFollowFolder = UserDefaults.standard.string(forKey: "saved.follow.folder") ?? ""

    var followFolder: String {
        value?.folders.contains(selectedFollowFolder) == true ? selectedFollowFolder : ""
    }

    func follow(_ folder: String) {
        selectedFollowFolder = folder
        UserDefaults.standard.set(folder, forKey: "saved.follow.folder")
        failures = nil
    }

    var defaultFolder: String {
        if let value, value.folders.contains(preferredFolder) { return preferredFolder }
        return value?.folders.first ?? "默认收藏"
    }

    func prefer(_ folder: String) {
        preferredFolder = folder
        UserDefaults.standard.set(folder, forKey: "saved.folder")
    }

    func connect(_ local: ReaderLibrary) {
        guard !local.isDemo, library !== local else { return }
        library = local
        local.privateReading = { BrowseHistory.shared.value.privateReading }
        local.onStar = { [weak self] book, starred in
            guard let self, self.value != nil else { return }
            if starred {
                self.send(SourceRequest(op: "favorite", book: book.savedBook, chapters: [],
                                        folder: self.defaultFolder))
            } else {
                for item in self.value?.favorites ?? [] where item.book.identity == book.savedBook.identity {
                    self.send(item.removal)
                }
            }
        }
        local.onRead = { [weak self, weak local] book in
            guard local?.isFavorite(book.id) == true else { return }
            self?.send(book.savedBook.readRequest())
        }
        if SourceStore.shared.state != nil { load() }
    }

    func load() {
        Task {
            do {
                try await apply(SourceRequest(op: "library"))
                guard let library else { return }
                // Bring over pre-folder stars. Never discard a local star on an
                // unreadable source registry or when a file is temporarily absent.
                for item in library.favorites where item.file != nil {
                    guard let value, value.containing(item.savedBook).isEmpty else { continue }
                    try await apply(SourceRequest(op: "favorite", book: item.savedBook,
                                                  chapters: [], folder: value.folders.first))
                }
                SavedAlerts.shared.foreground()
            } catch { report(error) }
        }
    }

    @discardableResult
    func apply(_ request: SourceRequest) async throws -> SavedLibrary {
        let fresh: SavedLibrary
        do { fresh = try await SourceStore.shared.perform(request) }
        catch {
            // Sync commits each page. A failure on a later page must not
            // conceal books already added or the link to their source folder.
            if request.op == "syncFolder" { send(SourceRequest(op: "library")) }
            throw error
        }
        if request.op == "library" { stalled.removeAll() }
        if request.op == "resume" || request.op == "cancelDownload", let job = request.job { stalled.remove(job) }
        if request.op == "clearCache" || request.op == "cancelDownload" || request.op == "removePicture" {
            BrowseImages.shared.clear()
        }
        // An import can reference a local book already present on this device.
        // Reflect only local IDs, never file paths or remote titles.
        let current = value.flatMap { $0.revision > fresh.revision ? $0 : nil } ?? fresh
        if let library, ["favorite", "unfavorite", "importFolder", "backupApply"].contains(request.op) {
            let starred = Set(current.favorites.filter { $0.book.local }.map { $0.book.localID })
            for id in starred where library.book(id) != nil { library.setFavorite(id, to: true) }
            if request.key == "@local", request.op == "unfavorite", let id = request.id {
                let item = TitleID(source: "local", comic: id)
                if !starred.contains(item) { library.setFavorite(item, to: false) }
            }
        }
        if request.folder == preferredFolder {
            if request.op == "folder", let name = request.name { prefer(name) }
            if request.op == "removeFolder" { prefer("") }
        }
        if request.folder == selectedFollowFolder {
            if request.op == "folder", let name = request.name { follow(name) }
            if request.op == "removeFolder" { follow("") }
        }
        if current.revision > fresh.revision { return fresh }
        problem = nil
        value = fresh
        schedule()
        return fresh
    }

    func send(_ request: SourceRequest, success: @escaping () -> Void = {}) {
        Task {
            do {
                try await apply(request)
                success()
            }
            catch { report(error) }
        }
    }

    private func report(_ error: Error) {
        problem = error as? SourceFailure ?? SourceFailure("storage")
    }

    func checkUpdates() {
        guard !checking, let value else { return }
        let folder = followFolder
        checking = true
        failures = nil
        Task {
            defer { checking = false }
            do {
                let fresh = try await apply(SourceRequest(op: "checkUpdates", folder: folder))
                guard followFolder == folder, let current = self.value else { return }
                failures = fresh.failures ?? 0
                SavedAlerts.shared.notify(new: current.unread(in: folder), previous: value.unread(in: folder))
            } catch { report(error) }
        }
    }

    func reschedule() { schedule() }

    // A single archive step streams many blocks. Only observe the manifest
    // while Downloads is visible, without rescheduling or clearing failures.
    func observeProgress() async {
        while !Task.isCancelled {
            do {
                try await Task.sleep(nanoseconds: 1_000_000_000)
                let snapshot: SavedLibrary = try await SourceStore.shared.perform(SourceRequest(op: "library"))
                if snapshot.revision > (value?.revision ?? 0) { value = snapshot }
            } catch { return }
        }
    }

    private func schedule() {
        let policy = PreferenceCenter.shared.model
        guard !suspended, !policy.offline, let value else { return }
        let capacity = min(4, max(1, policy.parallel))
        // Reconsider ordering after every page. Never schedule two writers
        // for one job, or retry an uncommitted storage failure in a hot loop.
        for item in value.pending where running.count < capacity {
            guard !stalled.contains(item.job), running.insert(item.job).inserted else { continue }
            Task {
                do { try await apply(item.command("step")) }
                catch {
                    if self.value?.downloads.first(where: { $0.job == item.job })?.status == "queued" {
                        stalled.insert(item.job)
                        report(error)
                    }
                }
                running.remove(item.job)
                schedule()
                if running.isEmpty { endAllowance() }
            }
        }
    }

    func active() {
        suspended = false
        endAllowance()
        schedule()
        if value != nil { SavedAlerts.shared.foreground() }
    }

    func background() {
        #if os(iOS)
        guard !running.isEmpty, allowance == .invalid else { return }
        allowance = UIApplication.shared.beginBackgroundTask(withName: "保存漫画章节") { [weak self] in
            self?.suspended = true
            self?.endAllowance()
        }
        if allowance == .invalid { suspended = true }
        #endif
    }

    private func endAllowance() {
        #if os(iOS)
        if allowance != .invalid {
            UIApplication.shared.endBackgroundTask(allowance)
            allowance = .invalid
        }
        #endif
    }

    func history(in local: ReaderLibrary) -> [HistoryItem] {
        let titles = local.recent
        let preferences = local.isDemo ? BrowsePreferences() : BrowseHistory.shared.value
        let recent = preferences.recent(local: local.historyRows(titles), saved: local.isDemo ? nil : value)
        return recent.map { row in
            HistoryItem(row: row, local: row.local.map { titles[$0] })
        }
    }

    func count(_ link: ShelfLink, in local: ReaderLibrary) -> Int {
        switch link {
        case .history: return history(in: local).count
        case .updates: return value?.unread(in: followFolder).count ?? 0
        case .pictures: return (value?.pictures.count ?? 0) + local.bookmarks.count
        case .downloads: return value?.downloads.count ?? 0
        default: return local.count(for: link)
        }
    }
}

struct HistoryItem: Identifiable {
    let row: RecentRead
    let local: ShelfTitle?
    var id: String { row.id }
    var launch: SavedLaunch? { row.book.map { SavedLaunch(book: $0, offline: row.offline) } }
}

struct SavedStatus: View {
    @ObservedObject private var store = SavedStore.shared
    @ObservedObject private var sources = SourceStore.shared

    var body: some View {
        if let error = store.problem {
            Label(error.message, systemImage: "exclamationmark.triangle")
            Button("重新载入", action: store.load)
        } else if sources.unavailable {
            Text(SourceFailure("storage").message)
            Button("重试", action: sources.open)
        } else if store.value == nil {
            ProgressView("正在打开收藏和下载")
        }
    }
}
