using System.Runtime.CompilerServices;
using System.Text.Json;

namespace ReVenera;

internal static class SettingsChecks
{
    private static void Check(bool result, [CallerArgumentExpression(nameof(result))] string? name = null)
    {
        if (!result) throw new InvalidOperationException("Windows preference check failed: " + name);
    }

    internal static async Task Run(string root)
    {
        var directory = Path.Combine(root, "偏好");
        var shelf = new Library(directory);
        var book = await shelf.ImportAsync(Path.Combine(AppContext.BaseDirectory, "chapters.cbz"),
            _ => Task.FromResult(false), default);
        var key = Library.ReaderKey(book);
        var other = Library.ReaderKey(book + ".pdf");
        var local = shelf.LocalBook(book);
        var chapter = new OnlineChapter("e/2", "归途", "下卷");
        Check(key == Library.ReaderKey(local) && key != Library.ReaderKey(local with { Key = "another" }));
        Check(shelf.Start == Section.Home);
        shelf.SetLaunch(Section.History);
        shelf.SetLanguage("zh-TW");
        shelf.SetNetwork(new(true, 10));
        shelf.SetReading(ReaderMode.Single, ReaderDirection.RightToLeft);
        shelf.SetLayer(null, new(ReaderMode.Scroll, Numbers: false));
        shelf.SetLayer(key, new(Direction: ReaderDirection.TopToBottom));
        shelf = new Library(directory);
        Check(shelf.Start == Section.History && shelf.State.Language == "zh-TW" && shelf.State.Network == new NetworkSettings(true, 10));
        Check(shelf.Effective(key) is { Mode: ReaderMode.Scroll, Direction: ReaderDirection.TopToBottom, Numbers: false });
        Check(shelf.Effective(other) is { Mode: ReaderMode.Scroll, Direction: ReaderDirection.RightToLeft, Numbers: false });
        shelf.Adjust(key, ReaderMode.Spread, null);
        Check(shelf.Effective(key).Mode == ReaderMode.Spread && shelf.Effective(other).Mode == ReaderMode.Scroll);
        shelf.SetLayer(key, new(ReaderMode.Single, Numbers: true, DoubleTap: false, Seconds: 2));
        Check(shelf.Effective(key) is { Mode: ReaderMode.Single, Numbers: true, DoubleTap: false, Seconds: 2 });
        shelf.SetLayer(key, new());
        Check(shelf.Effective(key) == shelf.Effective(other));
        shelf.SetLayer(null, new());
        Check(shelf.Effective(key) is { Mode: ReaderMode.Single, Direction: ReaderDirection.RightToLeft, Numbers: true });
        shelf.SetLaunch(null);
        shelf.Close(new(0, 0, 512, 640), Section.Categories);
        Check(new Library(directory).Start == Section.Categories);
        var order = new[] { "ltr", "rtl", "vertical", "spread", "spread-rtl", "paged-vertical", "scroll-ltr", "scroll-rtl" };
        foreach (var mode in order)
        {
            var (layout, direction) = Library.ReadMode(mode);
            Check(Library.WriteMode(layout, direction) == mode);
        }
        // Legacy Windows saves used two JSON strings and upper-case SHA-256.
        static string Legacy(string left, string right) => Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(
            JsonSerializer.SerializeToUtf8Bytes(new[] { left, right })));
        var online = local with { Key = "f5_a", Id = "007" };
        var detail = new OnlineDetails(online, "", "", "", [chapter], [], [], []);
        var data = shelf.State with { OnlineMarks = [new(Legacy(online.Key, online.Id), Legacy(chapter.Group, chapter.Id), 4)] };
        File.WriteAllBytes(Path.Combine(directory, "Library.json"), JsonSerializer.SerializeToUtf8Bytes(data));
        shelf = new Library(directory);
        Check(shelf.Target(detail, complete: true) is { Kind: ReaderTargetKind.Resumed, Index: 0, Page: 4 });
        shelf.RecordOnline(online, chapter, 4);
        var migrated = new Library(directory).State.OnlineMarks.Single();
        Check(migrated.Book == "70bca23d840ba932db71013fbe1235e3bf6ad127c5b150418af00e6aedff55f0");
        Check(migrated.Chapter == "27064a53a4442f57b4e424d75a29f763965a95e69b423fc147d81960b71752f8");
        var android = new OnlineMark(migrated.Book, Library.Identity("", chapter.Id), 2);
        File.WriteAllBytes(Path.Combine(directory, "Library.json"), JsonSerializer.SerializeToUtf8Bytes(
            shelf.State with { OnlineMarks = [android] }));
        shelf = new Library(directory);
        Check(shelf.Target(detail, complete: true) is { Kind: ReaderTargetKind.Resumed, Index: 0, Page: 2 });
        // A downloaded subset cannot establish that an ungrouped identifier is unique.
        Check(shelf.Target(detail, complete: false).Kind == ReaderTargetKind.Missing);
        Check(shelf.Target(detail, complete: false, selected: 0) is { Kind: ReaderTargetKind.Manual, Index: 0, Page: 0 });
        var ambiguous = detail with { Chapters = [chapter with { Group = "上卷" }, chapter] };
        Check(shelf.Target(ambiguous, complete: true, selected: 1).Page == 0);
        Check(shelf.Target(ambiguous, complete: true).Kind == ReaderTargetKind.Missing);
        var gone = detail with { Chapters = [chapter with { Id = "gone" }] };
        Check(shelf.Target(gone, complete: true).Kind == ReaderTargetKind.Missing && shelf.State.OnlineMarks.Single() == android);
        var unread = detail with { Book = online with { Id = "no-history" } };
        Check(shelf.Target(unread, complete: true) is { Kind: ReaderTargetKind.Unread, Index: 0, Page: 0 });
        Check(shelf.Target(unread, complete: false) is { Kind: ReaderTargetKind.Unread, Index: 0, Page: 0 });
        Check(shelf.Target(unread with { Chapters = [] }, complete: true).Kind == ReaderTargetKind.Missing);
        File.WriteAllBytes(Path.Combine(directory, "Library.json"), JsonSerializer.SerializeToUtf8Bytes(
            shelf.State with { OnlineMarks = [android, migrated] }));
        shelf = new Library(directory);
        Check(shelf.Target(detail, complete: true, selected: 0).Page == 4);
        Check(shelf.Target(detail, complete: true) is { Kind: ReaderTargetKind.Resumed, Index: 0, Page: 4 });
        Check(shelf.Target(detail, complete: false, selected: 0).Page == 4);
        shelf.RecordOnline(online, chapter, 7);
        Check(shelf.Target(ambiguous, complete: false) is { Kind: ReaderTargetKind.Resumed, Index: 1, Page: 7 });
        Check(shelf.Target(ambiguous, complete: true, selected: 0).Page == 0);
        var reordered = detail with { Chapters = [chapter, chapter with { Group = "上卷" }] };
        Check(shelf.Target(reordered, complete: true) is { Index: 0, Page: 7 });
        Check(Library.Identity("a:b", "c") != Library.Identity("a", "b:c"));
        Console.WriteLine("Windows settings: launch, network, scope inheritance, reset, v1 reader codes and legacy progress passed");
    }
}
