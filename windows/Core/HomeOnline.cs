using System.Text.Json.Serialization;

namespace ReVenera;

internal sealed record HomeBookKey([property: JsonPropertyName("source_key")] string Source, string Id)
{
    internal static HomeBookKey From(OnlineBook book) => new(book.Key, book.Id);
}

// Keep only the previous batch's identities when navigating away. The same
// saved daily module can restore its selection without keeping artwork alive.
internal sealed record HomeRotation(HomeFeed Feed, DateOnly Day, int Number, HomeBookKey[] Previous)
{
    internal bool Matches(HomeFeed feed, DateOnly date) => Feed == feed && Day == date;
}

internal sealed partial class Library
{
    // Pass only identities and filterable fields. URLs, image references,
    // credentials and filenames do not belong to the recommendation engine.
    internal HomePage<OnlineBook> OnlinePicks(HomeFeed feed, IReadOnlyList<OnlineBook> books, bool more,
                                               CollectionState? collection, DateOnly date, int batch, int limit,
                                               HomeBookKey[] previous, int seed = 0)
    {
        if (feed.Online == null || !Permits(feed, "read")) throw new SourceFailure("stale");

        var read = new List<HomeBookKey>();
        var downloaded = new List<HomeBookKey>();
        if (!feed.IsRanking)
        {
            var history = state.OnlineMarks.Select(mark => mark.Book).ToHashSet();
            foreach (var book in books)
            {
                if (history.Contains(ReaderKey(book)) || history.Contains(Legacy(book.Key, book.Id))) read.Add(HomeBookKey.From(book));
                if (collection!.Downloaded(book)) downloaded.Add(HomeBookKey.From(book));
            }
        }
        var order = SharedRules.Call<HomeOrder>(new
        {
            op = "homeOnline", ranking = feed.IsRanking, day = LocalDay(date), batch, limit, seed,
            allowed = feed.Online.Bindings.Select(binding => binding.Key), state.Blocked, read, downloaded, previous,
            books = books.Select(book => book.Rule())
        });
        return new(order.Indices.Select(i => books[i]).ToArray(),
            !feed.IsRanking && order.Total > limit, feed.IsRanking && (order.Total > limit || more), order.Total);
    }
}

// One short-lived list per mounted instance. Each owns its cursor, request
// lane and rendered snapshot. Access to a ranking also needs the source grant.
internal sealed class HomeOnline(Library library, SourceShelf shelf, HomeFeed feed, HomeRotation? resume = null)
{
    private readonly OnlineFeed list = new(feed.Online!.Key, feed.Online!.ScriptDigest)
    {
        Kind = feed.IsRanking ? "rank" : "discover", Channel = feed.Online.Channel
    };
    private DateOnly day;
    private SourceItem[]? sources;
    private IReadOnlyList<OnlineBook>? daily;
    private IReadOnlyList<OnlineBook> Books => daily ?? list.Books;
    internal string SourceName(OnlineBook book) => sources!.Single(item => item.Key == book.Key).Name;
    private int limit = feed.Limit, currentBatch;
    private bool hasUnshown;
    private OnlineBook[] shown = [];
    internal HomeRotation? Rotation { get; private set; } = feed.IsRanking ? null : resume;

    internal static BrowseChoice[] Periods(SourceItem source) => source.Ranking
        .Select(period => period.Split('-', 2)).Select(parts => new BrowseChoice(parts[0], parts[^1])).ToArray();

    private async Task Check(string action, CancellationToken token)
    {
        if (!library.Permits(feed, action)) throw new SourceFailure("stale");
        var state = await shelf.Browse<ShelfState>(new { op = "state" }, token);
        token.ThrowIfCancellationRequested();
        if (!library.Permits(feed, action)) throw new SourceFailure("stale");
        var selected = feed.Online!.Bindings.Select((binding, index) =>
        {
            var source = state.Items.FirstOrDefault(item => item.Key == binding.Key);
            if (source == null) throw new SourceFailure("no_source");
            if (!source.Enabled) throw new SourceFailure("disabled");
            if (source.ScriptDigest != binding.ScriptDigest ||
                sources != null && (sources[index].Logged != source.Logged || sources[index].SessionId != source.SessionId))
                throw new SourceFailure("stale");
            return source;
        }).ToArray();
        if (feed.IsRanking)
        {
            if (!selected[0].Granted) throw new SourceFailure("denied");
            if (!Periods(selected[0]).Any(p => p.Id == list.Channel)) throw new SourceFailure("no_ranking");
        }
        sources = selected;
        list.SessionId = selected[0].SessionId;
    }

    // Keep ordinary search and ranking pages strictly single-source. The Rust
    // daily planner alone combines providers and resolves tags to categories.
    private async Task LoadDaily(DateOnly date, int batch, CancellationToken token)
    {
        if (daily != null && currentBatch == batch) return;
        var origin = feed.Online!;
        var page = await shelf.Browse<OnlinePage>(new
        {
            op = "homeDaily", list.Lane, day = Library.LocalDay(date), seed = 0, batch,
            language = library.State.FilterLanguage, tags = origin.Tags ?? [],
            origins = sources!.Select((source, index) => new
            {
                source.Key, source.ScriptDigest, source.Logged, source.SessionId, channel = index == 0 ? origin.Channel : ""
            })
        }, token);
        daily = page.Comics;
    }

    private async Task LoadChannel(bool more, CancellationToken token)
    {
        if (list.Page == 0 && !feed.IsRanking)
        {
            var info = await shelf.Browse<BrowseInfo>(new { op = "browseInfo", key = list.Key, scriptDigest = feed.Online!.ScriptDigest, kind = "discover" }, token);
            if (!info.Discover.Any(choice => choice.Id == list.Channel)) throw new SourceFailure("missing_channel");
        }
        // Do not prefetch an entire chart. A second daily page lets small
        // sources with one result per page participate in batch rotation.
        if (list.Page == 0 || more && list.More && !hasUnshown)
        {
            do
            {
                await Check(feed.IsRanking ? "query-ranking" : "read", token);
                var page = await shelf.Browse<OnlinePage>(list.NextRequest(""), token);
                token.ThrowIfCancellationRequested();
                list.Append(page);
            }
            while (!feed.IsRanking && list.Page < 2 && list.Books.Count <= limit && list.More);
        }
    }

    internal async Task<HomePage<OnlineBook>> Load(DateOnly date, int batch, CancellationToken token,
                                                   bool more = false, bool refresh = false)
    {
        bool shuffle = false;
        if (!feed.IsRanking)
        {
            if (Rotation == null || !Rotation.Matches(feed, date))
                Rotation = new(feed, date, batch, []);
            else if (batch != Rotation.Number)
            {
                shuffle = true;
                Rotation = new(feed, date, batch, shown.Select(HomeBookKey.From).ToArray());
            }
        }
        shown = [];
        if (refresh || day != date)
        {
            list.Reset();
            day = date;
            sources = null;
            daily = null;
            limit = feed.Limit;
        }
        await Check(refresh || more || shuffle ? "refresh" : "read", token);
        int nextLimit = more && feed.IsRanking ? checked(limit + feed.Limit) : limit;
        if (feed.Online!.UsesDailyPlan) await LoadDaily(date, batch, token);
        else await LoadChannel(more, token);
        var collection = feed.IsRanking ? null : await shelf.Collection(new { op = "library" }, token);
        await Check("read", token);
        var result = library.OnlinePicks(feed, Books, list.More, collection, date, batch, nextLimit, Rotation?.Previous ?? []);
        limit = nextLimit;
        currentBatch = batch;
        hasUnshown = result.Total > limit;
        shown = result.Books;
        return result;
    }

    internal async Task<bool> CanOpen(OnlineBook book, CancellationToken token)
    {
        var rendered = shown;
        if (!book.Details || !rendered.Contains(book)) return false;
        try
        {
            if (!library.Permits(feed, "open-details")) return false;
            var collection = feed.IsRanking ? null : await shelf.Collection(new { op = "library" }, token);
            await Check("open-details", token);
            return ReferenceEquals(rendered, shown) && library.OnlinePicks(
                feed, Books, list.More, collection, day, currentBatch, limit, Rotation?.Previous ?? []).Books.Contains(book);
        }
        catch (SourceFailure) { return false; }
    }
}
