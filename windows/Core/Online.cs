using System.Security.Cryptography;
using System.Text.Json;

namespace ReVenera;

internal sealed record BrowseChoice(string Id, string Title);
internal sealed record BrowseFilter(string Title, BrowseChoice[] Options, string Value);
internal sealed record BrowseInfo(bool Search, bool Details, bool Read, BrowseChoice[] Discover, BrowseChoice[] Categories,
    BrowseFilter[] Filters, BrowseFilter[] CategoryFilters, string[] Tags, bool Suggest);
internal sealed record Suggestions(string[] Tags);
internal sealed record OnlineBook(string Key, string Id, string Title, string Subtitle, string Cover, string[] Tags, bool Details);
internal sealed record OnlineChapter(string Id, string Title, string Group)
{
    internal string Label => string.IsNullOrWhiteSpace(Title) ? "单话" : Group.Length == 0 ? Title : $"{Group} · {Title}";
}
internal sealed record OnlineDetails(OnlineBook Book, string Author, string Description, string Rating,
    OnlineChapter[] Chapters, OnlineBook[] Related, string[] Thumbnails, string[] Comments);
internal sealed record OnlinePage(OnlineBook[] Comics, bool More, string Cursor);
internal sealed record OnlinePages(string[] Images);
internal sealed record OnlineImage(byte[] Bytes);

// Store one feed per source in the navigation entry, not in global source
// preferences. A reader can then return to an aggregated search unchanged.
internal sealed class OnlineFeed(string key)
{
    public string Key => key;
    public BrowseInfo? Info { get; set; }
    public string Kind { get; set; } = "";
    public string Channel { get; set; } = "";
    public string Language { get; set; } = "";
    public string[] Options { get; set; } = [];
    public BrowseFilter[]? CategoryFilters { get; set; }
    public List<OnlineBook> Books { get; } = [];
    public int Page { get; private set; }
    public string Cursor { get; private set; } = "";
    public bool More { get; private set; }
    public string Lane { get; } = Guid.NewGuid().ToString("N");

    public object NextRequest(string keyword) => new
    {
        op = "feed", key, kind = Kind, keyword, channel = Channel, options = Options, language = Language,
        page = Page + 1, cursor = Cursor, lane = Lane
    };

    public void Reset()
    {
        Page = 0;
        More = false;
        Cursor = "";
        Books.Clear();
    }

    public void Append(OnlinePage page)
    {
        if (page.Comics.Any(book => book.Key != key)) throw new SourceFailure("wrong_source");
        Books.AddRange(page.Comics);
        Page++;
        Cursor = page.Cursor;
        More = page.More;
    }
}

internal sealed record OnlineMark(string Book, string Chapter, uint Page);

internal sealed partial class Library
{
    // Opaque IDs may contain URLs or slashes. Hash each tuple rather than
    // storing source URLs, joining IDs with separators or persisting image refs.
    private static string Identity(string a, string b) =>
        Convert.ToHexString(SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes(new[] { a, b })));

    internal uint OnlinePageFor(OnlineBook book, OnlineChapter chapter)
    {
        string title = Identity(book.Key, book.Id), part = Identity(chapter.Group, chapter.Id);
        return state.OnlineMarks.FirstOrDefault(m => m.Book == title && m.Chapter == part)?.Page ?? 0;
    }

    internal int LastChapter(OnlineDetails detail)
    {
        var title = Identity(detail.Book.Key, detail.Book.Id);
        var previous = state.OnlineMarks.FirstOrDefault(m => m.Book == title);
        return previous == null ? -1 : Array.FindIndex(detail.Chapters, c => Identity(c.Group, c.Id) == previous.Chapter);
    }

    internal void RecordOnline(OnlineBook book, OnlineChapter chapter, uint page)
    {
        var mark = new OnlineMark(Identity(book.Key, book.Id), Identity(chapter.Group, chapter.Id), page);
        if (state.OnlineMarks.FirstOrDefault() == mark) return;
        Save(state with { OnlineMarks = [mark, .. state.OnlineMarks
            .Where(m => m.Book != mark.Book || m.Chapter != mark.Chapter).Take(2047)] });
    }

    internal void RememberSearch(string keyword)
    {
        string query = keyword.Trim();
        if (query.Length is 0 or > 256 || query.Any(char.IsControl) || query.Contains("://")) return;
        Save(state with { Searches = [query, .. state.Searches.Where(t => t != query).Take(29)] });
    }

    internal void ClearSearches() => Save(state with { Searches = [] });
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
