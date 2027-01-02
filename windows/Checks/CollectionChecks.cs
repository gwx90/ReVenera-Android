using System.Runtime.CompilerServices;
using System.Security.Cryptography;

namespace ReVenera;

internal static class CollectionChecks
{
    private static void Check(bool ok, [CallerArgumentExpression(nameof(ok))] string? name = null)
    {
        if (!ok) throw new InvalidOperationException("Collection check failed: " + name);
    }

    internal static async Task Run(string root)
    {
        var directory = Path.Combine(root, "收藏和下载");
        var library = new Library(directory);
        var keyBytes = RandomNumberGenerator.GetBytes(32);
        const string key = "f5_a", id = "007", folder = "航海";
        OnlineBook book;
        OnlineChapter chapter;
        byte[] expected;
        string job;
        var imported = await library.ImportAsync(Path.Combine(AppContext.BaseDirectory, "chapters.cbz"), _ => Task.FromResult(false), default);
        library.Toggle(imported);
        var page = library.Index(imported, default).Pages[3];
        library.SavePicture(imported, 3, page);
        library.SavePicture(imported, 3, page);
        Check(new Library(directory).State.LocalPictures.Single().Key == page.Key);
        using (var shelf = new SourceShelf(library.SourceRoot, true, keyBytes))
        {
            Task<T> Call<T>(object request) where T : class => shelf.Browse<T>(request, default);
            var script = File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "SourceFixtures", "browse.js"));
            var preview = await Call<InstallPreview>(new { op = "prepare", script });
            await Call<ShelfState>(new { op = "commit", ticket = preview.Ticket });
            var detail = await Call<OnlineDetails>(new { op = "detail", key, id });
            book = detail.Book;
            chapter = detail.Chapters[1];
            var state = await shelf.SyncLocal(library, default);
            var local = state.Favorites.Single();
            Check(local.Book is { Key: "@local", Id: "chapters.cbz" });
            await Call<CollectionState>(new { op = "folder", folder });
            // First save an older one-chapter listing. The unchanged fixture
            // now reports an additional chapter to the normal check path.
            await Call<CollectionState>(new { op = "favorite", folder, book, chapters = detail.Chapters[..1] });
            state = await Call<CollectionState>(new { op = "checkUpdates", folder = local.Folder });
            Check(!state.Favorites.Any(f => f.Updated));
            state = await Call<CollectionState>(new { op = "checkUpdates", folder });
            string alert = Library.NotificationId(book);
            Check(state.AlertTarget(alert)?.Same(book) == true &&
                state.AlertTarget(Library.NotificationId(book with { Key = "b2_other" })) == null);
            state = await Call<CollectionState>(new { op = "markRead", folder = local.Folder });
            Check(state.AlertTarget(alert)?.Same(book) == true);
            await Call<CollectionState>(new { op = "order", order = "first" });
            state = await Call<CollectionState>(new { op = "markRead", folder, key, id });
            Check(state.AlertTarget(alert) == null && state.Favorites.First().Book.Local);
            await Call<CollectionState>(new { op = "favorite", folder = local.Folder, from = folder, book, copy = true });
            state = await Call<CollectionState>(new { op = "unfavorite", folder = local.Folder, key, id });
            Check(state.Favorites.Single(f => f.Book.Id == id).Folder == folder);
            await Call<CollectionState>(new { op = "favorite", folder, book = local.Book });
            foreach (var (order, index) in new[] { ("first", 0), ("last", 1), ("keep", 1) })
            {
                await Call<CollectionState>(new { op = "order", order });
                var visit = Guid.NewGuid().ToString("N");
                state = await Call<CollectionState>(new { op = "read", key, id, visit });
                Check(state.Favorites[index].Book.Id == id && state.Favorites.Length == 2);
                var repeated = await Call<CollectionState>(new { op = "read", key, id, visit });
                Check(repeated.Revision == state.Revision);
            }
            state = await Call<CollectionState>(new { op = "reorder", key, id, folder, index = 0 });
            Check(state.Filter(folder, "海洋", 0).Single().Book.Title == "风眼");
            Check(state.Favorites.First().Book.Id == id);
            state = await Call<CollectionState>(new { op = "follow", key, id, enabled = false });
            Check(!state.Favorites.Single(f => f.Book.Key == key).Following);
            await Call<CollectionState>(new { op = "follow", key, id, enabled = true });
            Check((await Call<CollectionState>(new { op = "checkUpdates" })).Failures == 0);
            Check(detail.Remote && (await Call<BrowseInfo>(new { op = "browseInfo", key })).Remote);
            var remote = await Call<RemoteFolders>(new { op = "remoteFolders", key, id });
            Check(remote.CanCreate && remote.CanDelete && remote.CanModify && remote.Folders.Any(f => f.Id == "later"));
            await Call<RemoteChange>(new { op = "remoteCreate", key, name = "临时" });
            remote = await Call<RemoteFolders>(new { op = "remoteFolders", key });
            await Call<RemoteChange>(new { op = "remoteDelete", key, folder = remote.Folders.Single(f => f.Title == "临时").Id });
            await Call<RemoteChange>(new { op = "remoteFavorite", key, id, folder = "later", enabled = true });
            Check((await Call<OnlinePage>(new { op = "remoteList", key, folder = "later", page = 1, cursor = "" }))
                .Comics.Any(c => c.Id == id && c.Key == key));
            var sync = new { op = "syncFolder", key, folder = "later", name = "同步" };
            Check((await Call<CollectionState>(sync)).Added == 1 && (await Call<CollectionState>(sync)).Added == 0);
            try
            {
                await Call<CollectionState>(new { op = "syncFolder", key, folder = "later", name = folder });
                throw new InvalidOperationException("Unlinked folder accepted");
            }
            catch (SourceFailure failure) when (failure.Code == "conflict") { }
            await Call<RemoteChange>(new { op = "remoteFavorite", key, id, folder = "later", enabled = false });
            var exported = await Call<ExportedFolder>(new { op = "exportFolder", folder });
            state = await Call<CollectionState>(new { op = "importFolder", exported.Content });
            Check(state.Imported != folder && state.Favorites.Any(f => f.Folder == state.Imported && f.Book.Id == id && !f.Following));
            library.LinkLocalStars(state, []);
            var unknown = """{"name":"缺失的原件","comics":[{"id":"../private.pdf","sourceKey":"local","name":"未导入"}]}""";
            var detached = await Call<CollectionState>(new { op = "importFolder", content = unknown });
            library.LinkLocalStars(detached, []);
            Check((await shelf.SyncLocal(library, default)).Favorites.Any(f => f.Book.Id == "../private.pdf"));
            Check(!library.Favorites.Contains("../private.pdf"));
            try { _ = library.FileFor("../private.pdf"); throw new InvalidOperationException("Untrusted file ID accepted"); }
            catch (FileNotFoundException) { }
            await Call<CollectionState>(new { op = "unfavorite", key = "@local", id = "../private.pdf", folder = detached.Imported });
            var pending = """{"name":"先导入书单","comics":[{"id":"later.cbz","sourceKey":"local","name":"稍后导入的漫画"}]}""";
            await Call<CollectionState>(new { op = "importFolder", content = pending });
            Check((await shelf.SyncLocal(library, default)).Favorites.Any(f => f.Book.Id == "later.cbz"));
            var original = Path.Combine(root, "later.cbz");
            File.Copy(library.FileFor(imported), original);
            var added = await library.ImportAsync(original, _ => Task.FromResult(false), default);
            var linked = await shelf.SyncLocal(library, default);
            Check(linked.Favorites.Single(f => f.Book.Id == added).Folder == "先导入书单");
            Check(new Library(directory).Favorites.Contains(added));
            library.Remove(added);
            Check((await shelf.SyncLocal(library, default)).Favorites.All(f => f.Book.Id != added) && File.Exists(original));
            library.ConfigureFavorites(folder, true);
            library.SetFollowFolder(folder);
            var restored = new Library(directory);
            Check(state.DefaultFor(restored) == folder && restored.State.FollowFolder == folder && restored.State.ReadFavoriteDirectly);
            var importedFolder = state.Imported;
            var picked = state.Favorites.Where(f => f.Folder == folder).Select(f => new { f.Book.Key, f.Book.Id }).ToArray();
            Check(picked.Length == 2);
            await Call<CollectionState>(new { op = "folder", folder = "临时" });
            state = await Call<CollectionState>(new { op = "transfer", from = folder, folder = "临时", books = picked, copy = true });
            Check(state.Favorites.Count(f => f.Folder == "临时") == 2 && state.Favorites.Count(f => f.Folder == folder) == 2);
            state = await Call<CollectionState>(new { op = "transfer", from = "临时", folder, books = picked, copy = false });
            Check(state.Favorites.All(f => f.Folder != "临时"));
            state = await Call<CollectionState>(new { op = "insert", value = "first" });
            Check(state.Insert == "first");
            await Call<CollectionState>(new { op = "markRead", folder });
            foreach (string duplicate in new[] { importedFolder, "同步" })
                await Call<CollectionState>(new { op = "unfavorite", folder = duplicate, key, id });
            var pages = await Call<OnlinePages>(chapter.Pages(book, offline: false));
            var url = pages.Images[1];
            expected = (await Call<OnlineImage>(new { op = "image", key, url })).Bytes;
            state = await Call<CollectionState>(new { op = "picture", book, chapter, page = 1, url });
            Check(state.Pictures.Single() is { Page: 1, Chapter.Group: "下卷" });
            // No step is sent for the package, so the fixture URL stays inert.
            Check(detail.Archives);
            var packages = await Call<OnlineArchives>(new { op = "archives", key, id });
            Check(packages.Items is [{ Id: "007", Title: "Original", Description: "Four pages" }] &&
                packages.ScriptDigest.Length > 0);
            state = await Call<CollectionState>(packages.Enqueue(book, 0));
            var package = state.Downloads.Single();
            Check(package is { Archive: true, Status: "queued", Bytes: 0, TotalBytes: 0 } &&
                state.QueuedJobs.SequenceEqual([package.Job]));
            state = await Call<CollectionState>(new { op = "pause", package.Job });
            Check(state.QueuedJobs.Length == 0 && state.Downloads.Single() is { Archive: true, Status: "paused" });
            state = await Call<CollectionState>(new { op = "resume", package.Job });
            Check(state.QueuedJobs.SequenceEqual([package.Job]));
            state = await Call<CollectionState>(new { op = "cancelDownload", package.Job });
            Check(state.QueuedJobs.Length == 0 && state.Downloads.Length == 0);

            state = await Call<CollectionState>(new { op = "enqueue", book, chapters = detail.Chapters });
            Check(state.Downloads.Length == 2 && state.Downloads.All(d => !d.Archive));
            var unwanted = state.Downloads[0].Job;
            job = state.Downloads[1].Job;
            state = await Call<CollectionState>(new { op = "prioritize", job });
            Check(state.Downloads[0].Chapter == chapter && state.QueuedJobs.SequenceEqual([job, unwanted]));
            state = await Call<CollectionState>(new { op = "cancelDownload", job = unwanted });
            Check(state.Downloads.Single().Job == job);
            state = await Call<CollectionState>(new { op = "step", job });
            Check(state.Downloads.Single() is { Done: 1, Total: 2, Status: "queued" } && !state.Downloaded(book, chapter));
            state = await Call<CollectionState>(new { op = "pause", job });
            Check(state.Downloads.Single().Status == "paused" && state.QueuedJobs.Length == 0);
        }
        using (var shelf = new SourceShelf(library.SourceRoot, true, keyBytes))
        {
            var state = await shelf.Collection(new { op = "library" });
            Check(state.Downloads.Single() is { Status: "paused", Done: 1 });
            await shelf.Browse<ShelfState>(new { op = "enable", key, value = false }, default);
            await shelf.Collection(new { op = "resume", job });
            await shelf.Drain(default, failed => Check(failed.Downloads.Single() is { Status: "failed", Done: 1 }));
            Check(!(await shelf.Collection(new { op = "library" })).Downloaded(book));
            await shelf.Browse<ShelfState>(new { op = "enable", key, value = true }, default);
            await shelf.Collection(new { op = "resume", job });
            await shelf.Drain(default, _ => { });
            state = await shelf.Collection(new { op = "clearCache" });
            Check(state.CacheBytes == 0 && state.Downloaded(book, chapter) && state.QueuedJobs.Length == 0);
            await shelf.Browse<ShelfState>(new { op = "remove", key }, default);
        }
        using (var shelf = new SourceShelf(library.SourceRoot, false, keyBytes))
        {
            var detail = await shelf.Browse<OnlineDetails>(new { op = "offlineDetail", key, id }, default);
            Check(detail.Chapters.Single() == chapter && detail.Book.Title == book.Title);
            var pages = await shelf.Browse<OnlinePages>(chapter.Pages(book, offline: true), default);
            var image = await shelf.Browse<OnlineImage>(new { op = "image", key, url = pages.Images[1] }, default);
            Check(expected.SequenceEqual(image.Bytes));
            var state = await shelf.Collection(new { op = "picture", detail.Book, chapter, page = 0, url = pages.Images[0] });
            Check(state.Pictures.Length == 2 && state.Pictures.First().Page == 0);
            state = await shelf.Collection(new { op = "cancelDownload", job });
            Check(state.Downloads.Length == 0);
            var independent = await shelf.Browse<OnlineImage>(new { op = "image", key, url = state.Pictures.First().Cover }, default);
            Check(independent.Bytes.Length > 0 && !independent.Bytes.SequenceEqual(expected));
            state = await shelf.Collection(new { op = "removePicture", key, id, chapter, page = 0 });
            var saved = state.Pictures.Single();
            image = await shelf.Browse<OnlineImage>(new { op = "image", key, url = saved.Cover }, default);
            Check(expected.SequenceEqual(image.Bytes));
            Check((await shelf.Collection(new { op = "removePicture", key, id, chapter, page = 1 })).Pictures.Length == 0);
            library.Remove(imported);
            Check(library.State.LocalPictures.Length == 0);
            Check((await shelf.SyncLocal(library, default)).Favorites.Single().Book.Id == id);
        }
        Console.WriteLine("Windows favorites, ordering, remote folders, pictures, archive selection, interrupted download, cache and offline reopen without source passed");
    }
}
