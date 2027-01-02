using System.Runtime.CompilerServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace ReVenera;

internal static class BackupChecks
{
    private static void Check(bool ok, [CallerArgumentExpression(nameof(ok))] string? description = null)
    {
        if (!ok) throw new InvalidOperationException("Backup check failed: " + description);
    }

    internal static async Task Run(string root)
    {
        string folder = Path.Combine(root, "导出"), target = Path.Combine(root, "恢复");
        var file = Path.Combine(AppContext.BaseDirectory, "chapters.cbz");
        var source = new Library(folder);
        var id = await source.ImportAsync(file, _ => Task.FromResult(false), default);
        var index = source.Index(id, default);
        var page = index.Pages[3];
        source.Record(id, 3, page, opened: true);
        source.Toggle(id);
        source.SavePicture(id, 3, page);
        source.SetLaunch(Section.Favorites);
        source.SetTheme(ColorMode.Dark);
        source.SetLanguage("en-US");
        source.SetMask(true);
        source.SetNetwork(new(false, 30), 4);
        source.SetLayer(null, new(ReaderMode.Scroll, DoubleTap: false));
        source.SetLayer(Library.ReaderKey(id), new(ReaderMode.Spread, ReaderDirection.RightToLeft));
        source.ConfigureUpdates(true, true);
        source.RememberSearch("仅本机可见");
        var key = RandomNumberGenerator.GetBytes(32);
        var old = new Library(target);
        string copy = Path.Combine(root, "改名.cbz");
        File.Copy(file, copy);
        var renamed = await old.ImportAsync(copy, _ => Task.FromResult(false), default);
        old.Record(renamed, 0, index.Pages[0]);
        old.SetLanguage("zh-TW");
        old.Configure(new(1, ["local.shortcuts", "local.recent"], ["local.shortcuts"]));
        string content;
        OnlineDetails detail;
        using (var shelf = new SourceShelf(source.SourceRoot, true, key))
        {
            var script = File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "SourceFixtures", "browse.js"));
            var ticket = await shelf.Run<InstallPreview>(new { op = "prepare", script }, default);
            await shelf.Run<ShelfState>(new { op = "commit", ticket.Ticket }, default);
            detail = await shelf.Run<OnlineDetails>(new { op = "detail", key = ticket.Key, id = "007" }, default);
            source.RecordOnline(detail.Book, detail.Chapters[1], 1, 2);
            await shelf.Collection(new { op = "enqueue", detail.Book, chapters = detail.Chapters[..1] });
            await shelf.Drain(default, _ => { });
            await shelf.SyncLocal(source, default);
            content = await source.Export(shelf, [], default);
            Check(!content.Contains(folder) && !content.Contains("仅本机") && !content.Contains("en-US") &&
                !content.Contains("MaskWhenInactive") && !content.Contains("source.js"));
            var onlyHistory = await source.Export(shelf, ["downloads", "preferences", "favorites"], default);
            var partial = await old.Inspect(shelf, onlyHistory, default);
            Check(partial.Data.Summary is { Local: 1, Online: 1, Favorites: 0, Downloads: 0 });
            Check(partial.Next.Theme == old.State.Theme && partial.Next.Device == old.State.Device);
        }

        using (var shelf = new SourceShelf(old.SourceRoot, false, key))
        {
            var path = Path.Combine(target, "Library.json");
            var original = File.ReadAllBytes(path);
            var plan = await old.Inspect(shelf, content, default);
            Check(plan.Data.Summary is { Local: 1, Online: 1, Favorites: 1, Downloads: 1 });
            Check(plan.Data.Host.Local!.Single().Page == 4 && plan.Data.Host.Online!.Single().Page == 2);
            Check(plan.LocalMap[id] == renamed);
            var bytes = File.ReadAllBytes(old.FileFor(renamed));
            try
            {
                File.WriteAllBytes(old.FileFor(renamed), bytes[..^1]);
                await old.Restore(shelf, plan, default);
                throw new InvalidOperationException("Accepted a copy changed after preview");
            }
            catch (SourceFailure error) when (error.Code == "conflict") { }
            finally { File.WriteAllBytes(old.FileFor(renamed), bytes); }
            var wrongPage = JsonNode.Parse(content)!;
            wrongPage["host"]!["local"]![0]!["page"] = 1;
            var fixedPage = await old.Inspect(shelf, wrongPage.ToJsonString(), default);
            Check(fixedPage.Next.Pages[renamed] == 3);
            wrongPage["host"]!["local"]![0]!["pageKey"] = "removed.png";
            try
            {
                await old.Inspect(shelf, wrongPage.ToJsonString(), default);
                throw new InvalidOperationException("Accepted a missing page key");
            }
            catch (SourceFailure error) when (error.Code == "different_file") { }
            Check(File.ReadAllBytes(path).SequenceEqual(original));
            await shelf.Collection(new { op = "folder", folder = "并发变化" });
            try { await old.Restore(shelf, plan, default); throw new InvalidOperationException("Accepted stale preflight"); }
            catch (SourceFailure error) when (error.Code == "conflict") { }
            Check(File.ReadAllBytes(path).SequenceEqual(original) && old.State.Pages[renamed] == 0);
            plan = await old.Inspect(shelf, content, default);
            try { await old.Restore(shelf, plan, new(true)); throw new InvalidOperationException("Accepted cancellation"); }
            catch (OperationCanceledException) { }
            // Deny the native manifest rename after the Windows file has
            // been replaced. Neither copy may retain the failed import.
            var manifest = Path.Combine(old.SourceRoot, "personal", "library.json");
            File.Move(manifest, manifest + ".saved");
            Directory.CreateDirectory(manifest);
            try
            {
                await old.Restore(shelf, plan, default);
                throw new InvalidOperationException("Accepted inaccessible manifest");
            }
            catch (SourceFailure error) when (error.Code == "storage") { }
            finally
            {
                Directory.Delete(manifest);
                File.Move(manifest + ".saved", manifest);
            }
            Check(File.ReadAllBytes(path).SequenceEqual(original) && !File.Exists(path + ".rollback"));
            Check(new Library(target).State.Pages[renamed] == 0);
            Check((await shelf.Collection(new { op = "library" })).Downloads.Length == 0);
            old.SetLaunch(Section.Local);
            try { await old.Restore(shelf, plan, default); throw new InvalidOperationException("Accepted local edits"); }
            catch (SourceFailure error) when (error.Code == "conflict") { }
            plan = await old.Inspect(shelf, content, default);
            var restored = await old.Restore(shelf, plan, default);
            Check(restored.Downloads.Single() is { Status: "paused", Done: 0 });
            Check(restored.Favorites.Single().Book.Id == renamed && old.Favorites.Single() == renamed);
            Check((await shelf.Run<ShelfState>(new { op = "state" }, default)).Items.Length == 0);
            var reopened = new Library(target);
            Check(reopened.Start == Section.Favorites && reopened.State.Theme == ColorMode.Dark);
            Check(reopened.State is { Language: "zh-TW", UpdateAlerts: false, AutomaticChecks: false, MaskWhenInactive: false });
            Check(reopened.State.Network == new NetworkSettings() && reopened.State.DownloadThreads == 1);
            Check(reopened.State.Layout!.HiddenIds.Single() == "local.shortcuts");
            Check(reopened.Effective(Library.ReaderKey(renamed)) is { Mode: ReaderMode.Spread, Direction: ReaderDirection.RightToLeft });
            Check(reopened.Target(detail, complete: true) is { Kind: ReaderTargetKind.Resumed, Index: 1, Page: 1 });
            var next = reopened.Index(renamed, default);
            Check(next.Resume == 3 && next.Pages[next.Resume] == page && reopened.State.LocalPictures.Single().Key == page.Key);
            Check(Archive.Image(reopened.FileFor(renamed), next.Pages[next.Resume].Key, default)
                .SequenceEqual(Archive.Image(file, page.Key, default)));
            var duplicate = new Library(Path.Combine(root, "重复副本"));
            await duplicate.ImportAsync(copy, _ => Task.FromResult(false), default);
            var second = Path.Combine(root, "第二份.cbz");
            File.Copy(copy, second);
            await duplicate.ImportAsync(second, _ => Task.FromResult(false), default);
            var ambiguous = await duplicate.Inspect(shelf, content, default);
            Check(ambiguous.Missing == 1 && ambiguous.LocalMap.Count == 0 && ambiguous.Next.Pages.Count == 0);
            var unavailable = new Library(Path.Combine(root, "先恢复"));
            using var empty = new SourceShelf(unavailable.SourceRoot, false, key);
            var review = new WebDavReview();
            var remote = new Backup(content, "\"remote-version\"");
            await review.Merge(remote, _ => Task.FromResult<RestorePlan?>(null));
            Check(review.Tag == "");
            var unmatched = await unavailable.Inspect(empty, content, default);
            Check(unmatched.Missing > 0);
            await review.Merge(remote, async _ =>
            {
                await unavailable.Restore(empty, unmatched, default);
                return unmatched;
            });
            Check(review.Tag == "");
            unavailable.SetExclude(["history", "pictures"]);
            var favoriteOnly = await unavailable.Inspect(empty, content, default);
            Check(favoriteOnly.Data.Summary.Local == 0 && favoriteOnly.Data.Summary.Favorites == 1 && favoriteOnly.Missing == 1);
            unavailable.SetExclude([]);
            Check(!unavailable.Books.Any() && !unavailable.History.Any());
            var late = await unavailable.ImportAsync(file, _ => Task.FromResult(false), default);
            Check(unavailable.Index(late, default).Resume == 3 && unavailable.State.LocalPictures.Single().Key == page.Key);
            var ready = await unavailable.Inspect(empty, content, default);
            await review.Merge(remote, async _ =>
            {
                await unavailable.Restore(empty, ready, default);
                return ready;
            });
            Check(review.Tag == remote.Etag);
            try
            {
                await review.Merge(remote, async _ =>
                {
                    await unavailable.Restore(empty, ready, default);
                    return ready;
                });
                throw new InvalidOperationException("Stale restore authorized replacement");
            }
            catch (SourceFailure error) when (error.Code == "conflict") { }
            Check(review.Tag == "");
            await review.Merge(remote, _ =>
            {
                review.Reset();
                return Task.FromResult<RestorePlan?>(ready);
            });
            Check(review.Tag == "");
            try { await old.Inspect(shelf, "{broken}", default); throw new InvalidOperationException("Accepted malformed JSON"); }
            catch (SourceFailure) { }
            try { _ = Backup.Decode([0xC0, 0xC0]); throw new InvalidOperationException("Accepted malformed UTF-8"); }
            catch (InvalidDataException) { }
        }
        var fixture = new Library(Path.Combine(root, "公用书库"));
        using (var shelf = new SourceShelf(fixture.SourceRoot, false, key))
        {
            await fixture.ImportAsync(file, _ => Task.FromResult(false), default);
            var portable = File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "reading.json"));
            // Tabs are valid trailing whitespace. Their JSON transport escapes
            // nearly double the frame without increasing the import allowance.
            var padded = portable + new string('\t', Backup.Maximum - Encoding.UTF8.GetByteCount(portable));
            var limit = await fixture.Inspect(shelf, padded, default);
            Check(limit.Data.Summary is { Local: 1, Online: 1, Favorites: 2 });
            try
            {
                await fixture.Inspect(shelf, padded + " ", default);
                throw new InvalidOperationException("Accepted a backup over 16 MiB");
            }
            catch (SourceFailure error) when (error.Code == "limit") { }
            var plan = await fixture.Inspect(shelf, portable, default);
            var shared = await fixture.Restore(shelf, plan, default);
            Check(shared.Favorites.Length == 2 && shared.Downloads.Single() is { Status: "paused", Chapter.Id: "e/2" });
            Check(fixture.Index(id, default).Resume == 3 && fixture.State.PageKeys[id] == "卷二/第10话/10.png");
            Check(fixture.Effective(Library.ReaderKey(id)).Direction == ReaderDirection.RightToLeft);
            Check(fixture.Target(detail, complete: true) is { Kind: ReaderTargetKind.Resumed, Index: 1, Page: 1 });
            fixture.SetExclude(["favorites", "history", "preferences", "pictures"]);
            plan = await fixture.Inspect(shelf, portable, default);
            Check(plan.Data.Summary is { Local: 0, Online: 0, Favorites: 0, Downloads: 1 });
            Check(plan.Data.OmitsData && plan.Data.Skipped > 0);
            var permission = new WebDavReview();
            async Task Merge(string document)
            {
                await permission.Merge(new Backup(document, "\"v1\""), async content =>
                {
                    var selected = await fixture.Inspect(shelf, content, default);
                    await fixture.Restore(shelf, selected, default);
                    return selected;
                });
            }
            await Merge(portable);
            Check(permission.Tag == ""); // history, folders and settings were skipped
            var smaller = JsonNode.Parse(portable)!;
            smaller["host"] = new JsonObject
            {
                ["preferences"] = new JsonObject { ["theme"] = "", ["start"] = null },
                ["pictures"] = new JsonArray()
            };
            foreach (var keyName in new[] { "folders", "favorites", "order", "insert" }) smaller.AsObject().Remove(keyName);
            await Merge(smaller.ToJsonString());
            Check(permission.Tag == "\"v1\""); // remote contains just the selected download plans
            smaller["insert"] = "first";
            await Merge(smaller.ToJsonString());
            Check(permission.Tag == "");
            smaller.AsObject().Remove("insert");
            smaller["folders"] = new JsonArray("未选择的空文件夹");
            await Merge(smaller.ToJsonString());
            Check(permission.Tag == "");
            fixture.SetExclude(["preferences"]);
            var withOverride = JsonNode.Parse(portable)!;
            withOverride["host"]!.AsObject().Remove("preferences");
            withOverride.AsObject().Remove("insert");
            withOverride.AsObject().Remove("order");
            await Merge(withOverride.ToJsonString());
            Check(permission.Tag == ""); // only a per-book mode would have been lost
            fixture.SetExclude(["downloads"]);
            await Merge(portable);
            Check(permission.Tag == "");
            fixture.SetExclude(["pictures"]);
            var images = JsonNode.Parse(portable)!;
            images["host"]!["pictures"] = images["host"]!["local"]!.DeepClone();
            await Merge(images.ToJsonString());
            Check(permission.Tag == "");
            await Merge(portable);
            Check(permission.Tag == "\"v1\""); // no remote bookmarks or picture copies
            Check(await shelf.Network(new(true, 5)) == new NetworkSettings(true, 5));
            Check(await shelf.Network(new(false, 20)) == new NetworkSettings(false, 20));
            Check((await shelf.Collection(new { op = "library" })).Downloads.Single().Status == "paused");
        }
        if (Environment.GetEnvironmentVariable("REVENERA_TEST_EXCHANGE") is string exchange)
        {
            var fresh = new Library(Path.Combine(root, "跨端往返"));
            var original = await fresh.ImportAsync(file, _ => Task.FromResult(false), default);
            using var shelf = new SourceShelf(fresh.SourceRoot, false, key);
            var input = File.ReadAllText(Path.Combine(exchange, "android.json"));
            var plan = await fresh.Inspect(shelf, input, default);
            var state = await fresh.Restore(shelf, plan, default);
            var resumed = fresh.Index(original, default);
            Check(resumed.Resume == 3 && resumed.Pages[resumed.Resume] == page);
            Check(fresh.Target(detail, complete: true) is { Kind: ReaderTargetKind.Resumed, Index: 1, Page: 1 });
            Check(state.Favorites.Length == 2 && state.Downloads.Single() is { Status: "paused", Chapter.Id: "e/2" });
            var output = await fresh.Export(shelf, [], default);
            using var stream = File.Open(Path.Combine(exchange, "returned.json"), FileMode.CreateNew);
            stream.Write(Encoding.UTF8.GetBytes(output));
        }
        var android = new Library(Path.Combine(root, "来自 Android"));
        using (var shelf = new SourceShelf(android.SourceRoot, false, key))
        {
            var json = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "reading.json")))!;
            var mark = json["host"]!["online"]![0]!;
            mark["chapter"] = Library.Identity("", "e/2");
            mark["android"] = new JsonObject
            {
                ["key"] = "f5_a", ["id"] = "007", ["title"] = "风眼",
                ["eid"] = "e/2", ["ep"] = 2, ["group"] = 2, ["read"] = "1,2"
            };
            var plan = await android.Inspect(shelf, json.ToJsonString(), default);
            await android.Restore(shelf, plan, default);
            var reopened = new Library(Path.Combine(root, "来自 Android"));
            Check(reopened.Target(detail, complete: true) is { Kind: ReaderTargetKind.Resumed, Index: 1, Page: 1 });
            var other = detail.Chapters[1] with { Group = "另一卷" };
            var ambiguous = detail with { Chapters = [.. detail.Chapters, other] };
            Check(reopened.Target(ambiguous, complete: true).Kind == ReaderTargetKind.Missing &&
                reopened.Target(ambiguous, complete: true, selected: ambiguous.Chapters.Length - 1).Page == 0);
        }
        Console.WriteLine("Windows backup: merge, portable bookmarks, chapter bytes, stale revision rollback, device boundaries and late originals passed");
    }
}
