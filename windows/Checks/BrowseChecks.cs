using System.IO.Compression;
using System.Runtime.CompilerServices;
using System.Security.Cryptography;

namespace ReVenera;

internal static class BrowseChecks
{
    private static void Check(bool result, [CallerArgumentExpression(nameof(result))] string? step = null)
    {
        if (!result) throw new InvalidOperationException("Unexpected browse result in " + step);
    }

    private static async Task Reject(string code, Func<Task> operation)
    {
        try { await operation(); }
        catch (SourceFailure failure) when (failure.Code == code) { return; }
        throw new InvalidOperationException("Expected " + code);
    }

    internal static async Task Run(string root)
    {
        string directory = Path.Combine(root, "在线阅读");
        var library = new Library(directory);
        using var shelf = new SourceShelf(library.SourceRoot, true, RandomNumberGenerator.GetBytes(32));
        Task<T> Request<T>(object request) where T : class => shelf.Browse<T>(request, CancellationToken.None);
        async Task Install(string name)
        {
            string script = File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "SourceFixtures", name));
            var preview = await Request<InstallPreview>(new { op = "prepare", script });
            await Request<ShelfState>(new { op = "commit", ticket = preview.Ticket });
        }

        await Install("browse.js");
        await Install("second.js");
        const string key = "f5_a", other = "b2_other";
        var info = await Request<BrowseInfo>(new { op = "browseInfo", key });
        Check(info is { Search: true, Details: true, Read: true, Suggest: true });
        Check(info.Tags.Contains("冒险") && info.Discover[0].Title == "编辑推荐");
        Check((await Request<Suggestions>(new { op = "suggest", key, keyword = "海" })).Tags.Single() == "海洋");

        var search = new OnlineFeed(key) { Kind = "search", Options = [info.Filters[0].Value] };
        var second = new OnlineFeed(other) { Kind = "search" };
        var both = await Task.WhenAll(Request<OnlinePage>(search.NextRequest("风")), Request<OnlinePage>(second.NextRequest("风")));
        search.Append(both[0]);
        second.Append(both[1]);
        Check(search.Books[0] is { Key: key, Title: "风眼", Id: "007", Details: true } && search.More);
        Check(second.Books[0] is { Key: other, Title: "另一部", Id: "007", Details: false });
        Check((await Request<ShelfState>(new { op = "state" })).Selected == other);
        await Reject("unsupported", () => Request<OnlineDetails>(new { op = "detail", key = other, id = "007" }));
        search.Append(await Request<OnlinePage>(search.NextRequest("风")));
        Check(search.Books[1].Id == "卷/二" && !search.More);
        var duplicate = search.Books[0] with { Title = "后页的重复书名" };
        var freshBook = duplicate with { Id = "008", Title = "新书" };
        search.Append(new([duplicate, freshBook, freshBook], true, "after"));
        Check(search.Books.Count == 3 && search.Books[0].Title == "风眼" && search.Books[2].Title == "新书");
        search.Append(new([duplicate], true, "after2"));
        Check(search.Books.Count == 3 && search.Page == 4 && search.Cursor == "after2" && search.More);
        search.Reset();
        search.Options = ["reverse"];
        search.Language = "zh";
        search.Append(await Request<OnlinePage>(search.NextRequest("风")));
        Check(search.Page == 1 && search.Books.Single().Title == "风向");
        await Reject("source_error", () => Request<OnlinePage>(new OnlineFeed(key) { Kind = "search" }.NextRequest("error")));

        var explore = new OnlineFeed(key) { Kind = "discover", Channel = info.Discover[0].Id };
        explore.Append(await Request<OnlinePage>(explore.NextRequest("")));
        Check(explore.Cursor == "2:+/风" && explore.More);
        explore.Append(await Request<OnlinePage>(explore.NextRequest("")));
        Check(!explore.More && explore.Books[1].Title == "风向");
        var channel = info.Categories[0].Id;
        var config = await Request<BrowseInfo>(new { op = "browseInfo", key, channel });
        var category = new OnlineFeed(key) { Kind = "category", Channel = channel,
            Options = [config.CategoryFilters[0].Options[1].Id] };
        category.Append(await Request<OnlinePage>(category.NextRequest("")));
        Check(category.Books.Single().Title == "风向");
        var rank = new OnlineFeed(key) { Kind = "rank", Channel = "day" };
        await Reject("denied", () => Request<OnlinePage>(rank.NextRequest("")));
        await Request<ShelfState>(new { op = "grant", key, value = true });
        rank.Append(await Request<OnlinePage>(rank.NextRequest("")));
        Check(rank.Books.Single().Id == "007");
        await Request<ShelfState>(new { op = "grant", key, value = false });
        await Reject("denied", () => Request<OnlinePage>(rank.NextRequest("")));

        var detail = await Request<OnlineDetails>(new { op = "detail", key, id = "007" });
        Check(detail is { Author: "林舟", Rating: "4.5", Related.Length: 1, Comments.Length: 1, Thumbnails.Length: 2 });
        Check(detail.Book.Tags[0] == "冒险" && detail.Chapters[1] is { Id: "e/2", Group: "下卷", Title: "归途" });
        var pages = await Request<OnlinePages>(new { op = "pages", key, id = "007", chapter = "e/2", group = "下卷" });
        var images = await Task.WhenAll(pages.Images.Select(url => Request<OnlineImage>(new { op = "image", key, url })));
        Check(images.Length == 2 && !images[0].Bytes.SequenceEqual(images[1].Bytes));
        using (var archive = ZipFile.OpenRead(Path.Combine(AppContext.BaseDirectory, "chapters.cbz")))
        using (var stream = archive.GetEntry("卷二/第10话/2.png")!.Open())
        using (var expected = new MemoryStream())
        {
            stream.CopyTo(expected);
            Check(images[0].Bytes.SequenceEqual(expected.ToArray()));
        }
        await Reject("stale", () => Request<OnlineImage>(new { op = "image", key = other, url = pages.Images[0] }));
        var single = await Request<OnlinePages>(new { op = "pages", key, id = "卷/二", chapter = "", group = "" });
        Check(single.Images.Length == 1);
        library.RecordOnline(detail.Book, detail.Chapters[1], 1);
        library.RememberSearch("风");
        library.RememberSearch("海洋");
        library.RememberSearch("风");
        var restored = new Library(directory);
        Check(restored.State.Searches.SequenceEqual(["风", "海洋"]));
        Check(restored.Target(detail, complete: true) is { Kind: ReaderTargetKind.Resumed, Index: 1, Page: 1 });
        Check(restored.Target(detail with { Book = second.Books[0] }, complete: true) is { Kind: ReaderTargetKind.Unread, Page: 0 });
        var otherVolume = detail with { Chapters = [detail.Chapters[1] with { Group = "上卷" }] };
        Check(restored.Target(otherVolume, complete: true, selected: 0).Page == 0);
        Check(restored.Target(detail, complete: true, selected: 0).Page == 0);
        restored.ClearSearches();
        Check(new Library(directory).State.Searches.Length == 0);

        await Install("source.js");
        var installed = (await Request<ShelfState>(new { op = "state" })).Items;
        library.SetSearchScope(new(SearchScope.Custom, [key, other, key]));
        var subset = new Library(directory).State.SearchScope;
        Check(subset.Keys.SequenceEqual([key, other]));
        Check(subset.Resolve(installed).Select(i => i.Key).SequenceEqual([key, other]));
        var unavailable = installed.Where(i => i.Key != key).Select(i => i.Key == other ? i with { Enabled = false } : i).ToArray();
        Check(subset.Resolve(unavailable).Length == 0);
        Check(subset.Resolve(installed.Select(i => i.Key == key ? i with { Search = false } : i)).Single().Key == other);
        library.SetSearchScope(subset with { Target = key });
        var one = new Library(directory).State.SearchScope;
        Check(one.Resolve(installed).Single().Key == key && one.Resolve(unavailable).Length == 0);
        library.SetSearchScope(one with { Target = SearchScope.All });
        var all = new Library(directory).State.SearchScope;
        Check(all.Resolve(installed).Length == 3 && all.Keys.SequenceEqual([key, other]));
        try
        {
            library.SetSearchScope(new(SearchScope.Custom, []));
            throw new InvalidOperationException("An empty custom search unexpectedly replaced the saved scope.");
        }
        catch (InvalidDataException) { }
        Check(new Library(directory).State.SearchScope.Target == SearchScope.All);
        var legacy = new OnlineFeed("b2_local") { Kind = "rank", Channel = "day" };
        await Request<ShelfState>(new { op = "grant", key = legacy.Key, value = true });
        await Reject("login_required", () => Request<OnlinePage>(legacy.NextRequest("")));
        await Request<ShelfState>(new { op = "login", key = legacy.Key, username = "fixture", password = "accept" });
        Check((await Request<OnlinePage>(legacy.NextRequest(""))).Comics[0].Title == "风向");
        var rapid = new OnlineFeed("b2_local") { Kind = "search" };
        var pending = Request<OnlinePage>(rapid.NextRequest("cancel"));
        await Task.Delay(150);
        var fresh = Request<OnlinePage>(rapid.NextRequest("风"));
        await Reject("cancelled", () => pending.WaitAsync(TimeSpan.FromSeconds(5)));
        Check((await fresh).Comics[0].Title == "风眼");
        Console.WriteLine("Windows search, discovery, categories, ranking, detail, page images, resume and cancellation passed");
    }
}
