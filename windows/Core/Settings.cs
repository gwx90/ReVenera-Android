using System.Text.Json.Serialization;

namespace ReVenera;

internal sealed record NetworkSettings(bool Offline = false, int Timeout = 20);

// Null means inherit this particular field, including after a parent is edited.
internal sealed record ReaderLayer(ReaderMode? Mode = null, ReaderDirection? Direction = null, bool? Numbers = null,
    bool? DoubleTap = null, int? Seconds = null)
{
    internal bool Valid => (Mode == null || Enum.IsDefined(Mode.Value)) &&
        (Direction == null || Enum.IsDefined(Direction.Value)) && Seconds is null or >= 2 and <= 120;

    internal ReaderLayer Over(ReaderLayer global, ReaderLayer? device = null) =>
        SharedRules.Call<ReaderLayer>(new { op = "preferences", global, device = device ?? new(), book = this });
}

internal partial record Preferences
{
    public Section? Launch { get; init; }
    public NetworkSettings Network { get; init; } = new();
    public string Language { get; init; } = "zh-CN";
    public bool PrivateReading { get; init; }
    public bool MaskWhenInactive { get; init; }
    public bool Numbers { get; init; } = true;
    public bool DoubleTap { get; init; } = true;
    public int Seconds { get; init; } = 5;
    public ReaderLayer Device { get; init; } = new();
    public Dictionary<string, ReaderLayer> PerBook { get; init; } = [];
    public bool ReverseChapters { get; init; }
    public string[] Blocked { get; init; } = [];
    public string[] HiddenComments { get; init; } = [];
    public string[] Exclude { get; init; } = [];
    public string FilterLanguage { get; init; } = "";
    public int DownloadThreads { get; init; } = 1;
    [JsonIgnore] internal ReaderLayer Global => new(Mode, Direction, Numbers, DoubleTap, Seconds);
    [JsonIgnore] internal bool ValidOptions =>
        Language is "zh-CN" or "zh-TW" or "en-US" or "system" &&
        (Launch is null || Library.StartSections.Contains(Launch.Value)) &&
        Global.Valid && Device is { Valid: true } && PerBook != null && PerBook.All(p => p.Value is { Valid: true }) &&
        Network is { Timeout: 5 or 10 or 20 or 30 } && DownloadThreads is >= 1 and <= 4 &&
        Blocked != null && Blocked.All(s => !string.IsNullOrWhiteSpace(s)) && FilterLanguage is "" or "zh" or "en" or "ja" &&
        HiddenComments != null && HiddenComments.All(s => !string.IsNullOrWhiteSpace(s)) &&
        Pending != null && PendingImages != null &&
        Pending.Concat(PendingImages).All(p => p is { Id.Length: > 0, Page: > 0 }) &&
        Exclude != null && Exclude.All(x => x is "history" or "favorites" or "downloads" or "preferences" or "pictures");
}

internal sealed partial class Library
{
    internal static readonly Section[] StartSections = [Section.Home, Section.Favorites, Section.Explore, Section.Categories,
        Section.Updates, Section.Local, Section.History, Section.Downloads];
    internal Section Start => state.Launch ?? state.Selected;

    private void EditOptions(Preferences next)
    {
        if (!next.ValidOptions) throw new InvalidDataException("无法保存这些设置。");
        Save(next);
    }

    internal void SetLaunch(Section? page) => EditOptions(state with { Launch = page });
    internal void SetLanguage(string language) => EditOptions(state with { Language = language });
    internal void SetPrivateReading(bool value) => EditOptions(state with { PrivateReading = value });
    internal void SetMask(bool mask) => EditOptions(state with { MaskWhenInactive = mask });
    internal void SetNetwork(NetworkSettings network, int? threads = null) =>
        EditOptions(state with { Network = network, DownloadThreads = threads ?? state.DownloadThreads });
    internal void SetExclude(string[] excluded) => EditOptions(state with { Exclude = [.. excluded.Distinct()] });
    private static string[] FilterWords(string words) =>
        words.Split(['\n', ',', '，'], StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries)
            .Distinct(StringComparer.OrdinalIgnoreCase).ToArray();

    internal void SetFilters(string language, bool reverse, string words, string? comments = null) => EditOptions(state with
    {
        FilterLanguage = language, ReverseChapters = reverse,
        Blocked = FilterWords(words),
        HiddenComments = comments == null ? state.HiddenComments : FilterWords(comments)
    });

    internal string[] VisibleComments(string[] comments) => state.HiddenComments.Length == 0 ? comments :
        comments.Where(text => !SharedRules.Call<bool>(new { op = "sourceBlocked", text, blocked = state.HiddenComments })).ToArray();

    internal OnlineBook[] Visible(IReadOnlyList<OnlineBook> books)
    {
        if (state.Blocked.Length == 0) return [.. books];
        var indices = SharedRules.Call<int[]>(new
        {
            op = "sourceVisible", books = books.Select(book => book.Rule()), state.Blocked
        });
        return indices.Select(index => books[index]).ToArray();
    }

    internal ReaderLayer Effective(string id) => state.PerBook.GetValueOrDefault(id, new())
        .Over(state.Global, state.Device);

    internal void SetLayer(string? id, ReaderLayer options)
    {
        if (id == null) { EditOptions(state with { Device = options }); return; }
        var changes = new Dictionary<string, ReaderLayer>(state.PerBook);
        if (options == new ReaderLayer()) changes.Remove(id);
        else changes[id] = options;
        EditOptions(state with { PerBook = changes });
    }

    internal void SetGlobal(ReaderLayer value)
    {
        var settings = value.Over(new(ReaderMode.Single, ReaderDirection.LeftToRight, true, true, 5));
        EditOptions(state with { Mode = settings.Mode!.Value, Direction = settings.Direction!.Value,
            Numbers = settings.Numbers!.Value, DoubleTap = settings.DoubleTap!.Value, Seconds = settings.Seconds!.Value });
    }

    internal void Adjust(string id, ReaderMode? mode, ReaderDirection? direction)
    {
        var patch = new ReaderLayer(mode, direction);
        if (state.PerBook.TryGetValue(id, out var current)) SetLayer(id, patch.Over(current));
        else if (state.Device != new ReaderLayer()) SetLayer(null, patch.Over(state.Device));
        else SetGlobal(patch.Over(state.Global));
    }

    internal static (ReaderMode Mode, ReaderDirection Direction) ReadMode(string value) => value switch
    {
        "ltr" => (ReaderMode.Single, ReaderDirection.LeftToRight),
        "rtl" => (ReaderMode.Single, ReaderDirection.RightToLeft),
        "vertical" => (ReaderMode.Scroll, ReaderDirection.TopToBottom),
        "spread" => (ReaderMode.Spread, ReaderDirection.LeftToRight),
        "spread-rtl" => (ReaderMode.Spread, ReaderDirection.RightToLeft),
        "paged-vertical" => (ReaderMode.Single, ReaderDirection.TopToBottom),
        "scroll-ltr" => (ReaderMode.Scroll, ReaderDirection.LeftToRight),
        "scroll-rtl" => (ReaderMode.Scroll, ReaderDirection.RightToLeft),
        _ => throw new InvalidDataException("不支持此阅读模式。")
    };

    internal static string WriteMode(ReaderMode mode, ReaderDirection direction) => (mode, direction) switch
    {
        (ReaderMode.Scroll, ReaderDirection.TopToBottom) => "vertical",
        (ReaderMode.Scroll, ReaderDirection.RightToLeft) => "scroll-rtl",
        (ReaderMode.Scroll, _) => "scroll-ltr",
        (_, ReaderDirection.TopToBottom) => "paged-vertical",
        (ReaderMode.Spread, ReaderDirection.RightToLeft) => "spread-rtl",
        (ReaderMode.Spread, _) => "spread",
        (_, ReaderDirection.RightToLeft) => "rtl",
        _ => "ltr"
    };
}

internal sealed partial class SourceShelf
{
    internal Task<NetworkSettings> Network(NetworkSettings options) =>
        Run<NetworkSettings>(new { op = "networkOptions", options.Offline, options.Timeout }, default);
}
