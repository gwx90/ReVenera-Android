import Foundation
import ReVeneraCore

/// Resolve every selected identity before granting permission. A missing or
/// disabled secondary source cannot silently shrink a saved consent scope.
struct HomeSourceSelection: Hashable {
    let origins: [HomeDailyRequest.Origin]
    private let primary: String
    private let additional: [String: String]

    init?(slot: LocalModule, state: SourceState?) {
        let keys = slot.sourceKeys
        let tagged = !slot.tags.isEmpty
        guard let state, slot.kind.online, slot.sourceKey != nil, slot.validTags,
              keys.count <= LocalModule.maxSources, Set(keys).count == keys.count,
              slot.kind == .sourceDaily || (keys.count == 1 && !tagged) else { return nil }
        var items = [HomeDailyRequest.Origin]()
        for key in keys {
            guard let item = state.item(key), item.enabled, let digest = item.scriptDigest,
                  digest.utf8.count == 64 else { return nil }
            let channel = key == slot.sourceKey && !tagged ? slot.channel ?? "" : ""
            items.append(.init(key: key, scriptDigest: digest, channel: channel, logged: item.logged))
        }
        guard let first = items.first else { return nil }
        origins = items
        primary = first.scriptDigest
        additional = Dictionary(uniqueKeysWithValues: items.dropFirst().map { ($0.key, $0.scriptDigest) })
    }

    func approved(by slot: LocalModule) -> Bool {
        slot.approves(primary, additional: additional)
    }

    func approve(_ slot: inout LocalModule) {
        slot.approveScript(primary, additional: additional)
    }
}

/// One window's in-memory feed. A changed day, account, script or grant
/// discards both the previous cursor and the cards created from it.
struct HomeSourceFeed: Hashable {
    let slot: LocalModule
    let day: Int32
    private let selected: HomeSourceSelection
    private let versions: [String: Int]

    init?(slot: LocalModule, state: SourceState?, revisions: [String: Int], day: Int32) {
        guard let selected = HomeSourceSelection(slot: slot, state: state), selected.approved(by: slot) else { return nil }
        self.slot = slot
        self.day = day
        self.selected = selected
        let keys = Set(slot.sourceKeys)
        versions = revisions.filter { keys.contains($0.key) && $0.value != 0 }
    }

    func revision(for key: String) -> Int { versions[key, default: 0] }
    var revision: Int { revision(for: slot.sourceKey ?? "") }

    func permits(_ action: String, layout: LocalLayout, editing: Bool, state: SourceState?,
                 revisions: [String: Int], day: Int32) -> Bool {
        guard self == Self(slot: slot, state: state, revisions: revisions, day: day),
              layout.permits(action, for: slot, editing: editing) else { return false }
        if slot.kind == .sourceRanking {
            guard let source = state?.item(slot.sourceKey ?? "") else { return false }
            return source.rankingProblem == nil && source.periods.contains { $0.id == slot.period }
        }
        return slot.kind == .sourceDaily
    }

    func daily(lane: String, batch: Int32, language: String = "") throws -> HomeDailyRequest {
        guard slot.mixed, batch >= 0, lane.utf8.count <= 220 else { throw SourceFailure("invalid_arguments") }
        return HomeDailyRequest(lane: lane, origins: selected.origins, tags: slot.tags, day: day,
                                language: slot.tags.isEmpty ? "" : language, batch: batch)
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
                batch: Int32, previous: [BrowseIdentity] = []) -> Result {
        let ranking = slot.kind == .sourceRanking
        let candidates = books.map {
            RuleComic(key: $0.moduleKey, title: $0.title, subtitle: $0.subtitle, description: "", tags: $0.tags)
        }
        let allowed = slot.sourceKeys
        let selected = Set(allowed)
        let read = ranking ? [] : books.filter { selected.contains($0.key) && progress.hasRead($0.identity) }.map(\.moduleKey)
        let offline = ranking ? [] : downloads.filter { $0.complete && selected.contains($0.book.key) }.map { $0.book.moduleKey }
        let words = blocked.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
        let limit = ranking ? (Int(batch) + 1) * slot.limit : slot.limit
        let seen = ranking ? [] : previous.map { RuleBookKey(sourceKey: $0.source, id: $0.comic) }
        let result = dailyRefresh(books: candidates, allowed: allowed, blocked: words, read: read,
                                  downloaded: offline, ranking: ranking, day: day, seed: 0,
                                  limit: Int32(clamping: limit), batch: batch, previous: seen)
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

    func choices(_ slot: LocalModule, in layout: LocalLayout, state: SourceState?, revisions: [String: Int],
                 day: Int32 = LocalModule.day(Date())) -> [BrowseChoice] {
        guard let menu = entries[slot.id], menu.feed.slot.sourceKey == slot.sourceKey,
              menu.feed.permits("read", layout: layout, editing: false, state: state,
                                revisions: revisions, day: day) else { return [] }
        return menu.channels
    }
}

private extension BrowseBook {
    var moduleKey: RuleBookKey { RuleBookKey(sourceKey: key, id: id) }
}
