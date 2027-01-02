using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ReVenera;

internal enum FeedView { Grid, List, Carousel }
internal enum LocalSource { Books, Favorites, History }

internal sealed record HomeBinding(string Key, string ScriptDigest)
{
    internal bool Valid => Key is { Length: > 0 and <= 128 } && Key != "local" &&
        ScriptDigest is { Length: 64 } && ScriptDigest.All(char.IsAsciiHexDigit);
}

internal sealed record HomeOrigin(string Key, string ScriptDigest, string Channel, string Label, bool Granted = false,
                                  HomeBinding[]? Additional = null, string[]? Tags = null)
{
    internal const int MaxSources = 64, MaxTags = 32;
    internal HomeBinding[] Bindings => [new(Key, ScriptDigest), .. Additional ?? []];
    internal bool UsesDailyPlan => Additional is { Length: > 0 } || Tags is { Length: > 0 };
    internal static string[] ParseTags(string input) => input.Split([',', '，', '、'],
        StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries).Distinct().ToArray();
    internal static bool ValidTags(string[] tags) => tags.Length <= MaxTags &&
        tags.All(tag => !string.IsNullOrWhiteSpace(tag) && !tag.Any(char.IsControl) && Encoding.UTF8.GetByteCount(tag) <= 4096)
        && tags.Distinct().Count() == tags.Length;

    internal bool Valid => (Additional == null || Additional.Length < MaxSources)
        && Bindings.All(binding => binding is { Valid: true })
        && Bindings.Select(binding => binding.Key).Distinct().Count() == 1 + (Additional?.Length ?? 0)
        && (Tags == null || ValidTags(Tags))
        && Channel is { Length: <= 256 } && (Channel.Length > 0 || UsesDailyPlan) && !Channel.Any(char.IsControl)
        && Label is { Length: > 0 and <= 256 } && !Label.Any(char.IsControl);
}

// Keep the original default for old JSON without Limit. New instances explicitly
// select ten. Online grants are stored separately so older builds cannot interpret
// them as permission to read a local collection.
internal sealed record HomeFeed(string Id, LocalSource Source = LocalSource.Books, FeedView View = FeedView.Grid,
                                bool Granted = false, int Limit = 3, bool UnreadOnly = false, HomeOrigin? Online = null)
{
    [JsonPropertyName("Grid"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public bool? LegacyGrid
    {
        get => null;
        init { if (value.HasValue) View = value.Value ? FeedView.Grid : FeedView.List; }
    }

    internal const string Daily = "local.daily";
    internal static HomeFeed Recommendations() => new(Daily, Limit: 10);
    internal static HomeFeed Ranking() => new("local.rank." + Guid.NewGuid().ToString("N"), Limit: 10);
    internal static readonly int[] Limits = [1, 3, 6, 9, 10];
    internal bool IsRanking => Id != Daily;
    internal bool Allowed => Online?.Granted ?? Granted;
    internal bool Valid => Id != null && (Id == Daily ||
        Id.StartsWith("local.rank.", StringComparison.Ordinal) && Guid.TryParseExact(Id[11..], "N", out _))
        && Enum.IsDefined(Source) && Enum.IsDefined(View) && Limits.Contains(Limit)
        && (!UnreadOnly || Id == Daily && Source != LocalSource.History)
        && (Online == null || Online.Valid && !Granted && !UnreadOnly && (!IsRanking || !Online.UsesDailyPlan));

    internal HomeFeed From(LocalSource source) => source == Source && Online == null ? this : this with
    {
        Source = source, Online = null, Granted = false, UnreadOnly = UnreadOnly && source != LocalSource.History
    };

    internal HomeFeed From(HomeOrigin online) => this with
    {
        Online = online with { Granted = false }, Granted = false, UnreadOnly = false
    };

    internal HomeFeed WithGrant(bool value) => Online == null ? this with { Granted = value }
        : this with { Online = Online with { Granted = value } };

    internal string Scope => Online?.Key ?? (Source switch
    {
        LocalSource.Books => "library", LocalSource.Favorites => "favorites", LocalSource.History => "history", _ => ""
    });

    internal object Access(bool enabled) => new
    {
        instance = Id, enabled, granted = Allowed, scope = Scope,
        // JSON preserves the exact boundaries of opaque channels and user-entered tags.
        revision = JsonSerializer.Serialize(new { View, Limit, UnreadOnly, Online?.ScriptDigest, Online?.Channel,
                                                  Online?.Additional, Online?.Tags }),
        capability = (Online == null ? "local." : "online.") + (IsRanking ? "ranking" : "daily"),
        actions = Online != null && IsRanking ? new[] { "read", "open-details", "refresh", "query-ranking" }
            : IsRanking ? ["read", "open-details"] : ["read", "open-details", "refresh"]
    };
}

internal sealed record HomePage<T>(T[] Books, bool CanShuffle, bool More = false, int Total = 0);

internal sealed partial class Library
{
    internal static int MaxInstances => SharedRules.Call<int>(new { op = "layoutLimit" });
    internal static readonly Slot[] Modules = [new("local.shortcuts"), new("local.recent")];
    private static Slot[] Slots(HomeFeed[] feeds) => [.. Modules, .. feeds.Select(feed => new Slot(feed.Id))];

    private static bool IsLayout(Placement? value, HomeFeed[]? feeds)
    {
        if (feeds == null || feeds.Length > MaxInstances - Modules.Length || feeds.Any(feed => feed is not { Valid: true })) return false;
        if (value == null) return feeds.Length == 0;
        return value.Valid(Slots(feeds).Select(slot => slot.Id));
    }

    internal string[] VisibleModules() => Layout.Visible(Slots(state.Feeds), state.Layout);

    internal void Configure(Placement? layout, params HomeFeed[] feeds)
    {
        if (!IsLayout(layout, feeds)) throw new InvalidDataException("首页布局无效。");
        _ = Layout.Visible(Slots(feeds), layout);
        Save(state with { Layout = layout, Feeds = [.. feeds] });
    }

    internal void RevokeObsoleteFeeds(string key, SourceItem? source)
    {
        bool Obsolete(HomeFeed feed) => feed.Online is { Granted: true } origin &&
            origin.Bindings.Any(binding => binding.Key == key &&
                (source is not { Enabled: true } || source.ScriptDigest != binding.ScriptDigest));
        if (!ReadOnly && state.Feeds.Any(Obsolete))
            Configure(state.Layout, state.Feeds.Select(feed => Obsolete(feed) ? feed.WithGrant(false) : feed).ToArray());
    }

    internal bool Permits(HomeFeed feed, string action, bool editing = false)
    {
        var saved = state.Feeds.FirstOrDefault(item => item.Id == feed.Id);
        return SharedRules.Call<bool>(new
        {
            op = "homePermits", rendered = feed.Access(true),
            current = saved?.Access(state.Layout != null && !state.Layout.HiddenIds.Contains(feed.Id)),
            editing, action
        });
    }

    private sealed record HomeOrder(int[] Indices, int Total);
    internal static int LocalDay(DateOnly date) => date.DayNumber - new DateOnly(1970, 1, 1).DayNumber;

    internal HomePage<string> LocalPicks(HomeFeed feed, DateOnly date, int batch = 0, int seed = 0)
    {
        if (feed.Online != null || !Permits(feed, "read")) return new([], false);
        var ids = Books;
        var order = SelectLocal(feed, ids, date, batch, seed);
        return new(order.Indices.Select(i => ids[i]).ToArray(), !feed.IsRanking && order.Total > feed.Limit, Total: order.Total);
    }

    // A book may leave Favorites or acquire its first read mark while its menu is open.
    internal bool CanOpen(HomeFeed feed, string book) =>
        feed.Online == null && Permits(feed, "open-details") && Books.Contains(book)
        && SelectLocal(feed, [book], DateOnly.MinValue, 0, 0).Total == 1;

    private HomeOrder SelectLocal(HomeFeed feed, string[] ids, DateOnly date, int batch, int seed)
    {
        var favorites = feed.Source == LocalSource.Favorites ? state.Favorites.ToHashSet() : null;
        var history = feed.Source == LocalSource.History ? state.History.ToHashSet() : null;
        return SharedRules.Call<HomeOrder>(new
        {
            op = "homeLocal", feed.Scope, feed.UnreadOnly, ranking = feed.IsRanking,
            day = LocalDay(date), seed, feed.Limit, batch,
            books = ids.Select(id => new
            {
                source = "local", id, favorite = favorites?.Contains(id) == true, history = history?.Contains(id) == true,
                read = feed.UnreadOnly && state.Pages.ContainsKey(id), opens = feed.IsRanking ? state.OpenCounts.GetValueOrDefault(id) : 0
            })
        });
    }
}
