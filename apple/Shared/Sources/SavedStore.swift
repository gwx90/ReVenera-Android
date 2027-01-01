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
    @Published private(set) var running: String?
    @Published private(set) var checking = false
    @Published private(set) var failures: Int?
    private weak var library: ReaderLibrary?
    private var worker: Task<Void, Never>?
    private var suspended = false
    #if os(iOS)
    private var allowance: UIBackgroundTaskIdentifier = .invalid
    #endif

    func connect(_ local: ReaderLibrary) {
        guard !local.isDemo, library !== local else { return }
        library = local
        local.onStar = { [weak self] book, starred in
            guard let self, self.value != nil else { return }
            if starred {
                self.send(SourceRequest(op: "favorite", book: book.savedBook, chapters: [],
                                        folder: self.value?.folders.first))
            } else {
                for item in self.value?.favorites ?? [] where item.book.identity == book.savedBook.identity {
                    self.send(item.removal)
                }
            }
        }
        local.onRead = { [weak self, weak local] book in
            guard local?.isFavorite(book.id) == true else { return }
            self?.send(book.savedBook.readRequest)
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
        let fresh: SavedLibrary = try await SourceStore.shared.perform(request)
        if request.op == "clearCache" || request.op == "cancelDownload" || request.op == "removePicture" {
            BrowseImages.shared.clear()
        }
        if let value, fresh.revision < value.revision { return value }
        if let book = request.book, book.local, request.op == "favorite" {
            library?.setFavorite(book.localID, to: true)
        }
        if request.key == "@local", request.op == "unfavorite", let id = request.id,
           !fresh.favorites.contains(where: { $0.book.local && $0.book.id == id }) {
            library?.setFavorite(TitleID(source: "local", comic: id), to: false)
        }
        problem = nil
        value = fresh
        schedule()
        return fresh
    }

    func send(_ request: SourceRequest) {
        Task {
            do { try await apply(request) }
            catch { report(error) }
        }
    }

    private func report(_ error: Error) {
        problem = error as? SourceFailure ?? SourceFailure("storage")
    }

    func checkUpdates() {
        guard !checking, let value else { return }
        checking = true
        failures = nil
        Task {
            defer { checking = false }
            do {
                let fresh = try await apply(SourceRequest(op: "checkUpdates"))
                failures = fresh.failures ?? 0
                SavedAlerts.shared.notify(new: fresh.updates, previous: value.updates)
            } catch { report(error) }
        }
    }

    private func schedule() {
        guard !suspended, worker == nil, value?.queued != nil else { return }
        worker = Task {
            defer {
                running = nil
                worker = nil
                endAllowance()
            }
            while !suspended, let next = value?.queued {
                running = next.job
                do {
                    try await apply(next.command("step"))
                } catch {
                    // Pause/removal races can invalidate this page without
                    // affecting any other queued chapter.
                    if value?.queued?.job != next.job { continue }
                    report(error)
                    break
                }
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
        guard running != nil, allowance == .invalid else { return }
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

    func count(_ link: ShelfLink, in local: ReaderLibrary) -> Int {
        switch link {
        case .updates: return value?.updates.count ?? 0
        case .pictures: return (value?.pictures.count ?? 0) + local.bookmarks.count
        case .downloads: return value?.downloads.count ?? 0
        default: return local.count(for: link)
        }
    }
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
