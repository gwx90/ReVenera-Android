using ReVenera;
using System.IO.Compression;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;

if (args is ["--network"])
{
    var isolated = Directory.CreateTempSubdirectory("ReVenera-Network-");
    try
    {
        var app = new Library(isolated.FullName);
        var key = System.Security.Cryptography.RandomNumberGenerator.GetBytes(32);
        await NetworkReview.Run(app, () => Task.FromResult(new SourceShelf(app.SourceRoot, false, key)));
    }
    finally { isolated.Delete(true); }
    return;
}

if (args.Length != 2) throw new ArgumentException("Checks <HomeSamples directory> <results.json>");
Console.WriteLine($"Native bridge {RuntimeInformation.OSDescription} {RuntimeInformation.ProcessArchitecture}");

static void Check(bool result, [CallerArgumentExpression(nameof(result))] string? test = null)
{
    if (!result) throw new InvalidOperationException("Unexpected reader state in " + test);
}

static void Reject<T>(Action test) where T : Exception
{
    try { test(); }
    catch (T) { return; }
    throw new InvalidOperationException("Expected " + typeof(T).Name);
}

Slot[] slots = [new("local.a"), new("local.b", true), new("local.c")];
Check(Layout.Visible(slots).SequenceEqual(["local.a", "local.c"]));
Check(Layout.Visible(slots, new Placement(1, ["local.c", "local.b", "local.a"], ["local.c"]))
    .SequenceEqual(["local.b", "local.a"]));
Reject<InvalidDataException>(() => Layout.Visible([new("bad")]));
Reject<InvalidDataException>(() => Layout.Visible([slots[0], slots[0]]));
Reject<InvalidDataException>(() => Layout.Visible([new("a." + new string('x', 65536))]));
Reject<InvalidDataException>(() => Layout.Visible(slots, new Placement(2, [], [])));
Reject<OperationCanceledException>(() => Layout.Visible(slots, token: new CancellationToken(true)));
Parallel.For(0, 128, _ => Check(Layout.Visible(slots).Length == 2));
var draft = Layout.Default(slots);
Check(draft.OrderedIds.SequenceEqual(["local.a", "local.b", "local.c"]) && draft.HiddenIds.SequenceEqual(["local.b"]));
Check(!draft.CanAdd("local.a") && draft.CanAdd("local.a", repeatable: true));
draft = draft.Edit(LayoutChange.Show, "local.b", []).Edit(LayoutChange.Copy, "local.b", ["local.b"], "local.d");
Check(draft.OrderedIds.Last() == "local.d" && draft.HiddenIds.Length == 0);
draft = draft.Edit(LayoutChange.Move, "local.d", [], "local.a").Edit(LayoutChange.Hide, "local.b", []);
Check(draft.OrderedIds.SequenceEqual(["local.d", "local.a", "local.b", "local.c"]));
draft = draft.Edit(LayoutChange.Remove, "local.a", ["local.b"]).Edit(LayoutChange.Remove, "local.b", ["local.b"]);
Check(draft.OrderedIds.SequenceEqual(["local.d", "local.a", "local.c"]) && draft.HiddenIds.Length == 0);
var future = draft with { SchemaVersion = 2 };
Check(!future.CanAdd("local.e") && future.Edit(LayoutChange.Hide, "local.a", []).HiddenIds.Length == 0);

var spread = ReaderMode.Spread;
var pages = new Reading(5, new("", "", 0, [
    new("a", "", "序", true), new("b", "", "序", false), new("c", "", "序", false),
    new("d", "", "序", true), new("e", "", "序", false)]));
Check(pages.Starts.SequenceEqual([0, 3]));
Check(pages.Turns(2, spread) is { Count: 1, Next: 3, Automatic: -1 });
Check(pages.Turns(3, spread) is { Previous: 2, Count: 2, Next: null, Automatic: -1 });
OnlineChapter[] volumes = [new("1", "", "A"), new("2", "", "A"), new("1", "", "B")];
Check(Reading.Adjacent(volumes, 1) is { Previous: 0, Next: null });
Check(Reading.Adjacent(volumes, 2) is { Previous: null, Next: null });
var single = new Reading(1, null);
Check(single.Turns(0, spread, canPrevious: true, canNext: true) is { Previous: -1, Next: 1, Automatic: -1 });
Check(single.Turns(0, spread) is { Previous: null, Next: null });
Check(Reading.Number(0) == 1 && Reading.Index(1) == 0 && Reading.Clamp(25, 4) == 3);
Check(Reading.BookmarkKey("comic", "page", 1) == Reading.BookmarkKey("comic", "page", 3));
Check(Reading.BookmarkKey("comic", "", 1) != Reading.BookmarkKey("comic", "", 3));
new Replay(args[0]).Run(args[1]);
var root = Directory.CreateTempSubdirectory();
try
{
    await SourceChecks.Run(root.FullName);
    await BrowseChecks.Run(root.FullName);
    await CollectionChecks.Run(root.FullName);
    await SettingsChecks.Run(root.FullName);
    await BackupChecks.Run(root.FullName);
    var dir = Path.Combine(root.FullName, "Shelf");
    var source = Path.Combine(root.FullName, "远行.pdf");
    File.WriteAllText(source, "original");
    var library = new Library(dir);
    Check(!library.Books.Any() && !library.History.Any() && !library.Favorites.Any());
    Task<bool> Valid(string file) => Task.FromResult(File.ReadAllText(file) == "original");
    Task Import(Func<string, Task<bool>> validate, CancellationToken token = default) =>
        library.ImportAsync(source, validate, token);

    using var cancellation = new CancellationTokenSource();
    Reject<OperationCanceledException>(() => Import(file =>
    {
        cancellation.Cancel();
        return Valid(file);
    }, cancellation.Token).GetAwaiter().GetResult());
    Reject<UnauthorizedAccessException>(() => Import(_ => throw new UnauthorizedAccessException()).GetAwaiter().GetResult());
    Reject<InvalidDataException>(() => Import(_ => Task.FromResult(false)).GetAwaiter().GetResult());
    Check(!Directory.EnumerateFiles(Path.Combine(dir, "Books")).Any());
    string name = await library.ImportAsync(source, Valid, default);
    File.WriteAllText(source, "different");
    Reject<IOException>(() => Import(Valid).GetAwaiter().GetResult());
    Check(File.ReadAllText(library.FileFor(name)) == "original" && File.ReadAllText(source) == "different");
    Reject<FileNotFoundException>(() => library.FileFor("../远行.pdf"));
    Check(library.Search("远").Single() == name && !library.Search("不存在").Any());
    library.Toggle(name);
    library.Record(name, 7);
    library.Record(name, 1);
    string[] modules = Library.Modules.Select(slot => slot.Id).Reverse().ToArray();
    library.Configure(new Placement(1, modules, modules));
    var bounds = new WindowBounds(-1600, -400, 3030, 240);
    library.Close(bounds, Section.Favorites);
    var restart = new Library(dir);
    Check(restart.State.Pages[name] == 1 && restart.History.Single().Local == name && restart.Favorites.Single() == name);
    Check(restart.State.Selected == Section.Favorites && restart.State.Bounds == bounds);
    Check(bounds.In(new(0, 0, 1920, 1080)) == new WindowBounds(0, 0, 1920, 420));
    Check(Layout.Visible(Library.Modules, restart.State.Layout).Length == 0);
    restart.Configure(null);
    Check(Layout.Visible(Library.Modules, restart.State.Layout).Length == 2);
    var cbz = Path.Combine(root.FullName, "多卷.cbz");
    File.Copy(Path.Combine(AppContext.BaseDirectory, "chapters.cbz"), cbz);
    var folder = Path.Combine(root.FullName, "山谷");
    ZipFile.ExtractToDirectory(cbz, folder);
    var original = Path.Combine(folder, "卷二", "第10话", "2.png");
    var originalPage = File.ReadAllBytes(original);
    Reject<OperationCanceledException>(() => restart.ImportFolderAsync(folder, new CancellationToken(true)).GetAwaiter().GetResult());
    string album = await restart.ImportFolderAsync(folder, default);
    Check(album == "山谷.cbz" && restart.Index(album, default).Chapters.SequenceEqual([0, 2]));
    Check(Archive.Image(restart.FileFor(album), "卷二/第10话/2.png", default).SequenceEqual(originalPage));
    Reject<IOException>(() => restart.ImportFolderAsync(folder, default).GetAwaiter().GetResult());
    restart.Remove(album);
    Check(File.ReadAllBytes(original).SequenceEqual(originalPage));
    var badFolder = Directory.CreateDirectory(Path.Combine(root.FullName, "损坏"));
    File.WriteAllText(Path.Combine(badFolder.FullName, "1.png"), "broken");
    Reject<InvalidDataException>(() => restart.ImportFolderAsync(badFolder.FullName, default).GetAwaiter().GetResult());
    Check(Directory.EnumerateFiles(Path.Combine(dir, "Books")).Single() == restart.FileFor(name));
    Console.WriteLine("Folder: grouped CBZ, duplicate, cancellation, original files and staging cleanup passed");

    using (var archive = ZipFile.Open(cbz, ZipArchiveMode.Update))
    using (var extra = archive.CreateEntry("metadata.json").Open())
        extra.Write("""{"title":"  晴日  "}"""u8);
    var damaged = Path.Combine(root.FullName, "损坏.zip");
    File.WriteAllText(damaged, "invalid");
    Reject<InvalidDataException>(() => restart.ImportAsync(damaged, Valid, default).GetAwaiter().GetResult());
    string book = await restart.ImportAsync(cbz, Valid, default);
    string path = restart.FileFor(book);
    Check(restart.Title(book) == "晴日" && restart.Search("晴日").Single() == book);
    Reject<InvalidDataException>(() => Archive.Index(path + ".missing", false, "", 0, default));
    Reject<IOException>(() => restart.ImportAsync(cbz, Valid, default).GetAwaiter().GetResult());
    var comic = restart.Index(book, default);
    Check(comic.Cover == "cover.png" && comic.Resume == 0 && !comic.Missing);
    Check(comic.Chapters.SequenceEqual([0, 2]) && comic.Pages.Length == 4);
    Check(comic.Pages.Select(p => p.ChapterStart).SequenceEqual([true, false, true, false]));
    var repeatedHeadings = comic with { Pages = comic.Pages.Select(p => p with { Group = "", Chapter = "序" }).ToArray() };
    Check(repeatedHeadings.Chapters.SequenceEqual([0, 2]));
    var page = comic.Pages[2];
    Check(page.Label == "卷二 · 第10话" && page.Key == "卷二/第10话/2.png");
    var bytes = Archive.Image(path, page.Key, default);
    Check(bytes.Length > 128 && !bytes.SequenceEqual(Archive.Image(path, comic.Cover, default)));
    Reject<InvalidDataException>(() => Archive.Image(path, "../not-a-page", default));
    Reject<OperationCanceledException>(() => Archive.Image(path, page.Key, new CancellationToken(true)));
    var reading = new Reading(4, comic);
    Check(reading.Turns(0, ReaderMode.Spread).Count == 2 && reading.Turns(1, ReaderMode.Spread).Count == 1);
    Check(reading.Turns(2, ReaderMode.Spread).Previous == 0 && reading.Turns(2, ReaderMode.Scroll).Previous == 1);
    foreach (var direction in Enum.GetValues<ReaderDirection>())
    foreach (var mode in Enum.GetValues<ReaderMode>())
    {
        var axis = new PageAxis(mode, direction);
        Check(axis.Vertical == (direction == ReaderDirection.TopToBottom));
        Check(axis.Reverse == (direction == ReaderDirection.RightToLeft));
        Check(axis.Step(-1, 0) == (axis.Vertical ? 0 : axis.Reverse ? 1 : -1));
        Check(axis.Step(0, 1) == (axis.Vertical ? 1 : 0));
        double offset = axis.LogicalOffset(160, 600);
        Check(offset == (axis.Reverse ? 440 : 160) && axis.LogicalOffset(offset, 600) == 160);
    }
    restart.SetTheme(ColorMode.Dark);
    restart.SetReading(ReaderMode.Scroll, ReaderDirection.RightToLeft);
    restart.Rename(book, "雨夜列车");
    Reject<InvalidDataException>(() => restart.Rename(book, " \t "));
    restart.Record(book, 2, page, opened: true);
    restart.Record(book, 2, page);
    File.Move(cbz, cbz + ".away"); // The selected original is no longer accessible.
    var reopened = new Library(dir);
    Check(reopened.State.Theme == ColorMode.Dark);
    Check(reopened.State.Direction == ReaderDirection.RightToLeft && reopened.State.Mode == ReaderMode.Scroll);
    Check(reopened.Title(book) == "雨夜列车" && reopened.Search("雨夜").Single() == book && reopened.Search("多卷").Single() == book);
    Check(reopened.Index(book, default).Resume == 2 && reopened.Position(book).Contains(page.Label));
    using (var archive = ZipFile.Open(path, ZipArchiveMode.Update))
    using (var extra = archive.CreateEntry("卷一/第1话/1.png").Open())
        extra.Write(Archive.Image(cbz + ".away", comic.Pages[0].Key, default));
    var revised = reopened.Index(book, default);
    Check(revised.Resume == 3 && !revised.Missing && revised.Pages[3].Key == page.Key);
    Check(Archive.Image(path, revised.Pages[revised.Resume].Key, default).SequenceEqual(bytes));
    Check(Archive.Index(path, false, "absent", uint.MaxValue, default) is { Missing: true, Resume: 4 });
    Console.WriteLine("Reading: real CBZ cover, grouped chapters, spread, restart, reorder and missing key passed");

    // Read the original bool from actual saved layout JSON. The next save
    // must only write the three-way View field.
    var feedDir = Path.Combine(root.FullName, "OldFeeds");
    Directory.CreateDirectory(feedDir);
    string oldLayout = Path.Combine(feedDir, "Library.json");
    foreach (bool grid in new[] { false, true })
    {
        File.WriteAllText(oldLayout, System.Text.Json.JsonSerializer.Serialize(new
        {
            Version = 1,
            Layout = new Placement(1, [.. modules, HomeFeed.Daily], []),
            Feeds = new[] { new { Id = HomeFeed.Daily, Grid = grid, Granted = true } }
        }));
        var oldFeed = new Library(feedDir);
        Check(!oldFeed.ReadOnly && oldFeed.State.Feeds.Single().View == (grid ? FeedView.Grid : FeedView.List));
        oldFeed.Configure(oldFeed.State.Layout, oldFeed.State.Feeds);
        Check(!File.ReadAllText(oldLayout).Contains("\"Grid\""));
        Check(new Library(feedDir).State.Feeds.Single().View == oldFeed.State.Feeds.Single().View);
    }
    // Compare local calendar days, full batches and tied ranks with the common Rust fixture.
    var sample = Path.Combine(root.FullName, "HomeRules");
    var samples = Directory.CreateDirectory(Path.Combine(sample, "Books"));
    foreach (string id in new[] { "d", "a", "c", "b" }) File.WriteAllBytes(Path.Combine(samples.FullName, id + ".pdf"), []);
    var picks = new Library(sample);
    var example = new DateOnly(2024, 10, 4);
    var one = new HomeFeed(HomeFeed.Daily, Granted: true, Limit: 1);
    picks.Configure(new(1, [.. modules, one.Id], []), one);
    Check(picks.LocalPicks(one, example, seed: 1).Books.SequenceEqual(["b.pdf"]));
    Check(picks.LocalPicks(one, example, batch: 1, seed: 1).Books.SequenceEqual(["c.pdf"]));
    var tied = HomeFeed.Ranking().WithGrant(true);
    picks.Configure(new(1, [.. modules, tied.Id], []), tied);
    Check(picks.LocalPicks(tied, example).Books.SequenceEqual(["a.pdf", "b.pdf", "c.pdf", "d.pdf"]));
    Check(!picks.Permits(tied, "open-details", editing: true) && !picks.Permits(tied, "refresh"));
    var daily = new HomeFeed(HomeFeed.Daily, Granted: true, Limit: 1, View: FeedView.Carousel);
    var rank = HomeFeed.Ranking() with { Granted = true };
    var second = HomeFeed.Ranking() with { Source = LocalSource.Favorites, View = FeedView.List, Granted = true };
    string[] order = [second.Id, daily.Id, .. modules, rank.Id];
    var today = new DateOnly(2026, 6, 1);
    reopened.Configure(new(1, order, []), daily, rank, second);
    Check(reopened.VisibleModules().SequenceEqual(order));
    Check(reopened.LocalPicks(daily, today).Books.Single() != reopened.LocalPicks(daily, today.AddDays(1)).Books.Single());
    Check(reopened.LocalPicks(daily, today, 1).Books.Single() != reopened.LocalPicks(daily, today).Books.Single());
    Check(reopened.LocalPicks(second, today).Books.Single() == name && reopened.LocalPicks(rank, today).Books.First() == book);
    Check(reopened.State.OpenCounts[book] == 1);
    Check(!rank.From(LocalSource.History).Granted);
    Check(reopened.LocalPicks(daily, today).CanShuffle);
    Check(reopened.CanOpen(rank, book) && reopened.CanOpen(second, name));
    Check(!reopened.CanOpen(second, book) && !reopened.CanOpen(rank, "gone.cbz"));
    var unread = daily with { UnreadOnly = true };
    reopened.Configure(new(1, order, []), unread, rank, second);
    Check(!reopened.LocalPicks(unread, today).Books.Any() && !reopened.LocalPicks(unread, today).CanShuffle);
    Check(!reopened.CanOpen(daily, name) && !reopened.CanOpen(unread, name));
    Check(!unread.From(LocalSource.History).UnreadOnly);
    reopened.ClearProgress([name]);
    Check(reopened.LocalPicks(unread, today).Books.Single() == name);
    reopened.Configure(new(1, order, []), daily, rank with { Granted = false }, second);
    Check(!reopened.CanOpen(rank, book) && reopened.CanOpen(second, name));
    var restore = new Library(dir);
    Check(!restore.LocalPicks(rank, today).Books.Any() && restore.LocalPicks(second, today).Books.Single() == name);
    Check(restore.State.Feeds.Single(feed => feed.Id == second.Id).View == FeedView.List);
    Check(restore.State.Feeds.Single(feed => feed.Id == daily.Id).View == FeedView.Carousel);
    Check(restore.State.Feeds.Single(feed => feed.Id == rank.Id).View == FeedView.Grid);
    Reject<InvalidDataException>(() => restore.Configure(new(1, order, []), daily, rank with { View = (FeedView)99 }, second));
    restore.Configure(new(1, order, []), daily, rank with { View = FeedView.Carousel }, second);
    Check(new Library(dir).State.Feeds.Count(feed => feed.View == FeedView.Carousel) == 2);
    Reject<InvalidDataException>(() => restore.Configure(new(1, order, []), daily, rank, rank));
    restore.Configure(new(1, order, order), daily, rank, second);
    restore = new Library(dir);
    Check(!restore.CanOpen(second, name));
    Check(!restore.VisibleModules().Any() && restore.Books.Length == 2 && !restore.LocalPicks(second, today).Books.Any());
    var full = Enumerable.Range(0, Library.MaxInstances - modules.Length).Select(_ => HomeFeed.Ranking()).ToArray();
    var ids = modules.Concat(full.Select(feed => feed.Id)).ToArray();
    restore.Configure(new(1, ids, []), full);
    Check(restore.VisibleModules().Length == Library.MaxInstances && !restore.State.Layout!.CanAdd("", repeatable: true));
    var fullDraft = restore.State.Layout!.Edit(LayoutChange.Hide, ids[^1], ids);
    Check(fullDraft.OrderedIds.SequenceEqual(ids) && fullDraft.HiddenIds.Single() == ids[^1]);
    Reject<InvalidDataException>(() => restore.Configure(new(1, modules, [modules[0], modules[0]])));
    Reject<InvalidDataException>(() => restore.Configure(new(1, modules, ["local.not-installed"])));
    Reject<InvalidDataException>(() => restore.Configure(new(2, modules, [])));
    var overflow = HomeFeed.Ranking();
    Reject<InvalidDataException>(() => restore.Configure(new(1, [.. ids, overflow.Id], []), [.. full, overflow]));
    restore.Configure(null);
    Check(restore.State.Feeds.Length == 0 && restore.VisibleModules().Length == 2);
    Console.WriteLine("Home: migration, carousel, Rust batches and ties, stale actions, independent grants, limits, hide and reset passed");

    restore.ClearProgress([book, name]);
    Check(!restore.History.Any() && !restore.State.Pages.Any() && !restore.State.PageKeys.Any());
    Check(!restore.State.OpenCounts.Any() && restore.Favorites.Single() == name && File.Exists(path));
    restore.Record(book, 3, page, true);
    restore.Toggle(book);
    Reject<FileNotFoundException>(() => restore.Remove(cbz + ".away"));
    restore.Remove(book);
    Check(!File.Exists(path) && File.Exists(cbz + ".away") && !restore.State.Titles.ContainsKey(book));
    Check(new Library(dir).Favorites.Single() == name && !new Library(dir).History.Any());
    File.Delete(library.FileFor(name));
    Check(!new Library(dir).History.Any());
    File.WriteAllText(Path.Combine(dir, "Library.json"), """{"Version":1,"Pages":{"远行.pdf":6}}""");
    var legacy = new Library(dir);
    Check(!legacy.ReadOnly && legacy.State.Pages[name] == 6 && legacy.VisibleModules().Length == 2);
    foreach (string data in new[] { "{", "{\"Version\":2}", "{\"Pages\":null}", "{\"Layout\":{}}", "{\"Feeds\":[null]}", "{\"OpenCounts\":null}",
        """{"Layout":{"SchemaVersion":2,"OrderedIds":["local.shortcuts","local.recent"],"HiddenIds":[]}}""",
        """{"Pages":{"invalid.pdf":4294967295}}""" })
    {
        var json = Path.Combine(dir, "Library.json");
        File.WriteAllText(json, data);
        var protectedLibrary = new Library(dir);
        Check(protectedLibrary.ReadOnly);
        Reject<InvalidDataException>(() => protectedLibrary.Close(bounds, Section.Local));
        Check(File.ReadAllText(json) == data);
    }
    Console.WriteLine("Library: cancel, denial, corruption, duplicates, restart, layout and window bounds passed");
}
finally { root.Delete(true); }
