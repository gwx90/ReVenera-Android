using System.Text.Json;

namespace ReVenera;

internal enum ColorMode { System, Light, Dark }
internal enum Section { Home, Favorites, Explore, Categories, Local, History, Updates, Pictures, Sources, Settings, Search, Downloads }

internal record WindowBounds(int Left, int Top, int Width, int Height)
{
    internal WindowBounds In(WindowBounds area)
    {
        int width = Math.Clamp(Width, Math.Min(480, area.Width), area.Width);
        int height = Math.Clamp(Height, Math.Min(420, area.Height), area.Height);
        return new(Math.Clamp(Left, area.Left, area.Left + area.Width - width),
                   Math.Clamp(Top, area.Top, area.Top + area.Height - height), width, height);
    }
}

internal partial record Preferences
{
    public int Version { get; init; } = 1;
    public string[] Favorites { get; init; } = [];
    public string[] RemovedStars { get; init; } = [];
    public LocalPicture[] LocalPictures { get; init; } = [];
    public bool AutomaticChecks { get; init; }
    public bool UpdateAlerts { get; init; }
    public string DefaultFavoriteFolder { get; init; } = CollectionState.DefaultFolder;
    public string FollowFolder { get; init; } = "";
    public bool ReadFavoriteDirectly { get; init; }
    public OnlineMark[] OnlineMarks { get; init; } = [];
    public SearchScope SearchScope { get; init; } = new("", []);
    public string[] Searches { get; init; } = [];
    public string[] History { get; init; } = [];
    public Dictionary<string, string> Titles { get; init; } = [];
    public Dictionary<string, uint> Pages { get; init; } = [];
    public Dictionary<string, string> PageKeys { get; init; } = [];
    public Dictionary<string, string> Chapters { get; init; } = [];
    public Dictionary<string, int> OpenCounts { get; init; } = [];
    public HomeFeed[] Feeds { get; init; } = [];
    public ColorMode Theme { get; init; }
    public ReaderMode Mode { get; init; }
    public ReaderDirection Direction { get; init; }
    public Placement? Layout { get; init; }
    public Section Selected { get; init; }
    public WindowBounds? Bounds { get; init; }
}

internal sealed partial class Library
{
    internal static readonly string[] Extensions = [".pdf", ".cbz", ".zip", ".cb7", ".7z"];
    private readonly string folder;
    internal string SourceRoot { get; }
    private readonly string metadata;
    private Preferences state;
    internal Preferences State => state;
    internal bool ReadOnly { get; }
    internal string[] Books { get; private set; }
    internal IEnumerable<string> Favorites => state.Favorites.Where(Books.Contains);

    private readonly Func<string, CancellationToken, int>? pdfPageCount;

    internal Library(string directory, Func<string, CancellationToken, int>? pdfPageCount = null)
    {
        this.pdfPageCount = pdfPageCount;
        folder = Path.Combine(directory, "Books");
        SourceRoot = Path.Combine(directory, "Sources");
        metadata = Path.Combine(directory, "Library.json");
        Directory.CreateDirectory(folder);
        Books = Directory.EnumerateFiles(folder).Select(f => Path.GetFileName(f))
            .Where(IsBookName).Order(StringComparer.CurrentCultureIgnoreCase).ToArray();
        state = new();
        try
        {
            if (!File.Exists(metadata)) return;
            var saved = JsonSerializer.Deserialize<Preferences>(File.ReadAllBytes(metadata));
            if (saved is not { ValidOptions: true, Version: 1, Favorites: not null, History: not null, Pages: not null }
                || saved is not { Titles: not null, PageKeys: not null, Chapters: not null, OpenCounts: not null }
                || saved.RemovedStars == null || saved.RemovedStars.Any(name => name == null || !IsBookName(name))
                || saved.DefaultFavoriteFolder == null || saved.FollowFolder == null
                || saved.Pages.Values.Any(page => page > int.MaxValue)
                || saved.LocalPictures == null || saved.LocalPictures.Any(p =>
                    p is not { Book: not null, Key: not null, Label: not null, Page: <= int.MaxValue } || !IsBookName(p.Book))
                || saved.LocalOrder == null || saved.OnlineTitles == null || saved.OnlineTitles.Any(p =>
                    p.Value is not { Key: not null, Id: not null, Title: not null } || ReaderKey(p.Value.Book) != p.Key)
                || saved.OnlineMarks == null || saved.OnlineMarks.Any(m =>
                    m is not { Book: not null, Chapter: not null, Page: <= int.MaxValue })
                || saved.SearchScope is not { Target: not null, Keys: not null } || saved.SearchScope.Keys.Any(string.IsNullOrEmpty)
                || saved.Searches == null || saved.Searches.Any(s => s == null)
                || !Enum.IsDefined(saved.Selected) || !Enum.IsDefined(saved.Mode) || !Enum.IsDefined(saved.Direction)
                || !Enum.IsDefined(saved.Theme) || !IsLayout(saved.Layout, saved.Feeds))
                throw new InvalidDataException();
            state = saved with { Searches = SearchHistory(saved.Searches) };
        }
        catch (Exception error) when (error is IOException or JsonException or InvalidDataException or UnauthorizedAccessException)
        {
            ReadOnly = true; // Leave damaged and future files untouched, including on window close.
        }
    }

    internal static bool IsPdf(string path) => path.EndsWith(".pdf", StringComparison.OrdinalIgnoreCase);

    internal static bool IsBookName(string name) =>
        !string.IsNullOrWhiteSpace(name) && !name.StartsWith('.') && !name.Contains('\\')
        && !name.Contains('/') && !name.Contains(':') && !name.Any(char.IsControl)
        && Extensions.Contains(Path.GetExtension(name), StringComparer.OrdinalIgnoreCase);

    internal string FileFor(string book) => Books.Contains(book)
        ? Path.Combine(folder, book) : throw new FileNotFoundException("找不到这本漫画，请重新导入。");

    internal string Title(string book) => state.Titles.GetValueOrDefault(book) ?? Path.GetFileNameWithoutExtension(book);

    internal void Rename(string book, string title)
    {
        _ = FileFor(book);
        title = title.Trim();
        if (title.Length is 0 or > 120 || title.Any(char.IsControl))
            throw new InvalidDataException("请输入 1 到 120 个字符的书名。");
        Save(state with { Titles = new(state.Titles) { [book] = title } });
    }

    internal IEnumerable<string> Search(string text) => Books.Where(name =>
        Title(name).Contains(text, StringComparison.CurrentCultureIgnoreCase)
        || Path.GetFileNameWithoutExtension(name).Contains(text, StringComparison.CurrentCultureIgnoreCase)
        || "本地漫画".Contains(text, StringComparison.CurrentCultureIgnoreCase));

    internal Task<string> ImportAsync(string path, Func<string, Task<bool>> validate, CancellationToken token) =>
        SaveImport(Path.GetFileName(path), async staging =>
        {
            await using (var input = File.OpenRead(path))
            await using (var output = new FileStream(staging, FileMode.CreateNew, FileAccess.Write, FileShare.None,
                                                     81920, FileOptions.Asynchronous))
                await input.CopyToAsync(output, token);
            if (!IsPdf(staging))
                return (await Task.Run(() => Archive.Index(staging, true, "", 0, token), token)).Title;
            if (!await validate(staging)) throw new InvalidDataException("无法打开，请检查 PDF 是否损坏或加密。");
            return null;
        }, token);

    internal Task<string> ImportFolderAsync(string path, CancellationToken token) =>
        SaveImport(Path.GetFileName(Path.TrimEndingDirectorySeparator(path)) + ".cbz", staging =>
            Task.Run<string?>(() =>
            {
                Archive.FromFolder(path, staging, token);
                // The folder encoder has already verified every image.
                return Archive.Index(staging, false, "", 0, token).Title;
            }, token), token);

    private async Task<string> SaveImport(string name, Func<string, Task<string?>> prepare, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (!IsBookName(name)) throw new InvalidDataException("请选择 PDF、CBZ、ZIP、CB7、7Z 或图片文件夹。");
        if (Books.Contains(name, StringComparer.OrdinalIgnoreCase))
            throw new IOException("已有同名漫画，请从书库打开，或更改外部文件名后再导入。");
        var staging = Path.Combine(folder, "." + Guid.NewGuid() + Path.GetExtension(name));
        try
        {
            string? title = await prepare(staging);
            token.ThrowIfCancellationRequested();
            string destination = Path.Combine(folder, name);
            File.Move(staging, destination, overwrite: false);
            if (!ReadOnly && title is { Length: > 0 and <= 120 } && !title.Any(char.IsControl) && !state.Titles.ContainsKey(name))
            {
                try { Save(state with { Titles = new(state.Titles) { [name] = title } }); }
                catch { File.Delete(destination); throw; }
            }
            Books = [name, .. Books];
            try { await LinkPending(name, CancellationToken.None); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException or SourceFailure)
            {
                // The book itself has already been imported. Keep unmatched
                // history in the metadata for a later restore attempt.
            }
            return name;
        }
        finally { File.Delete(staging); }
    }

    internal void Toggle(string book)
    {
        _ = FileFor(book);
        bool removing = state.Favorites.Contains(book);
        Save(state with
        {
            Favorites = removing ? state.Favorites.Where(b => b != book).ToArray() : [.. state.Favorites, book],
            RemovedStars = removing ? [.. state.RemovedStars, book] : state.RemovedStars.Where(b => b != book).ToArray()
        });
    }

    internal void SetTheme(ColorMode theme) => Save(state with { Theme = theme });

    internal void SetReading(ReaderMode mode, ReaderDirection direction) => Save(state with { Mode = mode, Direction = direction });

    internal ComicIndex Index(string book, CancellationToken token)
    {
        var saved = state;
        return Archive.Index(FileFor(book), false, saved.PageKeys.GetValueOrDefault(book) ?? "",
                             saved.Pages.GetValueOrDefault(book), token);
    }

    internal string Position(string book, Func<string, string, string>? localize = null)
    {
        localize ??= (zh, _) => zh;
        if (!state.Pages.TryGetValue(book, out uint index)) return localize("本地漫画", "Local comic");
        var label = state.Chapters.GetValueOrDefault(book);
        var number = Reading.Number(index);
        return (string.IsNullOrEmpty(label) ? "" : label + " · ") + localize($"第 {number} 页", $"Page {number}");
    }

    internal void Record(string book, uint page, ComicPage? entry = null, bool opened = false)
    {
        _ = FileFor(book);
        if (state.PrivateReading) return;
        var order = new Dictionary<string, long>(state.LocalOrder) { [book] = DateTime.UtcNow.Ticks };
        var counts = state.OpenCounts;
        if (opened) counts = new(counts) { [book] = checked(counts.GetValueOrDefault(book) + 1) };
        Save(state with
        {
            Pages = new(state.Pages) { [book] = page },
            PageKeys = new(state.PageKeys) { [book] = entry?.Key ?? "" },
            Chapters = new(state.Chapters) { [book] = entry?.Label ?? "" },
            OpenCounts = counts,
            LocalOrder = order, History = LocalHistory([book, .. state.History], order)
        });
    }

    private Preferences WithoutProgress(IEnumerable<string> books)
    {
        var targets = books.ToHashSet();
        Dictionary<string, T> Keep<T>(Dictionary<string, T> data) =>
            data.Where(item => !targets.Contains(item.Key)).ToDictionary();
        return state with
        {
            Pages = Keep(state.Pages), PageKeys = Keep(state.PageKeys),
            Chapters = Keep(state.Chapters), OpenCounts = Keep(state.OpenCounts),
            LocalOrder = Keep(state.LocalOrder), History = LocalHistory(state.History, state.LocalOrder, targets)
        };
    }

    internal void ClearProgress(IEnumerable<string> books) => Save(WithoutProgress(books));

    internal void Remove(string book)
    {
        // Never take a deletion path from the picker or metadata. Stage the private
        // copy next to the book so a failed metadata write can restore it.
        var path = FileFor(book);
        string staged = Path.Combine(folder, "." + Guid.NewGuid() + ".tmp");
        var titles = new Dictionary<string, string>(state.Titles);
        titles.Remove(book);
        var next = WithoutProgress([book]) with { Titles = titles,
            PerBook = state.PerBook.Where(p => p.Key != ReaderKey(book)).ToDictionary(),
            RemovedStars = state.Favorites.Contains(book) ? [.. state.RemovedStars, book] : state.RemovedStars,
            LocalPictures = state.LocalPictures.Where(p => p.Book != book).ToArray(),
            Favorites = state.Favorites.Where(b => b != book).ToArray() };
        File.Move(path, staged);
        try { Save(next); }
        catch { File.Move(staged, path); throw; }
        Books = Books.Where(b => b != book).ToArray();
        File.Delete(staged);
    }

    internal void Close(WindowBounds bounds, Section section) => Save(state with { Bounds = bounds, Selected = section });

    private void Save(Preferences next)
    {
        if (restoring) throw new IOException("正在恢复书库，请稍后重试。");
        if (ReadOnly) throw new InvalidDataException("书库设置无法读取。已保留原文件，暂时无法保存更改。");
        string temp = metadata + "." + Guid.NewGuid() + ".tmp";
        try
        {
            File.WriteAllBytes(temp, JsonSerializer.SerializeToUtf8Bytes(next));
            File.Move(temp, metadata, overwrite: true);
            state = next;
        }
        finally { File.Delete(temp); }
    }
}
