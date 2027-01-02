namespace ReVenera;

internal sealed partial class Library
{
    // Pass only identities and filterable fields. URLs, image references,
    // credentials and filenames do not belong to the recommendation engine.
    internal HomePage<OnlineBook> OnlinePicks(HomeFeed feed, OnlineFeed list, CollectionState? collection,
                                               DateOnly date, int batch, int limit, int seed = 0)
    {
        if (feed.Online?.Key != list.Key || !Permits(feed, "read")) throw new SourceFailure("stale");
        static object Key(OnlineBook b) => new { source_key = b.Key, b.Id };

        var read = new List<object>();
        var downloaded = new List<object>();
        if (!feed.IsRanking)
        {
            var history = state.OnlineMarks.Select(mark => mark.Book).ToHashSet();
            foreach (var book in list.Books)
            {
                if (history.Contains(ReaderKey(book)) || history.Contains(Legacy(book.Key, book.Id))) read.Add(Key(book));
                if (collection!.Downloaded(book)) downloaded.Add(Key(book));
            }
        }
        var order = SharedRules.Call<HomeOrder>(new
        {
            op = "homeOnline", ranking = feed.IsRanking, day = LocalDay(date), batch, limit, seed,
            allowed = new[] { list.Key }, state.Blocked, read, downloaded,
            books = list.Books.Select(book => new
            {
                key = Key(book), book.Title, book.Subtitle, description = "", book.Tags
            })
        });
        return new(order.Indices.Select(i => list.Books[i]).ToArray(),
            !feed.IsRanking && order.Total > limit, feed.IsRanking && (order.Total > limit || list.More), order.Total);
    }
}

// One short-lived list per mounted instance. Each owns its cursor, request
// lane and rendered snapshot. Access to a ranking also needs the source grant.
internal sealed class HomeOnline(Library library, SourceShelf shelf, HomeFeed feed)
{
    private readonly OnlineFeed list = new(feed.Online!.Key)
    {
        Kind = feed.IsRanking ? "rank" : "discover", Channel = feed.Online.Channel
    };
    private DateOnly day;
    private bool? logged;
    private int limit = feed.Limit, currentBatch;
    private bool hasUnshown;
    private OnlineBook[] shown = [];

    internal static BrowseChoice[] Periods(SourceItem source) => source.Ranking
        .Select(period => period.Split('-', 2)).Select(parts => new BrowseChoice(parts[0], parts[^1])).ToArray();

    private async Task Check(string action, CancellationToken token)
    {
        if (!library.Permits(feed, action)) throw new SourceFailure("stale");
        var state = await shelf.Browse<ShelfState>(new { op = "state" }, token);
        var source = state.Items.FirstOrDefault(item => item.Key == list.Key);
        token.ThrowIfCancellationRequested();
        if (source == null) throw new SourceFailure("no_source");
        if (!source.Enabled) throw new SourceFailure("disabled");
        if (source.ScriptDigest != feed.Online!.ScriptDigest || !library.Permits(feed, action) ||
            logged != null && logged != source.Logged) throw new SourceFailure("stale");
        if (feed.IsRanking)
        {
            if (!source.Granted) throw new SourceFailure("denied");
            if (!Periods(source).Any(p => p.Id == list.Channel)) throw new SourceFailure("no_ranking");
        }
        logged = source.Logged;
    }

    internal async Task<HomePage<OnlineBook>> Load(DateOnly date, int batch, CancellationToken token,
                                                   bool more = false, bool refresh = false)
    {
        shown = [];
        if (refresh || day != date)
        {
            list.Reset();
            day = date;
            logged = null;
            limit = feed.Limit;
        }
        await Check(refresh || more ? "refresh" : "read", token);
        if (list.Page == 0 && !feed.IsRanking)
        {
            var info = await shelf.Browse<BrowseInfo>(new { op = "browseInfo", key = list.Key, kind = "discover" }, token);
            if (!info.Discover.Any(choice => choice.Id == list.Channel)) throw new SourceFailure("stale");
        }
        // Do not prefetch an entire chart. A second daily page lets small
        // sources with one result per page participate in batch rotation.
        int nextLimit = more && feed.IsRanking ? checked(limit + feed.Limit) : limit;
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
        var collection = feed.IsRanking ? null : await shelf.Collection(new { op = "library" }, token);
        await Check("read", token);
        var result = library.OnlinePicks(feed, list, collection, date, batch, nextLimit);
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
            await Check("open-details", token);
            var collection = feed.IsRanking ? null : await shelf.Collection(new { op = "library" }, token);
            token.ThrowIfCancellationRequested();
            return ReferenceEquals(rendered, shown) && library.OnlinePicks(
                feed, list, collection, day, currentBatch, limit).Books.Contains(book);
        }
        catch (SourceFailure) { return false; }
    }
}
