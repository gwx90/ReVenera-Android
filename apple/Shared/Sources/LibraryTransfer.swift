import Foundation
import Combine

struct RestorePlan: Identifiable {
    let id = UUID()
    let content: String
    let excluded: [String]
    let preview: BackupPreview
    let mapping, fingerprints: [String: String]
    let local, pictures: [LocalPosition]
    let previousLocal, previousPictures: [LocalPosition]
    let previousOnline: [OnlinePosition]
    let previousBooks: [ShelfTitle]
    let previousPreferences: ReaderPreferences
    let requiredCopies: Set<String>
    let missingCopies, omittedRemoteData: Bool

    var complete: Bool { unmatched == 0 && !missingCopies && !omittedRemoteData }

    var unmatched: Int {
        (preview.host.local?.count ?? 0) - local.count + (preview.host.pictures?.count ?? 0) - pictures.count
    }
}

@MainActor
final class LibraryTransfer: ObservableObject {
    static let shared = LibraryTransfer()
    @Published private(set) var applying = false

    func export(_ library: ReaderLibrary, excluding: [String]) async throws -> String {
        let settings = PreferenceCenter.shared.model
        let prefs = !excluding.contains("preferences")
        let history = !excluding.contains("history")
        let positions = library.localPositions.map { point in
            var point = point
            let key = BrowseIdentity(source: "@local", comic: point.id).preferenceID
            if prefs { point.mode = settings.portableMode(for: key) }
            return point
        }
        let online = BrowseHistory.shared.value.positions
        let host = BackupHost(local: history ? positions : nil,
                              pictures: excluding.contains("pictures") ? nil : library.localPictures,
                              online: history ? online : nil, preferences: prefs ? settings.portable : nil)
        let files = BookFiles(library.books)
        let result = try await Task.detached { try files.forExport(host) }.value
        let request = SourceRequest(op: "backupExport", host: result, exclude: excluding)
        let data: BackupText = try await SourceStore.shared.perform(request)
        return data.content
    }

    func prepare(_ content: String, for library: ReaderLibrary, excluding: [String],
                 remote: Bool = false) async throws -> RestorePlan {
        let request = SourceRequest(op: "backupInspect", content: content, exclude: excluding)
        let preview: BackupPreview = try await SourceStore.shared.perform(request)
        let books = library.books
        let files = BookFiles(books)
        let result = try await Task.detached {
            try files.forImport(preview.host, favorites: Set(preview.localFavorites ?? []), hints: preview.fileHints ?? [:])
        }.value
        return RestorePlan(content: content, excluded: excluding, preview: preview,
                           mapping: result.mapping, fingerprints: result.fingerprints,
                           local: result.local, pictures: result.pictures, previousLocal: library.localPositions,
                           previousPictures: library.localPictures, previousOnline: BrowseHistory.shared.value.positions,
                           previousBooks: books, previousPreferences: PreferenceCenter.shared.model,
                           requiredCopies: preview.requiredCopies(mapping: result.mapping), missingCopies: result.missing,
                           omittedRemoteData: remote && preview.omitsData)
    }

    func apply(_ plan: RestorePlan, to library: ReaderLibrary) async throws {
        let settings = PreferenceCenter.shared
        let history = BrowseHistory.shared
        guard !applying else { throw SourceFailure("conflict") }
        applying = true
        defer { applying = false }
        let files = BookFiles(library.books)
        let expected = plan.fingerprints
        let verified = await Task.detached { files.unchanged(expected) }.value
        try Task.checkCancellation()
        guard verified, library.books == plan.previousBooks, settings.model == plan.previousPreferences,
              history.value.positions == plan.previousOnline, library.localPositions == plan.previousLocal,
              library.localPictures == plan.previousPictures else { throw SourceFailure("conflict") }
        // Portable v1 orders each list independently. Use the same import
        // time for both, then order subsequent reads by the displayed page.
        let order = ReaderPage.stamp
        let rollback = try library.mergePositions(plan.local, marks: plan.pictures, order: order)
        let previous = history.value
        let host = plan.preview.host
        if let online = host.online { history.value.merge(positions: online, order: order) }
        var updated = settings.model
        if let prefs = host.preferences { updated.merge(prefs) }
        if !plan.excluded.contains("preferences") {
            for position in plan.local where position.mode != nil {
                let key = BrowseIdentity(source: "@local", comic: position.id).preferenceID
                var layer = updated.layer(.work(key))
                layer.apply(mode: position.mode)
                updated.set(.work(key), to: layer)
            }
        }
        settings.model = updated
        do {
            let request = SourceRequest(op: "backupApply", content: plan.content, exclude: plan.excluded,
                                        localMap: plan.mapping, revision: plan.preview.revision)
            try await SavedStore.shared.apply(request)
        } catch {
            rollback()
            history.value = previous
            settings.model = plan.previousPreferences
            throw error
        }
    }
}
