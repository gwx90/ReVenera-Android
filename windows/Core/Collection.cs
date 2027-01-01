namespace ReVenera;

internal sealed record SavedBook(OnlineBook Book, string Folder, bool Updated, string Latest, bool Following);
internal sealed record LocalPicture(string Book, string Key, uint Page, string Label);
internal sealed record SavedPicture(OnlineBook Book, OnlineChapter Chapter, uint Page, string Cover);
internal sealed record DownloadJob(string Job, OnlineBook Book, OnlineChapter Chapter, string Status,
                                    int Done, int Total, string Error, long Bytes);
internal sealed record RemoteFolder(string Id, string Title, bool Selected);
internal sealed record RemoteFolders(RemoteFolder[] Folders, bool Multiple, bool CanCreate, bool CanDelete, bool CanModify, string? AllId = null);
internal sealed record RemoteChange(bool Saved);

internal sealed record CollectionState(string[] Folders, string Order, SavedBook[] Favorites,
    SavedPicture[] Pictures, DownloadJob[] Downloads, long CacheBytes, long Revision, int Failures = 0)
{
    internal const string DefaultFolder = "默认收藏";

    internal static bool Matches(OnlineBook book, string query) =>
        new[] { book.Title, book.Subtitle, book.Key }.Concat(book.Tags)
            .Any(s => s.Contains(query.Trim(), StringComparison.CurrentCultureIgnoreCase));

    internal IEnumerable<SavedBook> Filter(string folder, string query, int sort)
    {
        var items = Favorites.Where(f => (folder == "" || f.Folder == folder) && Matches(f.Book, query));
        return sort switch
        {
            1 => items.OrderBy(f => f.Book.Title, StringComparer.CurrentCultureIgnoreCase),
            2 => items.OrderBy(f => f.Book.Key).ThenBy(f => f.Book.Title, StringComparer.CurrentCultureIgnoreCase),
            3 => items.OrderByDescending(f => f.Updated),
            _ => items
        };
    }

    internal bool Downloaded(OnlineBook book, OnlineChapter? chapter = null) => Downloads.Any(d =>
        d.Status == "complete" && d.Book.Same(book) && (chapter == null || d.Chapter.Same(chapter)));

    internal OnlineBook? AlertTarget(string identity) => Favorites.FirstOrDefault(f => f.Updated && f.Following
        && !f.Book.Local && Library.NotificationId(f.Book) == identity)?.Book;
}

internal sealed partial class Library
{
    internal OnlineBook LocalBook(string book) => new("@local", book, Title(book), "本地漫画", "", [], false);

    internal void SavePicture(string book, uint page, ComicPage? entry)
    {
        _ = FileFor(book);
        var picture = new LocalPicture(book, entry?.Key ?? "", page, entry?.Label ?? "");
        Save(state with { LocalPictures = [picture, .. state.LocalPictures.Where(p =>
            p.Book != book || (entry == null ? page != p.Page : entry.Key != p.Key))] });
    }

    internal void RemovePicture(LocalPicture picture) =>
        Save(state with { LocalPictures = state.LocalPictures.Where(p => p != picture).ToArray() });

    internal void ConfigureUpdates(bool automatic, bool alerts) =>
        Save(state with { AutomaticChecks = automatic, UpdateAlerts = alerts });
}

internal sealed partial class SourceShelf
{
    // Management actions must not queue behind a slow image request. Keep
    // cancellation scoped to this view instead of cancelling the entire source.
    internal Task<CollectionState> Collection(object request, CancellationToken token = default) =>
        Task.Run(() => Request<CollectionState>(request, token, null), token);

    private readonly SemaphoreSlim localSync = new(1);

    // Existing PDF/CBZ favorites are still used by the home module and context
    // menus. Preserve them and add the missing folder membership on upgrade.
    internal async Task<CollectionState> SyncLocal(Library library, CancellationToken token)
    {
        await localSync.WaitAsync(token);
        try
        {
            var state = await Collection(new { op = "library" }, token);
            if (library.ReadOnly) return state;
            var local = library.Favorites.ToHashSet();
            var old = state.Favorites.Where(f => f.Book.Local).ToArray();
            foreach (var item in old.Where(f => !local.Contains(f.Book.Id)))
                state = await Collection(new { op = "unfavorite", item.Book.Key, item.Book.Id, item.Folder }, token);
            foreach (var name in local.Except(old.Select(f => f.Book.Id)))
                state = await Collection(new { op = "favorite", book = library.LocalBook(name),
                    chapters = Array.Empty<OnlineChapter>(), folder = CollectionState.DefaultFolder }, token);
            return state;
        }
        finally { localSync.Release(); }
    }

    // A single window-owned consumer advances exactly one page at a time.
    // Commands and foreground navigation can interrupt between any two pages.
    internal async Task Drain(CancellationToken token, Action<CollectionState> changed)
    {
        var state = await Collection(new { op = "library" }, token);
        while (state.Downloads.FirstOrDefault(d => d.Status == "queued") is { } next)
        {
            token.ThrowIfCancellationRequested();
            try { state = await Collection(new { op = "step", next.Job }, token); }
            catch (SourceFailure)
            {
                // Pause and deletion can win the race with the in-flight step.
                state = await Collection(new { op = "library" }, token);
                if (state.Downloads.Any(d => d.Job == next.Job && d.Status == "queued")) throw;
            }
            changed(state);
        }
    }
}
