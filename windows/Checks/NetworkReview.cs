using System.Security.Cryptography;

namespace ReVenera;

// Opt-in only. Use a new profile and the built-in public source. Never use, log
// or upload an existing user's credentials, book data, images or search history.
internal static class NetworkReview
{
    internal static async Task Run(Library library, Func<Task<SourceShelf>> open, Action<Section>? read = null)
    {
        const string key = "xkcd", id = "614";
        byte[] expected;
        OnlineDetails detail;
        OnlineChapter chapter;
        using (var shelf = await open())
        {
            await shelf.Network(new(false, 10));
            var plan = await shelf.Run<InstallPreview>(new { op = "prepare", builtin = key }, default);
            var catalog = await shelf.Run<ShelfState>(new { op = "commit", plan.Ticket }, default);
            if (catalog.Items.Single().Key != key) throw new InvalidDataException("Unexpected source");
            var feed = new OnlineFeed(key, catalog.Items.Single().ScriptDigest) { Kind = "search" };
            feed.Append(await shelf.Browse<OnlinePage>(feed.NextRequest(id), default));
            if (feed.Books.Single() is not { Id: id, Details: true }) throw new InvalidDataException("Unexpected search result");
            detail = await shelf.Browse<OnlineDetails>(new { op = "detail", key, id }, default);
            chapter = detail.Chapters.Single();
            expected = await Page(shelf, false, chapter);
            library.RecordOnline(detail.Book, chapter, 0, 1);
            var state = await shelf.Collection(new { op = "favorite", folder = CollectionState.DefaultFolder, detail.Book, detail.Chapters });
            if (!state.Favorites.Single().Book.Same(detail.Book)) throw new InvalidDataException("Wrong favorite");
            await shelf.Collection(new { op = "enqueue", detail.Book, detail.Chapters });
            await shelf.Drain(default, _ => { });
            state = await shelf.Collection(new { op = "clearCache" });
            if (!state.Downloaded(detail.Book, chapter)) throw new SourceFailure(state.Downloads.Single().Error);
        }

        library.SetNetwork(new(true, 10));
        using (var shelf = await open())
        {
            await shelf.Network(library.State.Network);
            try
            {
                await shelf.Browse<OnlineDetails>(new { op = "detail", key, id }, default);
                throw new InvalidDataException("Network request succeeded in offline mode");
            }
            catch (SourceFailure e) when (e.Code is "offline" or "source_error" or "network") { }
            var state = await shelf.Collection(new { op = "library" });
            var offline = await shelf.Browse<OnlineDetails>(new { op = "offlineDetail", key, id }, default);
            if (!state.Downloaded(state.Favorites.Single().Book, chapter) || offline.Chapters.Single() != chapter ||
                !(await Page(shelf, true, chapter)).SequenceEqual(expected))
                throw new InvalidDataException("Wrong offline content");
        }
        Console.WriteLine("PASS xkcd 614 search, details, page, favorite, download, cache clear, reopen and offline byte comparison");
        read?.Invoke(Section.Favorites);
        read?.Invoke(Section.Local);
        using (var shelf = await open())
        {
            await shelf.Network(new(false, 10));
            var online = await shelf.Browse<OnlineDetails>(new { op = "detail", key, id }, default);
            var reopened = new Library(Path.GetDirectoryName(library.SourceRoot)!);
            if (reopened.Target(online, complete: true) is not { Kind: ReaderTargetKind.Resumed, Index: 0, Page: 0 } ||
                !(await Page(shelf, false, chapter)).SequenceEqual(expected))
                throw new InvalidDataException("Reconnected with incorrect progress or content");
        }
        Console.WriteLine("PASS reconnected, same xkcd issue and page hash " + Convert.ToHexString(SHA256.HashData(expected)));

        static async Task<byte[]> Page(SourceShelf shelf, bool offline, OnlineChapter chapter)
        {
            var pages = await shelf.Browse<OnlinePages>(new { op = offline ? "offlinePages" : "pages", key, id,
                chapter = chapter.Id, group = chapter.Group }, default);
            return (await shelf.Browse<OnlineImage>(new { op = "image", key, url = pages.Images.Single() }, default)).Bytes;
        }
    }
}
