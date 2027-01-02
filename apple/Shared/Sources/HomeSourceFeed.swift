import Foundation
import ReVeneraCore

/// One window's in-memory feed. A changed day, account, script or grant
/// discards both the previous cursor and the cards created from it.
struct HomeSourceFeed: Hashable {
    let slot: LocalModule
    let revision: Int
    let day: Int32

    func permits(_ action: String, layout: LocalLayout, editing: Bool, source: ManagedSource?,
                 revision: Int, day: Int32) -> Bool {
        guard self.day == day, self.revision == revision, let source, source.enabled,
              source.key == slot.sourceKey, slot.approves(source.scriptDigest),
              layout.permits(action, for: slot, editing: editing) else { return false }
        if slot.kind == .sourceRanking {
            return source.rankingProblem == nil && source.periods.contains { $0.id == slot.period }
        }
        return slot.kind == .sourceDaily
    }

    func query(discover: [BrowseChoice] = []) throws -> BrowseQuery {
        guard let key = slot.sourceKey else { throw SourceFailure("no_source") }
        if slot.kind == .sourceRanking {
            guard let period = slot.period else { throw SourceFailure("no_ranking") }
            return BrowseQuery(key: key, revision: revision, kind: .rank, channel: period)
        }
        guard slot.kind == .sourceDaily, let first = discover.first else { throw SourceFailure("no_discovery") }
        let channel = slot.channel ?? first.id
        guard discover.contains(where: { $0.id == channel }) else { throw SourceFailure("missing_channel") }
        return BrowseQuery(key: key, revision: revision, kind: .discover, channel: channel)
    }

    struct Row: Identifiable {
        let book: BrowseBook
        let rank: Int?
        var id: BrowseIdentity { book.identity }
    }

    struct Result {
        let rows: [Row]
        let more: Bool
    }

    func select(_ books: [BrowseBook], blocked: String, progress: BrowsePreferences, downloads: [SavedDownload],
                batch: Int32) -> Result {
        let ranking = slot.kind == .sourceRanking
        let candidates = books.map {
            RuleComic(key: $0.moduleKey, title: $0.title, subtitle: $0.subtitle, description: "", tags: $0.tags)
        }
        let read = ranking ? [] : books.filter { progress.hasRead($0.identity) }.map(\.moduleKey)
        let offline = ranking ? [] : downloads.filter { $0.complete && $0.book.key == slot.sourceKey }.map { $0.book.moduleKey }
        let words = blocked.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
        let limit = ranking ? (Int(batch) + 1) * slot.limit : slot.limit
        let result = homeOnline(books: candidates, allowed: [slot.sourceKey ?? ""], blocked: words, read: read,
                                downloaded: offline, ranking: ranking, day: day, seed: 0,
                                limit: Int32(clamping: limit), batch: batch)
        return Result(rows: result.indices.map {
            Row(book: books[Int($0)], rank: ranking ? Int($0) + 1 : nil)
        }, more: Int(result.total) > limit)
    }
}

/// The native editor reads metadata from an approved Home request only.
/// A copied, revoked or replaced instance cannot inherit another menu.
struct HomeSourceMenus {
    private var entries = [String: (feed: HomeSourceFeed, channels: [BrowseChoice])]()

    mutating func remember(_ channels: [BrowseChoice], for feed: HomeSourceFeed, in layout: LocalLayout) {
        guard feed.slot.kind == .sourceDaily, layout.permits("read", for: feed.slot) else { return }
        entries = entries.filter { layout.slots.contains($0.value.feed.slot) }
        var seen = Set<String>()
        entries[feed.slot.id] = (feed, channels.filter { seen.insert($0.id).inserted })
    }

    func choices(_ slot: LocalModule, in layout: LocalLayout, source: ManagedSource, revision: Int,
                 day: Int32 = LocalModule.day(Date())) -> [BrowseChoice] {
        guard source.key == slot.sourceKey, let menu = entries[slot.id],
              menu.feed.permits("read", layout: layout, editing: false, source: source,
                                revision: revision, day: day) else { return [] }
        return menu.channels
    }
}

private extension BrowseBook {
    var moduleKey: RuleBookKey { RuleBookKey(sourceKey: key, id: id) }
}
