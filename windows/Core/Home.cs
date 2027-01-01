using System.Text.Json.Serialization;

namespace ReVenera;

internal enum FeedView { Grid, List, Carousel }
internal enum LocalSource { Books, Favorites, History }

internal sealed record HomeFeed(string Id, LocalSource Source = LocalSource.Books, FeedView View = FeedView.Grid,
                                bool Granted = false, int Limit = 3, bool UnreadOnly = false)
{
    // Previous libraries stored Grid as a bool. Read it once and serialize
    // only View, so there are no competing fields on subsequent launches.
    [JsonPropertyName("Grid"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public bool? LegacyGrid
    {
        get => null;
        init { if (value.HasValue) View = value.Value ? FeedView.Grid : FeedView.List; }
    }

    internal const string Daily = "local.daily";
    internal static HomeFeed Ranking() => new("local.rank." + Guid.NewGuid().ToString("N"));
    internal bool Valid => Id != null && (Id == Daily ||
        Id.StartsWith("local.rank.", StringComparison.Ordinal) && Guid.TryParseExact(Id[11..], "N", out _))
        && Enum.IsDefined(Source) && Enum.IsDefined(View) && Limit is 1 or 3 or 6 or 9
        && (!UnreadOnly || Id == Daily && Source != LocalSource.History);

    internal HomeFeed From(LocalSource source) => source == Source ? this : this with
    {
        Source = source, Granted = false, UnreadOnly = UnreadOnly && source != LocalSource.History
    };
}

internal sealed partial class Library
{
    // Same ceiling as Android HomeLayoutConfig.MAX_INSTANCES, including built-ins.
    internal const int MaxInstances = 128;
    internal static readonly Slot[] Modules = [new("local.shortcuts"), new("local.recent")];
    private static Slot[] Slots(HomeFeed[] feeds) => [.. Modules, .. feeds.Select(feed => new Slot(feed.Id))];

    private static bool IsLayout(Placement? value, HomeFeed[]? feeds)
    {
        if (feeds == null || feeds.Length > MaxInstances - Modules.Length || feeds.Any(feed => feed is not { Valid: true })) return false;
        if (value == null) return feeds.Length == 0;
        var ids = Slots(feeds).Select(s => s.Id).ToHashSet();
        return ids.Count == Modules.Length + feeds.Length
            && value is { SchemaVersion: 1, OrderedIds: not null, HiddenIds: not null }
            && value.OrderedIds.Length == ids.Count && ids.SetEquals(value.OrderedIds)
            && value.HiddenIds.All(ids.Contains) && value.HiddenIds.Distinct().Count() == value.HiddenIds.Length;
    }

    internal string[] VisibleModules() => Layout.Visible(Slots(state.Feeds), state.Layout);

    internal void Configure(Placement? layout, params HomeFeed[] feeds)
    {
        if (!IsLayout(layout, feeds)) throw new InvalidDataException("首页布局无效。");
        _ = Layout.Visible(Slots(feeds), layout);
        Save(state with { Layout = layout, Feeds = [.. feeds] });
    }

    private IEnumerable<string> SourceBooks(HomeFeed feed)
    {
        IEnumerable<string> books = feed.Source switch
        {
            LocalSource.Books => Books,
            LocalSource.Favorites => Favorites,
            LocalSource.History => History,
            _ => []
        };
        return feed.UnreadOnly ? books.Where(book => !state.Pages.ContainsKey(book)) : books;
    }

    internal bool CanShuffle(HomeFeed feed) => feed is { Id: HomeFeed.Daily, Granted: true } &&
        state.Feeds.Contains(feed) && !state.Layout!.HiddenIds.Contains(feed.Id) &&
        SourceBooks(feed).Skip(feed.Limit).Any();

    // Resolve by saved instance ID so a stale card can't use an earlier grant.
    internal IEnumerable<string> Picks(string id, DateOnly day, int batch = 0)
    {
        var feed = state.Feeds.FirstOrDefault(f => f.Id == id);
        if (feed is not { Granted: true } || state.Layout!.HiddenIds.Contains(id)) return [];
        var books = SourceBooks(feed);
        if (id != HomeFeed.Daily)
            return books.OrderByDescending(b => state.OpenCounts.GetValueOrDefault(b))
                        .ThenBy(b => b, StringComparer.Ordinal).Take(feed.Limit).ToArray();
        var ordered = books.Order(StringComparer.Ordinal).ToArray();
        if (ordered.Length == 0) return [];
        int offset = (int)((day.DayNumber + (long)batch * feed.Limit) % ordered.Length);
        return ordered.Skip(offset).Concat(ordered.Take(offset)).Take(feed.Limit).ToArray();
    }
}
