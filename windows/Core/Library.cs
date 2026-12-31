using System.Text.Json;

namespace ReVenera;

internal enum Section { Home, Favorites, Explore, Categories, Local, History, Updates, Pictures, Sources, Settings }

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

internal record Preferences
{
    public int Version { get; init; } = 1;
    public string[] Favorites { get; init; } = [];
    public string[] History { get; init; } = [];
    public Dictionary<string, uint> Pages { get; init; } = [];
    public Placement? Layout { get; init; }
    public Section Selected { get; init; }
    public WindowBounds? Bounds { get; init; }
}

internal sealed class Library
{
    internal static readonly Slot[] Modules = [new("local.shortcuts"), new("local.recent")];
    private readonly string folder;
    private readonly string metadata;
    private Preferences state;
    internal Preferences State => state;
    internal bool ReadOnly { get; }
    internal string[] Books { get; private set; }
    internal IEnumerable<string> History => state.History.Where(Books.Contains);
    internal IEnumerable<string> Favorites => Books.Where(state.Favorites.Contains);

    internal Library(string directory)
    {
        folder = Path.Combine(directory, "Books");
        metadata = Path.Combine(directory, "Library.json");
        Directory.CreateDirectory(folder);
        Books = Directory.EnumerateFiles(folder).Select(f => Path.GetFileName(f))
            .Where(IsBookName).Order(StringComparer.CurrentCultureIgnoreCase).ToArray();
        state = new();
        try
        {
            if (!File.Exists(metadata)) return;
            var saved = JsonSerializer.Deserialize<Preferences>(File.ReadAllBytes(metadata));
            if (saved is not { Version: 1, Favorites: not null, History: not null, Pages: not null }
                || !Enum.IsDefined(saved.Selected) || !IsLayout(saved.Layout))
                throw new InvalidDataException();
            state = saved;
        }
        catch (Exception error) when (error is IOException or JsonException or InvalidDataException or UnauthorizedAccessException)
        {
            ReadOnly = true; // Leave damaged and future files untouched, including on window close.
        }
    }

    private static bool IsLayout(Placement? value)
    {
        if (value == null) return true;
        var ids = Modules.Select(s => s.Id).ToHashSet();
        return value is { SchemaVersion: 1, OrderedIds: not null, HiddenIds: not null }
            && value.OrderedIds.Length == ids.Count && ids.SetEquals(value.OrderedIds)
            && value.HiddenIds.All(ids.Contains) && value.HiddenIds.Distinct().Count() == value.HiddenIds.Length;
    }

    internal static bool IsBookName(string name) =>
        !string.IsNullOrWhiteSpace(name) && !name.StartsWith('.') && !name.Contains('\\')
        && !name.Contains('/') && !name.Contains(':') && !name.Any(char.IsControl)
        && name.EndsWith(".pdf", StringComparison.OrdinalIgnoreCase);

    internal string FileFor(string book) => Books.Contains(book)
        ? Path.Combine(folder, book) : throw new FileNotFoundException("找不到这本漫画，请重新导入。");

    internal IEnumerable<string> Search(string text) => Books.Where(name =>
        Path.GetFileNameWithoutExtension(name).Contains(text, StringComparison.CurrentCultureIgnoreCase)
        || "本地漫画".Contains(text, StringComparison.CurrentCultureIgnoreCase));

    internal async Task<string> ImportAsync(string path, Func<string, Task<bool>> validate, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var name = Path.GetFileName(path);
        if (!IsBookName(name)) throw new InvalidDataException("请选择 PDF 文件。");
        if (Books.Contains(name, StringComparer.OrdinalIgnoreCase))
            throw new IOException("已有同名漫画，请从书库打开，或更名后再导入。");
        var staging = Path.Combine(folder, "." + Guid.NewGuid() + ".tmp");
        try
        {
            await using (var input = File.OpenRead(path))
            await using (var output = new FileStream(staging, FileMode.CreateNew, FileAccess.Write, FileShare.None,
                                                     81920, FileOptions.Asynchronous))
                await input.CopyToAsync(output, token);
            if (!await validate(staging)) throw new InvalidDataException("无法打开，请检查 PDF 是否损坏或加密。");
            token.ThrowIfCancellationRequested();
            File.Move(staging, Path.Combine(folder, name), overwrite: false);
            Books = [name, .. Books];
            return name;
        }
        finally { File.Delete(staging); }
    }

    internal void Toggle(string book)
    {
        _ = FileFor(book);
        Save(state with { Favorites = state.Favorites.Contains(book)
            ? state.Favorites.Where(b => b != book).ToArray() : [.. state.Favorites, book] });
    }

    internal void Record(string book, uint page)
    {
        _ = FileFor(book);
        Save(state with
        {
            Pages = new(state.Pages) { [book] = page },
            History = [book, .. state.History.Where(other => other != book)]
        });
    }

    internal void Configure(Placement? layout)
    {
        if (!IsLayout(layout)) throw new InvalidDataException("首页布局无效。");
        _ = Layout.Visible(Modules, layout);
        Save(state with { Layout = layout });
    }

    internal void Close(WindowBounds bounds, Section section) => Save(state with { Bounds = bounds, Selected = section });

    private void Save(Preferences next)
    {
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
