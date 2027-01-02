using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ReVenera;

internal sealed record BrowseChoice(string Id, string Title);
internal sealed record BrowseFilter(string Title, BrowseChoice[] Options, string Value);
internal sealed record BrowseInfo(bool Search, bool Details, bool Read, BrowseChoice[] Discover, BrowseChoice[] Categories,
    BrowseFilter[] Filters, BrowseFilter[] CategoryFilters, string[] Tags, bool Suggest, bool Remote = false,
    Dictionary<string, string>? TagLabels = null, BrowseChoice[]? Ranking = null);
internal sealed record Suggestions(string[] Tags, Dictionary<string, string>? TagLabels = null, string[]? CustomTags = null);
internal sealed record TagInput(string Keyword);
internal sealed record DirectMatch(string? Id, bool Details, bool Link);
internal sealed record OnlineBook(string Key, string Id, string Title, string Subtitle, string Cover, string[] Tags, bool Details,
                                  string? FavoriteId = null, string? Description = null, Dictionary<string, string>? TagLabels = null)
{
    internal bool Local => Key == "@local";
    internal bool Same(OnlineBook other) => (Key, Id) == (other.Key, other.Id);
    internal object Rule() => new
    {
        key = HomeBookKey.From(this), Title, Subtitle, description = Description ?? "",
        tags = TagLabels == null ? Tags.AsEnumerable() : Tags.Concat(TagLabels.Values)
    };
}
internal sealed record OnlineChapter(string Id, string Title, string Group)
{
    internal bool Same(OnlineChapter other) => (Group, Id) == (other.Group, other.Id);
    internal object Pages(OnlineBook book, bool offline) => new
    {
        op = offline ? "offlinePages" : "pages", book.Key, book.Id, chapter = Id, Group
    };
    internal string Label => string.IsNullOrWhiteSpace(Title) ? "单话" : Group.Length == 0 ? Title : $"{Group} · {Title}";
}
internal sealed record OnlineArchive(string Id, string Title, string Description);
internal sealed record OnlineArchives(OnlineArchive[] Items, string ScriptDigest)
{
    internal object Enqueue(OnlineBook book, int index) =>
        new { op = "enqueue", book, archive = Items[index].Id, ScriptDigest };
}
internal sealed record OnlineTag(string Keyword, string Namespace, string Label);
internal sealed record OnlineDetails(OnlineBook Book, string Author, string Description, string Rating,
    OnlineChapter[] Chapters, OnlineBook[] Related, string[] Thumbnails, string[] Comments, bool Remote = false, string UpdateTime = "",
    bool TagTarget = false, Dictionary<string, string>? TagNamespaces = null, OnlineTag[]? TagEntries = null,
    bool Archives = false)
{
    internal OnlineTag[] DisplayTags => TagEntries is { Length: > 0 } entries ? entries :
        Book.Tags.Select(tag => new OnlineTag(tag, TagNamespaces?.GetValueOrDefault(tag) ?? "", Book.TagLabels?.GetValueOrDefault(tag) ?? tag)).ToArray();

    internal object TagRequest(OnlineTag tag, string scriptDigest, string? sessionId = null) => new
    {
        op = "tagTarget", Book.Key, scriptDigest, sessionId, keyword = tag.Keyword, @namespace = tag.Namespace
    };
}
internal sealed record TagDestination(string Kind, string Keyword, string Channel, string[] Options);
internal sealed record OnlinePage(OnlineBook[] Comics, bool More, string Cursor, int? LastPage = null);
internal sealed record OnlinePages(string[] Images);
internal sealed record OnlineImage(byte[] Bytes);

// Store one feed per source in the navigation entry, not in global source
// preferences. A reader can then return to an aggregated search unchanged.
internal sealed class OnlineFeed(string key, string scriptDigest, string? sessionId = null)
{
    public string Key => key;
    internal string? SessionId { get; set; } = sessionId;
    public BrowseInfo? Info { get; set; }
    public string Kind { get; set; } = "";
    public string Channel { get; set; } = "";
    public string Language { get; set; } = "";
    public string[] Options { get; set; } = [];
    public BrowseFilter[]? CategoryFilters { get; set; }
    private readonly HashSet<string> seen = new(StringComparer.Ordinal);
    private readonly Queue<string> cursors = new();
    private int? lastPage;
    public List<OnlineBook> Books { get; } = [];
    public int Page { get; private set; }
    public string Cursor { get; private set; } = "";
    public bool More { get; private set; }
    public string Lane { get; } = Guid.NewGuid().ToString("N");

    public object NextRequest(string keyword) => new
    {
        op = "feed", key, scriptDigest, SessionId, kind = Kind, keyword, channel = Channel, options = Options,
        language = Kind == "search" && SearchScope.SupportsLanguage(key, keyword) ? Language : "",
        page = Page + 1, cursor = Cursor, knownCursors = cursors.ToArray(), lastPage, lane = Lane
    };

    public void BindFilters(BrowseFilter[] filters)
    {
        if (filters.Length == 0) return;
        var previous = Options;
        Options = filters.Select((filter, index) =>
            index < previous.Length && previous[index].Length > 0 && filter.Options.Any(o => o.Id == previous[index]) ?
                previous[index] : filter.Value).ToArray();
    }

    public void Reset()
    {
        Page = 0;
        More = false;
        Cursor = "";
        cursors.Clear();
        lastPage = null;
        Books.Clear();
        seen.Clear();
    }

    public void Append(OnlinePage page)
    {
        if (page.Comics.Any(book => book.Key != key)) throw new SourceFailure("wrong_source");
        // A feed is already scoped to one source. Retain its first occurrence
        // in server order while still advancing through overlapping pages.
        foreach (var book in page.Comics)
            if (seen.Add(book.Id)) Books.Add(book);
        Page++;
        Cursor = page.Cursor;
        if (Cursor.Length > 0)
        {
            cursors.Enqueue(Cursor);
            if (cursors.Count > 32) cursors.Dequeue();
        }
        lastPage = page.LastPage;
        More = page.More;
    }
}

// Reserved targets cannot collide with a source key (letters, digits, underscore).
internal sealed record SearchScope(string Target, string[] Keys)
{
    internal const string All = "*";
    internal const string Custom = "@";

    internal SourceItem[] Resolve(IEnumerable<SourceItem> items)
    {
        var sources = items.Where(i => i.Enabled && i.CanFind).ToDictionary(i => i.Key);
        string[]? selected = Target switch
        {
            All => null,
            Custom => Keys,
            _ => [Target]
        };
        return SharedRules.Call<string[]>(new { op = "searchSources", available = sources.Keys, selected })
            .Select(key => sources[key]).ToArray();
    }

    internal static bool SupportsLanguage(string key, string keyword) =>
        SharedRules.Call<bool>(new { op = "sourceLanguageFilter", key, keyword });

    internal static bool IsLink(string text) =>
        SharedRules.Call<bool>(new { op = "sourceIsLink", text });
}

internal sealed record OnlineMark(string Book, string Chapter, uint Page, uint Total = 0, long Order = 0);

[JsonConverter(typeof(JsonStringEnumConverter<ReaderTargetKind>))]
internal enum ReaderTargetKind { Manual, Unread, Resumed, Missing }
internal sealed record ReaderTarget(int Index, uint Page, ReaderTargetKind Kind);

internal sealed partial class Library
{
    // Opaque IDs may contain URLs or slashes. Hash each tuple rather than
    // storing source URLs, joining IDs with separators or persisting image refs.
    internal static string Identity(string first, string second) =>
        SharedRules.Call<string>(new { op = "identity", first, second });

    // Do not guess the contents of an old Windows digest. Upgrade it when
    // a user opens the corresponding book and the two original IDs are known.
    private static string Legacy(string a, string b) =>
        Convert.ToHexString(SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes(new[] { a, b })));

    internal static string ReaderKey(OnlineBook book) => Identity(book.Key, book.Id);
    internal static string ReaderKey(string file) => Identity("@local", file);
    internal static string NotificationId(OnlineBook book) => ReaderKey(book);

    private sealed record CatalogEntry(string Group, string Id, string Legacy);
    private (CatalogEntry[] Chapters, OnlineMark[] Marks) Catalog(OnlineDetails detail)
    {
        var title = ReaderKey(detail.Book);
        var legacy = Legacy(detail.Book.Key, detail.Book.Id);
        // Older Windows marks used a second digest for each chapter.
        var history = state.OnlineMarks.Where(m => m.Book == title || m.Book == legacy).ToArray();
        bool old = history.Any(m => m.Book == legacy);
        var chapters = detail.Chapters.Select(c =>
            new CatalogEntry(c.Group, c.Id, old ? Legacy(c.Group, c.Id) : "")).ToArray();
        return (chapters, history);
    }

    internal static int ChapterIndex(OnlineDetails detail, OnlineChapter chapter) =>
        SharedRules.Call<int>(new
        {
            op = "chapterIndex", key = Identity(chapter.Group, chapter.Id),
            chapters = detail.Chapters.Select(c => new CatalogEntry(c.Group, c.Id, ""))
        });

    internal OnlineMark?[] ChapterMarks(OnlineDetails detail, bool complete)
    {
        var (chapters, marks) = Catalog(detail);
        return ChapterMarks(chapters, marks, complete);
    }

    private static OnlineMark?[] ChapterMarks(CatalogEntry[] chapters, OnlineMark[] marks, bool complete)
    {
        var indices = SharedRules.Call<int[]>(new
        {
            op = "chapterMarks", chapters, complete, keys = marks.Select(m => m.Chapter)
        }, maximum: 2 << 20);
        return indices.Select(index => index < 0 ? null : marks[index]).ToArray();
    }

    internal ReaderTarget Target(OnlineDetails detail, bool complete, int? selected = null)
    {
        var (chapters, history) = Catalog(detail);
        return SharedRules.Call<ReaderTarget>(new
        {
            op = "target", complete, selected, chapters,
            marks = history.Select(m => new { key = m.Chapter, m.Page })
        });
    }

    private static string[] SearchHistory(string[] entries, string? add = null, string? remove = null, bool clear = false) =>
        SharedRules.Call<string[]>(new { op = "searchHistory", entries, add, remove, clear });

    private void EditSearches(string[] entries)
    {
        if (!entries.SequenceEqual(state.Searches)) Save(state with { Searches = entries });
    }

    internal void RememberSearch(string keyword)
    {
        if (!state.PrivateReading) EditSearches(SearchHistory(state.Searches, add: keyword));
    }
    internal void RemoveSearch(string keyword) => EditSearches(SearchHistory(state.Searches, remove: keyword));
    internal void ClearSearches() => EditSearches(SearchHistory(state.Searches, clear: true));

    internal void SetSearchScope(SearchScope scope)
    {
        if (scope.Target == SearchScope.Custom && scope.Keys.Length == 0)
            throw new InvalidDataException("请至少选择一个来源。");
        var next = state with { SearchScope = scope with { Keys = scope.Keys.Distinct().ToArray() } };
        if (ReadOnly) state = next; // Session only. Never replace a damaged file.
        else Save(next);
    }

}

internal sealed partial class SourceShelf
{
    private static readonly SemaphoreSlim feeds = new(4);
    private static readonly SemaphoreSlim images = new(3);

    // The native cancel(key) covers the whole source. A cancelled thumbnail
    // must not cancel pages or a new search for that same source. Feed requests
    // carry their own lane and all callers check their view token on return.
    internal async Task<T> Browse<T>(object request, CancellationToken token) where T : class
    {
        var gate = typeof(T) == typeof(OnlineImage) ? images : feeds;
        await gate.WaitAsync(token);
        try
        {
            var result = await Task.Run(() => Request<T>(request, token, null), token);
            token.ThrowIfCancellationRequested();
            return result;
        }
        finally { gate.Release(); }
    }
}
