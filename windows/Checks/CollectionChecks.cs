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
            state = await Call<CollectionState>(new { op = "checkUpdates" });
            string alert = Library.NotificationId(book);
            Check(state.AlertTarget(alert)?.Same(book) == true &&
                state.AlertTarget(Library.NotificationId(book with { Key = "b2_other" })) == null);
            state = await Call<CollectionState>(new { op = "read", key, id });
            Check(state.AlertTarget(alert) == null);
            await Call<CollectionState>(new { op = "favorite", folder = local.Folder, from = folder, book, copy = true });
            state = await Call<CollectionState>(new { op = "unfavorite", folder = local.Folder, key, id });
            Check(state.Favorites.Single(f => f.Book.Id == id).Folder == folder);
            await Call<CollectionState>(new { op = "favorite", folder, book = local.Book });
            foreach (var (order, index) in new[] { ("first", 0), ("last", 1), ("keep", 1) })
            {
                await Call<CollectionState>(new { op = "order", order });
                state = await Call<CollectionState>(new { op = "read", key, id });
                Check(state.Favorites[index].Book.Id == id && state.Favorites.Length == 2);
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
            await Call<RemoteChange>(new { op = "remoteFavorite", key, id, folder = "later", enabled = false });
            var pages = await Call<OnlinePages>(new { op = "pages", key, id, chapter = chapter.Id, group = chapter.Group });
            var url = pages.Images[1];
            expected = (await Call<OnlineImage>(new { op = "image", key, url })).Bytes;
            state = await Call<CollectionState>(new { op = "picture", book, chapter, page = 1, url });
            Check(state.Pictures.Single() is { Page: 1, Chapter.Group: "下卷" });
            state = await Call<CollectionState>(new { op = "enqueue", book, chapters = new[] { chapter } });
            job = state.Downloads.Single().Job;
            state = await Call<CollectionState>(new { op = "step", job });
            Check(state.Downloads.Single() is { Done: 1, Total: 2, Status: "queued" } && !state.Downloaded(book, chapter));
            state = await Call<CollectionState>(new { op = "pause", job });
            Check(state.Downloads.Single().Status == "paused");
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
            Check(state.CacheBytes == 0 && state.Downloaded(book, chapter));
            await shelf.Browse<ShelfState>(new { op = "remove", key }, default);
        }
        using (var shelf = new SourceShelf(library.SourceRoot, false, keyBytes))
        {
            var detail = await shelf.Browse<OnlineDetails>(new { op = "offlineDetail", key, id }, default);
            Check(detail.Chapters.Single() == chapter && detail.Book.Title == book.Title);
            var pages = await shelf.Browse<OnlinePages>(new { op = "offlinePages", key, id,
                chapter = chapter.Id, group = chapter.Group }, default);
            var image = await shelf.Browse<OnlineImage>(new { op = "image", key, url = pages.Images[1] }, default);
            Check(expected.SequenceEqual(image.Bytes));
            var state = await shelf.Collection(new { op = "cancelDownload", job });
            Check(state.Downloads.Length == 0);
            var saved = state.Pictures.Single();
            image = await shelf.Browse<OnlineImage>(new { op = "image", key, url = saved.Cover }, default);
            Check(expected.SequenceEqual(image.Bytes));
            Check((await shelf.Collection(new { op = "removePicture", key, id, chapter, page = 1 })).Pictures.Length == 0);
            library.Remove(imported);
            Check(library.State.LocalPictures.Length == 0);
            Check((await shelf.SyncLocal(library, default)).Favorites.Single().Book.Id == id);
        }
        Console.WriteLine("Windows favorites, ordering, remote folders, pictures, interrupted download, cache and offline reopen without source passed");
    }
}
