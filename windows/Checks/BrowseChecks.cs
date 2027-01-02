using System.IO.Compression;
using System.Runtime.CompilerServices;
using System.Security.Cryptography;
using System.Text.Json;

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

    private static void SearchHistory(string root)
    {
        var path = Directory.CreateDirectory(Path.Combine(root, "旧搜索记录")).FullName;
        string file = Path.Combine(path, "Library.json");
        var previous = new Preferences
        {
            Searches = [" 风 ", "风", "Wind", "wind", "https://example.invalid/private",
                        .. Enumerable.Range(1, 25).Select(i => $"旧{i}")]
        };
        File.WriteAllBytes(file, JsonSerializer.SerializeToUtf8Bytes(previous));
        var library = new Library(path);
        Check(!library.ReadOnly && library.State.Searches.Length == 28);
        Check(library.State.Searches.Take(3).SequenceEqual(["风", "Wind", "wind"]));
        for (int i = 1; i <= 22; i++) library.RememberSearch($"词{i}");
        library.RememberSearch(" 词2 ");
        library.RememberSearch("https://example.invalid/private");
        var reopened = new Library(path);
        Check(reopened.State.Searches is ["词2", "词22", .., "旧25"] && reopened.State.Searches.Length == 50);
        reopened.SetPrivateReading(true);
        reopened.RememberSearch("private term");
        Check(new Library(path).State.Searches.SequenceEqual(library.State.Searches));
        reopened.RemoveSearch("词2");
        Check(new Library(path).State.Searches.SequenceEqual(library.State.Searches.Skip(1)));
        reopened.ClearSearches();
        Check(new Library(path).State.Searches.Length == 0);
    }

    private static async Task SourceSession(string root)
    {
        using var shelf = new SourceShelf(Path.Combine(root, "source-language"), true, RandomNumberGenerator.GetBytes(32))
            { UiLanguage = "en-US" };
        Task<T> Call<T>(object request) where T : class => shelf.Browse<T>(request, CancellationToken.None);
        string script = File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "SourceFixtures", "browse.js"));
        var preview = await Call<InstallPreview>(new { op = "prepare", script });
        var installed = await Call<ShelfState>(new { op = "commit", ticket = preview.Ticket });
        var item = installed.Items.Single();
        Check(item.Direct && !string.IsNullOrEmpty(item.SessionId));
        string key = item.Key;
        foreach (string keyword in new[] { "007", "https://books.example/007", "https://else.example/007" })
        {
            var target = await Call<DirectMatch>(new { op = "direct", key, item.ScriptDigest, item.SessionId, keyword });
            Check(target.Details && target.Link == SearchScope.IsLink(keyword));
            Check(target.Id == (keyword.Contains("else.") ? null : "007"));
        }
        var info = await Call<BrowseInfo>(new { op = "browseInfo", key });
        Check(info.Tags.Contains("冒险") && info.TagLabels?["冒险"] == "Adventure");
        Check(info.Filters[0].Title == "Order" && info.Filters[0].Options[1].Id == "reverse");
        Check(info.Ranking is [{ Id: "day", Title: "Daily" }]);
        Check(HomeOnline.Periods(item) is [{ Id: "day", Title: "日榜" }]);
        string input = "wind language:chinese";
        Check(item.TagSuggestions);
        var draft = await Call<Suggestions>(new { op = "suggest", key, keyword = "draft" });
        Check(draft.Tags.Contains("script suggestion"));
        var local = await Call<Suggestions>(new { op = "suggest", key, keyword = "draft", localOnly = true });
        Check(!local.Tags.Contains("script suggestion"));
        var aggregate = await Call<Suggestions>(new { op = "suggest", key, keyword = input, localOnly = true, interactive = false });
        Check(aggregate.Tags.Contains(input) && aggregate.CustomTags == null);
        var hints = await Call<Suggestions>(new { op = "suggest", key, item.ScriptDigest, item.SessionId, keyword = input });
        Check(hints.Tags.Contains(input) && hints.CustomTags?.Contains(input) == true);
        var query = await Call<TagInput>(new { op = "tagInput", key, item.ScriptDigest, item.SessionId, keyword = input });
        Check(query.Keyword == "wind language=chinese");
        var detail = await Call<OnlineDetails>(new { op = "detail", key, id = "007" });
        var tags = detail.DisplayTags.Where(t => t.Keyword == "海洋").ToArray();
        Check(tags.Select(tag => tag.Label).SequenceEqual(["Genre · Ocean", "Style · Ocean"]));
        Check((await Call<TagDestination>(detail.TagRequest(tags[0], item.ScriptDigest, item.SessionId))).Kind == "search");
        Check((await Call<TagDestination>(detail.TagRequest(tags[1], item.ScriptDigest, item.SessionId))).Kind == "category");
        var fields = await Call<SourceSetting[]>(new { op = "setting", key, item.SessionId, field = "wide", input = "true" });
        Check(fields.Single().Title == "Wide");
        async Task<SourceItem> Login(string username, string password = "accept") =>
            (await Call<ShelfState>(new { op = "login", key, username, password })).Items.Single();
        var first = await Login("first");
        var old = new OnlineFeed(key, item.ScriptDigest, first.SessionId) { Kind = "search" };
        await Reject("login_failed", () => Login("second", "refuse"));
        old.Append(await Call<OnlinePage>(old.NextRequest("whoami")));
        Check(old.Books.Single().Title == "en_US/first/true");
        var second = await Login("second");
        Check(second.SessionId != null && second.SessionId != first.SessionId);
        await Reject("stale", () => Call<OnlinePage>(old.NextRequest("whoami")));
        shelf.UiLanguage = "zh-TW";
        var current = new OnlineFeed(key, item.ScriptDigest, second.SessionId) { Kind = "search" };
        Check((await Call<OnlinePage>(current.NextRequest("whoami"))).Comics.Single().Title == "zh_TW/second/true");
        await Reject("login_expired", () => Call<OnlinePage>(current.NextRequest("expired")));
        Check(!(await Call<ShelfState>(new { op = "state" })).Items.Single().Logged);
        Console.WriteLine("Windows: direct links and IDs, localized tag targets, account switch, stale page and expiry passed.");
    }

    internal static async Task Run(string root)
    {
        SearchHistory(root);
        await SourceSession(root);
        await MixedDaily(root);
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

        var scripts = (await Request<ShelfState>(new { op = "state" })).Items.ToDictionary(s => s.Key, s => s.ScriptDigest);
        var search = new OnlineFeed(key, scripts[key]) { Kind = "search", Options = [info.Filters[0].Value] };
        var second = new OnlineFeed(other, scripts[other]) { Kind = "search" };
        var both = await Task.WhenAll(Request<OnlinePage>(search.NextRequest("风")), Request<OnlinePage>(second.NextRequest("风")));
        search.Append(both[0]);
        second.Append(both[1]);
        Check(search.Books[0] is { Key: key, Title: "风眼", Id: "007", Details: true } && search.More);
        Check(second.Books[0] is { Key: other, Title: "另一部", Id: "007", Details: false });
        library.SetFilters("", false, "island", "Spoiler\n广告");
        Check(library.Visible([search.Books[0] with { Description = "Tropical ISLAND" }, second.Books[0]])
            .SequenceEqual([second.Books[0]]));
        Check(library.VisibleComments(["ISLAND", "含广告", "Spoilers"]).SequenceEqual(["ISLAND"]));
        library.SetFilters("", false, "", "");
        Check(library.VisibleComments(["广告"]).Single() == "广告");
        Check(SearchScope.SupportsLanguage("ehentai", "风") && !SearchScope.SupportsLanguage("ehentai", "风 language:english"));
        Check(SearchScope.IsLink("https://books.example/007") && !SearchScope.IsLink("007"));
        Check((await Request<ShelfState>(new { op = "state" })).Selected == other);
        await Reject("unsupported", () => Request<OnlineDetails>(new { op = "detail", key = other, id = "007" }));
        search.Append(await Request<OnlinePage>(search.NextRequest("风")));
        Check(search.Books[1].Id == "卷/二" && !search.More);
        var duplicate = search.Books[0] with { Title = "后页的重复书名" };
        var freshBook = duplicate with { Id = "008", Title = "新书" };
        search.Append(new([duplicate, freshBook, freshBook], true, "after"));
        Check(search.Books.Count == 3 && search.Books[0].Title == "风眼" && search.Books[2].Title == "新书");
        search.Append(new([duplicate], true, "after2", 7));
        var retry = JsonSerializer.SerializeToElement(search.NextRequest("风"));
        Check(retry.GetProperty("scriptDigest").GetString() == scripts[key]);
        Check(retry.GetProperty("knownCursors")[1].GetString() == "after2" && retry.GetProperty("lastPage").GetInt32() == 7);
        Check(search.Books.Count == 3 && search.Page == 4 && search.Cursor == "after2" && search.More);
        search.Reset();
        var reset = JsonSerializer.SerializeToElement(search.NextRequest("风"));
        Check(reset.GetProperty("knownCursors").GetArrayLength() == 0 && reset.GetProperty("lastPage").ValueKind == JsonValueKind.Null);
        search.Options = ["reverse"];
        search.Language = "zh";
        search.Append(await Request<OnlinePage>(search.NextRequest("风")));
        Check(search.Page == 1 && search.Books.Single().Title == "风向");
        await Reject("source_error", () => Request<OnlinePage>(new OnlineFeed(key, scripts[key]) { Kind = "search" }.NextRequest("error")));

        var explore = new OnlineFeed(key, scripts[key]) { Kind = "discover", Channel = info.Discover[0].Id };
        explore.Append(await Request<OnlinePage>(explore.NextRequest("")));
        Check(explore.Cursor == "2:+/风" && explore.More);
        explore.Append(await Request<OnlinePage>(explore.NextRequest("")));
        Check(!explore.More && explore.Books[1].Title == "风向");
        var channel = info.Categories[0].Id;
        var config = await Request<BrowseInfo>(new { op = "browseInfo", key, channel });
        var category = new OnlineFeed(key, scripts[key]) { Kind = "category", Channel = channel,
            Options = [config.CategoryFilters[0].Options[1].Id] };
        category.Append(await Request<OnlinePage>(category.NextRequest("")));
        Check(category.Books.Single().Title == "风向");
        var rank = new OnlineFeed(key, scripts[key]) { Kind = "rank", Channel = "day" };
        await Reject("denied", () => Request<OnlinePage>(rank.NextRequest("")));
        await Request<ShelfState>(new { op = "grant", key, value = true });
        rank.Append(await Request<OnlinePage>(rank.NextRequest("")));
        Check(rank.Books.Single().Id == "007");
        var source = (await Request<ShelfState>(new { op = "state" })).Items.Single(item => item.Key == key);
        var day = new DateOnly(2024, 10, 4);
        var first = (HomeFeed.Ranking() with { Limit = 1 }).From(new HomeOrigin(key, source.ScriptDigest, "day", "云帆 · 日榜")).WithGrant(true);
        var sibling = first with { Id = HomeFeed.Ranking().Id };
        var daily = (HomeFeed.Recommendations() with { Limit = 1 })
            .From(new HomeOrigin(key, source.ScriptDigest, info.Discover[0].Id, "云帆 · 编辑推荐")).WithGrant(true);
        var layout = new Placement(1, [.. Library.Modules.Select(s => s.Id), first.Id, sibling.Id, daily.Id], []);
        Check(!first.From(LocalSource.History).Allowed && !first.From(first.Online! with { Channel = "week" }).Allowed);
        Check(!first.Granted && first.Allowed && !first.WithGrant(false).Allowed);
        library.Configure(layout, first, sibling, daily);
        Check(new Library(directory).State.Feeds.SequenceEqual([first, sibling, daily]));
        var ranking = new HomeOnline(library, shelf, first);
        var copy = new HomeOnline(library, shelf, sibling);
        var picks = new HomeOnline(library, shelf, daily);
        var initial = await ranking.Load(day, 0, default);
        Check(initial.Books.Single().Id == "007" && initial.More && ranking.Rotation == null);
        var next = await ranking.Load(day, 0, default, more: true);
        Check(next.Books.Select(book => book.Id).SequenceEqual(["007", "卷/二"]) && !next.More);
        var old = (await copy.Load(day, 0, default)).Books.Single();
        var batch = await picks.Load(day, 0, default);
        Check(batch.CanShuffle && batch.Books.Single().Id != (await picks.Load(day, 1, default)).Books.Single().Id);
        Check(!await picks.CanOpen(batch.Books.Single(), default));
        library.Configure(layout, first.WithGrant(false), sibling, daily);
        Check(!await ranking.CanOpen(initial.Books[0], default) && await copy.CanOpen(old, default));
        await Reject("stale", () => ranking.Load(day, 0, default));
        library.Configure(layout with { HiddenIds = [daily.Id] }, first.WithGrant(false), sibling, daily);
        await Reject("stale", () => picks.Load(day, 0, default));
        var mismatch = first with { Online = first.Online! with { ScriptDigest = new string('0', 64) } };
        library.Configure(layout, mismatch, sibling, daily);
        await Reject("stale", () => new HomeOnline(library, shelf, mismatch).Load(day, 0, default));
        await Request<ShelfState>(new { op = "grant", key, value = false });
        Check(!await copy.CanOpen(old, default));
        await Reject("denied", () => copy.Load(day, 0, default));
        await Reject("denied", () => Request<OnlinePage>(rank.NextRequest("")));

        var detail = await Request<OnlineDetails>(new { op = "detail", key, id = "007" });
        Check(detail is { Author: "林舟", Rating: "4.5", Related.Length: 1, Comments.Length: 1, Thumbnails.Length: 2 });
        Check(detail.Book.Tags[0] == "冒险" && detail.Chapters[1] is { Id: "e/2", Group: "下卷", Title: "归途" });
        Check(detail.TagTarget && detail.TagNamespaces?["冒险"] == "题材");
        var entries = detail.DisplayTags;
        Check(entries.Select(e => e.Label).SequenceEqual(["冒险", "题材 · 海洋", "风格 · 海洋"]));
        var oldDetail = detail with { TagEntries = null };
        Check(oldDetail.DisplayTags.Select(e => e.Label).SequenceEqual(detail.Book.Tags));
        Check(oldDetail.DisplayTags[1].Namespace == "题材");
        var tag = await Request<TagDestination>(detail.TagRequest(entries[0], source.ScriptDigest));
        Check(tag.Kind == "category" && tag.Options.SequenceEqual(["reverse"]));
        var tagged = new OnlineFeed(key, scripts[key]) { Kind = tag.Kind, Channel = tag.Channel, Options = tag.Options };
        tagged.BindFilters(config.CategoryFilters);
        tagged.Append(await Request<OnlinePage>(tagged.NextRequest(tag.Keyword)));
        Check(tagged.Books.Single().Title == "风向");
        Check(await Request<TagDestination>(detail.TagRequest(entries[2], source.ScriptDigest))
            is { Kind: "category", Keyword: "海洋" });
        Check(await Request<TagDestination>(detail.TagRequest(entries[1], source.ScriptDigest))
            is { Kind: "search", Keyword: "海洋" });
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
        Check((await picks.Load(day, 0, default)).Books.Single().Id == "卷/二");
        library.SetFilters("", false, "风向");
        Check((await picks.Load(day, 0, default)).Books.Length == 0);
        library.SetFilters("", false, "");
        library.RevokeObsoleteFeeds(other, null);
        Check(library.Permits(daily, "read"));
        library.RevokeObsoleteFeeds(key, source with { Enabled = false });
        Check(!library.Permits(daily, "read") && !new Library(directory).State.Feeds.Any(feed => feed.Allowed));
        library.Configure(null);
        Console.WriteLine("Home: opt-in source channels, pagination, digest, read filtering and independent revocation passed");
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
        Check(subset.Resolve(installed.Reverse()).Select(i => i.Key).SequenceEqual([key, other]));
        var unavailable = installed.Where(i => i.Key != key).Select(i => i.Key == other ? i with { Enabled = false } : i).ToArray();
        Check(subset.Resolve(unavailable).Length == 0);
        Check(subset.Resolve(installed.Select(i => i.Key == key ? i with { Search = false, Direct = false } : i)).Single().Key == other);
        Check(subset.Resolve(installed.Select(i => i.Key == key ? i with { Search = false, Direct = true } : i)).Length == 2);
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
        var legacy = new OnlineFeed("b2_local", installed.Single(s => s.Key == "b2_local").ScriptDigest) { Kind = "rank", Channel = "day" };
        await Request<ShelfState>(new { op = "grant", key = legacy.Key, value = true });
        await Reject("login_required", () => Request<OnlinePage>(legacy.NextRequest("")));
        await Request<ShelfState>(new { op = "login", key = legacy.Key, username = "fixture", password = "accept" });
        Check((await Request<OnlinePage>(legacy.NextRequest(""))).Comics[0].Title == "风向");
        var rapid = new OnlineFeed("b2_local", installed.Single(s => s.Key == "b2_local").ScriptDigest) { Kind = "search" };
        var pending = Request<OnlinePage>(rapid.NextRequest("cancel"));
        await Task.Delay(150);
        var fresh = Request<OnlinePage>(rapid.NextRequest("风"));
        await Reject("cancelled", () => pending.WaitAsync(TimeSpan.FromSeconds(5)));
        Check((await fresh).Comics[0].Title == "风眼");
        Console.WriteLine("Windows search, discovery, categories, ranking, detail, page images, resume and cancellation passed");
    }

    private static async Task MixedDaily(string root)
    {
        string directory = Path.Combine(root, "多源推荐");
        var library = new Library(directory);
        using var shelf = new SourceShelf(library.SourceRoot, true, RandomNumberGenerator.GetBytes(32));
        Task<T> Request<T>(object request) where T : class => shelf.Browse<T>(request, default);
        async Task<SourceItem> Install(string script)
        {
            var preview = await Request<InstallPreview>(new { op = "prepare", script });
            return (await Request<ShelfState>(new { op = "commit", ticket = preview.Ticket }))
                .Items.Single(item => item.Key == preview.Key);
        }

        string script = File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "SourceFixtures", "browse.js"));
        const string a = "f5_a", b = "f5_b";
        string alternate = script.Replace(a, b).Replace("云帆", "远洋").Replace("风眼", "航线");
        var primary = await Install(script);
        var extra = await Install(alternate);
        var info = await Request<BrowseInfo>(new { op = "browseInfo", key = a, kind = "discover" });
        var origin = new HomeOrigin(a, primary.ScriptDigest, info.Discover[0].Id, "云帆 · 编辑推荐",
            Additional: [new(b, extra.ScriptDigest)]);
        var daily = HomeFeed.Recommendations().From(origin).WithGrant(true);
        var layout = new Placement(1, [.. Library.Modules.Select(s => s.Id), daily.Id], []);
        var day = new DateOnly(2024, 10, 4);
        Check(daily.Valid && !daily.Granted && !HomeFeed.Ranking().From(origin).Valid);
        Check(!(origin with { Additional = [new(a, primary.ScriptDigest)] }).Valid);
        Check(!(origin with { Tags = [new string('猫', 1366)] }).Valid);
        Check(!(origin with { Tags = Enumerable.Range(0, 33).Select(n => n.ToString()).ToArray() }).Valid);
        Check(!(origin with { Additional = Enumerable.Range(0, 64).Select(n => new HomeBinding("k" + n, primary.ScriptDigest)).ToArray() }).Valid);
        library.Configure(layout, daily);
        var restored = new Library(directory).State.Feeds.Single();
        Check(restored.Allowed && library.Permits(restored, "read") && restored.Online!.Additional!.Single().Key == b);
        var session = new HomeOnline(library, shelf, restored);
        var mixed = (await session.Load(day, 0, default)).Books.Where(book => book.Id == "007").ToArray();
        Check(mixed.Length == 2 && mixed.Single(book => book.Key == a).Title == "风眼");
        var other = mixed.Single(book => book.Key == b);
        Check(other.Title == "航线" && session.SourceName(other) == "远洋" && await session.CanOpen(other, default));
        library.Configure(layout, daily.From(origin with { Additional = null }).WithGrant(true));
        Check(!await session.CanOpen(other, default));
        library.Configure(layout, daily);
        var details = await Request<OnlineDetails>(new { op = "detail", key = other.Key, id = other.Id });
        Check(details.Book.Key == b && details.Book.Title == other.Title);

        // The planner may swap provider order while rotating. Two sources
        // with the same book ID should still alternate and open correctly.
        var one = daily with { Limit = 1 };
        library.Configure(layout, one);
        var rotate = new HomeOnline(library, shelf, one);
        var last = (await rotate.Load(day, 0, default)).Books.Single();
        for (int n = 1; n <= 4; n++)
        {
            var next = (await rotate.Load(day, n, default)).Books.Single();
            Check(next.Id == last.Id && next.Key != last.Key);
            Check(!await rotate.CanOpen(last, default) && await rotate.CanOpen(next, default));
            Check(rotate.Rotation!.Previous.Single() == HomeBookKey.From(last));
            rotate = new HomeOnline(library, shelf, one, rotate.Rotation);
            last = (await rotate.Load(day, n, default)).Books.Single();
            Check(last.Same(next) && await rotate.CanOpen(last, default));
        }
        library.SetFilters("", false, last.Title);
        Check(!await rotate.CanOpen(last, default));
        var fallback = await rotate.Load(day, 4, default, refresh: true);
        Check(!fallback.CanShuffle && HomeBookKey.From(fallback.Books.Single()) == rotate.Rotation!.Previous.Single());
        library.SetFilters("", false, "");
        await rotate.Load(day.AddDays(1), 0, default);
        Check(rotate.Rotation!.Previous.Length == 0);

        var filtered = daily.From(origin with { Channel = "", Tags = HomeOrigin.ParseTags(" 海洋，海洋, ") });
        Check(!filtered.Allowed && filtered.Online!.Tags!.SequenceEqual(["海洋"]));
        library.Configure(layout, filtered.WithGrant(true));
        Check(!await session.CanOpen(other, default));
        var tagged = new HomeOnline(library, shelf, filtered.WithGrant(true));
        var hits = (await tagged.Load(day, 0, default)).Books;
        Check(hits.Length == 2 && hits.All(book => book.Id == "007"));
        var hit = hits.Single(book => book.Key == b);
        library.Configure(layout, daily.From(filtered.Online! with { Tags = ["风向"] }).WithGrant(true));
        Check(!await tagged.CanOpen(hit, default));
        library.Configure(layout, filtered.WithGrant(true));
        library.RecordOnline(hits.Single(book => book.Key == a), details.Chapters[0], 0);
        Check(await tagged.CanOpen(hit, default) && (await tagged.Load(day, 0, default)).Books.Single().Key == b);
        await shelf.Collection(new { op = "enqueue", book = hit, chapters = details.Chapters.Take(1) });
        await shelf.Drain(default, _ => { });
        Check((await shelf.Collection(new { op = "library" })).Downloaded(hit));
        Check(!await tagged.CanOpen(hit, default) && (await tagged.Load(day, 0, default)).Books.Length == 0);

        var single = daily.From(origin with { Channel = "", Additional = null, Tags = ["风向"] }).WithGrant(true);
        library.Configure(layout, single);
        var search = new HomeOnline(library, shelf, single);
        Check((await search.Load(day, 0, default)).Books.Single() is { Key: a, Title: "风向" });
        var both = daily.From(origin with { Channel = "", Tags = ["风向"] }).WithGrant(true);
        library.Configure(layout, both);
        session = new HomeOnline(library, shelf, both);
        var visible = await session.Load(day, 1, default);
        Check(visible.Books.Any(book => book.Key == a) && visible.Books.Any(book => book.Key == b));
        await Request<ShelfState>(new { op = "enable", key = b, value = false });
        Check(!await session.CanOpen(visible.Books.First(book => book.Key == a), default));
        await Reject("disabled", () => session.Load(day, 0, default));
        await Request<ShelfState>(new { op = "enable", key = b, value = true });
        visible = await session.Load(day, 1, default, refresh: true);
        var updated = await Install(alternate.Replace("1.0.0", "1.0.1"));
        Check(!await session.CanOpen(visible.Books.First(book => book.Key == a), default));
        await Reject("stale", () => session.Load(day, 0, default));
        library.RevokeObsoleteFeeds(b, updated);
        Check(!new Library(directory).State.Feeds.Single().Allowed);
        Console.WriteLine("Home: mixed discovery, previous batch on return, tag category/search, same-ID read and download filters, secondary script revocation passed");
    }
}
