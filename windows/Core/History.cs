namespace ReVenera;

// The portable file contains digests. Keep the small, routable part of a
// book locally, away from image URLs, account data and portable positions.
internal sealed record HistoryTitle(string Key, string Id, string Title)
{
    internal OnlineBook Book => new(Key, Id, Title.Length == 0 ? Id : Title, "", "", [], true);
}

internal sealed record HistoryEntry(string Key, string? Local, OnlineMark? Position, OnlineBook? Book, bool Offline);

internal partial record Preferences
{
    public Dictionary<string, HistoryTitle> OnlineTitles { get; init; } = [];
    public Dictionary<string, long> LocalOrder { get; init; } = [];
}

internal sealed partial class Library
{
    private sealed record HistoryRow(string Book, string Chapter, long Order);
    private sealed record HistoryPlan(int[] Positions, int[] Recent);

    private static HistoryPlan Plan(IEnumerable<HistoryRow> rows, int incoming = 0,
                                   bool privateMode = false, IEnumerable<string>? deleted = null) =>
        SharedRules.Call<HistoryPlan>(new { op = "readerHistory", rows, incoming, privateMode, deleted = deleted ?? [] },
                                      maximum: 2 << 20);

    private static OnlineMark[] MergeOnline(OnlineMark[] current, OnlineMark[] incoming,
                                             bool privateMode = false, IEnumerable<string>? deleted = null)
    {
        OnlineMark[] all = [.. incoming, .. current];
        var plan = Plan(all.Select(m => new HistoryRow(m.Book, m.Chapter, m.Order)), incoming.Length, privateMode, deleted);
        return plan.Positions.Select(i => all[i]).ToArray();
    }

    private static string[] LocalHistory(IEnumerable<string> names, Dictionary<string, long> order,
                                         IEnumerable<string>? deleted = null)
    {
        var rows = names.Select(id => new HistoryRow(id, "", order.GetValueOrDefault(id))).ToArray();
        return Plan(rows, deleted: deleted).Recent.Select(i => rows[i].Book).ToArray();
    }

    private static void RememberTitle(Dictionary<string, HistoryTitle> titles, string digest, HistoryTitle candidate)
    {
        var title = SharedRules.Call<string?>(new
        {
            op = "readerTitle", source = candidate.Key, candidate.Id, candidate.Title
        });
        if (title != null && Identity(candidate.Key, candidate.Id) == digest)
            titles[digest] = candidate with { Title = title };
    }

    // An imported mark may have no title or reversible source ID. Link only
    // an exact source/work pair. A detail view does not advance a bookmark.
    internal void LinkHistory(OnlineDetails detail)
    {
        if (ReadOnly || state.PrivateReading || state.OnlineMarks.Length == 0) return;
        var book = detail.Book;
        string key = ReaderKey(book), legacy = Legacy(book.Key, book.Id);
        var old = state.OnlineMarks.Where(m => m.Book == legacy).ToArray();
        if (old.Length == 0 && (state.OnlineTitles.ContainsKey(key) || !state.OnlineMarks.Any(m => m.Book == key))) return;
        var titles = new Dictionary<string, HistoryTitle>(state.OnlineTitles);
        RememberTitle(titles, key, new(book.Key, book.Id, book.Title));
        var marks = state.OnlineMarks;
        if (old.Length > 0)
        {
            // Upgrade all unambiguous older Windows tuples, even when the
            // reader only visits one of the downloaded chapters.
            var matches = ChapterMarks(Catalog(detail).Chapters, old, complete: false);
            var mapped = new Dictionary<string, string>();
            for (int i = 0; i < matches.Length; i++)
                if (matches[i] is { } mark)
                    mapped[mark.Chapter] = Identity(detail.Chapters[i].Group, detail.Chapters[i].Id);
            if (mapped.Count != 0)
                marks = MergeOnline(marks.Select(m => m.Book == legacy && mapped.TryGetValue(m.Chapter, out var part)
                    ? m with { Book = key, Chapter = part } : m).ToArray(), []);
        }
        if (marks != state.OnlineMarks || titles.Count > state.OnlineTitles.Count)
            Save(state with { OnlineTitles = titles, OnlineMarks = marks });
    }

    internal void RecordOnline(OnlineBook book, OnlineChapter chapter, uint page, uint total = 0)
    {
        var mark = new OnlineMark(ReaderKey(book), Identity(chapter.Group, chapter.Id), page, total, DateTime.UtcNow.Ticks);
        var legacy = Legacy(book.Key, book.Id);
        var oldPart = Legacy(chapter.Group, chapter.Id);
        // Upgrade the old digest only when the original pair is available.
        var current = state.OnlineMarks.Select(m => m.Book == legacy && m.Chapter == oldPart
            ? m with { Book = mark.Book, Chapter = mark.Chapter } : m).ToArray();
        var marks = MergeOnline(current, [mark], state.PrivateReading);
        if (state.PrivateReading) return;
        var titles = new Dictionary<string, HistoryTitle>(state.OnlineTitles);
        RememberTitle(titles, mark.Book, new(book.Key, book.Id, book.Title));
        Save(state with { OnlineMarks = marks, OnlineTitles = titles });
    }

    internal HistoryEntry[] History => Recent(null);

    internal HistoryEntry[] Recent(CollectionState? collection)
    {
        var known = state.OnlineTitles.ToDictionary(pair => pair.Key, pair => pair.Value.Book);
        if (collection != null)
        {
            foreach (var book in collection.Favorites.Select(f => f.Book).Concat(collection.Downloads.Select(d => d.Book))
                                           .Concat(collection.Pictures.Select(p => p.Book)).Where(book => !book.Local))
                known[ReaderKey(book)] = book;
        }
        // A pre-portable Windows mark is recognizable only for a known book.
        var aliases = known.ToDictionary(p => Legacy(p.Value.Key, p.Value.Id), p => p.Key);
        var local = state.History.Where(Books.Contains).ToArray();
        var rows = local.Select(id => new HistoryRow(id, "", state.LocalOrder.GetValueOrDefault(id)))
            .Concat(state.OnlineMarks.Select(m => new HistoryRow(aliases.GetValueOrDefault(m.Book, m.Book),
                                                                 m.Chapter, m.Order))).ToArray();
        return Plan(rows).Recent.Select(i =>
        {
            var key = rows[i].Book;
            if (i < local.Length) return new HistoryEntry(key, key, null, null, false);
            var mark = state.OnlineMarks[i - local.Length];
            var book = known.GetValueOrDefault(key);
            var offline = book != null && collection?.Downloads.Any(d => d.Book.Same(book) &&
                d.Status == "complete" && (Identity(d.Chapter.Group, d.Chapter.Id) == mark.Chapter ||
                    Legacy(d.Chapter.Group, d.Chapter.Id) == mark.Chapter)) == true;
            return new HistoryEntry(key, null, mark, book, offline);
        }).ToArray();
    }

    internal void ClearHistory(IEnumerable<HistoryEntry>? selection = null)
    {
        var entries = selection?.ToArray();
        var local = entries == null ? state.History : entries.Where(e => e.Local != null).Select(e => e.Local!);
        var next = WithoutProgress(local);
        var deleted = entries == null ? state.OnlineMarks.Select(m => m.Book).ToHashSet() :
            entries.Where(e => e.Position != null).Select(e => e.Key).ToHashSet();
        foreach (var entry in entries ?? [])
            if (entry.Book is { } book) deleted.Add(Legacy(book.Key, book.Id));
        Save(next with
        {
            OnlineMarks = MergeOnline(state.OnlineMarks, [], deleted: deleted),
            OnlineTitles = entries == null ? [] : state.OnlineTitles.Where(p => !deleted.Contains(p.Key)).ToDictionary(),
            Pending = entries == null ? [] : state.Pending
        });
    }
}
