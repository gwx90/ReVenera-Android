namespace ReVenera;

internal sealed record SavedBook(OnlineBook Book, string Folder, bool Updated, string Latest, bool Following);
internal sealed record LocalPicture(string Book, string Key, uint Page, string Label)
{
    internal string Identity => Reading.BookmarkKey(Book, Key, Page);
}
internal sealed record SavedPicture(OnlineBook Book, OnlineChapter Chapter, uint Page, string Cover);
internal sealed record DownloadJob(string Job, OnlineBook Book, OnlineChapter Chapter, string Status,
                                    int Done, int Total, string Error, long Bytes, bool Archive = false, long TotalBytes = 0);
internal sealed record RemoteFolder(string Id, string Title, bool Selected);
internal sealed record RemoteFolders(RemoteFolder[] Folders, bool Multiple, bool CanCreate, bool CanDelete, bool CanModify, string? AllId = null);
internal sealed record RemoteChange(bool Saved);
internal sealed record ExportedFolder(string Content);

internal sealed record CollectionState(string[] Folders, string Order, SavedBook[] Favorites,
    SavedPicture[] Pictures, DownloadJob[] Downloads, long CacheBytes, long Revision, string[] QueuedJobs, int Failures = 0,
    string Insert = "last", string Imported = "", int Added = 0)
{
    internal const string DefaultFolder = "默认收藏";

    internal string DefaultFor(Library library) => Folders.Contains(library.State.DefaultFavoriteFolder)
        ? library.State.DefaultFavoriteFolder : DefaultFolder;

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
        var identity = picture.Identity;
        Save(state with { LocalPictures = [picture, .. state.LocalPictures.Where(p =>
            p.Book != book || p.Identity != identity)] });
    }

    internal void RemovePicture(LocalPicture picture) =>
        Save(state with { LocalPictures = state.LocalPictures.Where(p => p != picture).ToArray() });

    internal void LinkLocalStars(CollectionState result, string[] resolved)
    {
        // A folder file may arrive before its original comic. Preserve unknown
        // IDs as metadata. Only exact IDs of actual imports can open a file.
        var pending = state.RemovedStars.Except(resolved).ToArray();
        var local = result.Favorites.Where(f => f.Book.Local).Select(f => f.Book.Id)
            .Intersect(Books).Except(state.Favorites).Except(pending).ToArray();
        if (local.Length > 0 || pending.Length != state.RemovedStars.Length)
            Save(state with { Favorites = [.. state.Favorites, .. local], RemovedStars = pending });
    }

    internal void ConfigureFavorites(string folder, bool direct) =>
        Save(state with { DefaultFavoriteFolder = folder, ReadFavoriteDirectly = direct });

    internal void SetFollowFolder(string folder) => Save(state with { FollowFolder = folder });

    internal void FolderChanged(string folder, string name)
    {
        if (ReadOnly || (state.DefaultFavoriteFolder != folder && state.FollowFolder != folder)) return;
        Save(state with
        {
            DefaultFavoriteFolder = state.DefaultFavoriteFolder == folder
                ? (name.Length == 0 ? CollectionState.DefaultFolder : name) : state.DefaultFavoriteFolder,
            FollowFolder = state.FollowFolder == folder ? name : state.FollowFolder
        });
    }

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
            // Only an explicit unstar or removal is a deletion. Missing files
            // and temporarily inaccessible storage must preserve memberships.
            var removed = library.State.RemovedStars;
            foreach (string id in removed)
                state = await Collection(new { op = "unfavorite", key = "@local", id, folder = "" }, token);
            library.LinkLocalStars(state, removed);
            var old = state.Favorites.Where(f => f.Book.Local).Select(f => f.Book.Id);
            foreach (var name in library.Favorites.Except(old))
                state = await Collection(new { op = "favorite", book = library.LocalBook(name),
                    chapters = Array.Empty<OnlineChapter>(), folder = state.DefaultFor(library) }, token);
            return state;
        }
        finally { localSync.Release(); }
    }

    // Rust chooses the next eligible IDs. The window limits concurrency
    // and forwards every resulting snapshot to the visible Downloads page.
    internal async Task Drain(CancellationToken token, Action<CollectionState> changed,
                              Func<int>? concurrency = null, Func<bool>? offline = null)
    {
        var state = await Collection(new { op = "library" }, token);
        while (offline?.Invoke() != true)
        {
            token.ThrowIfCancellationRequested();
            var queued = state.QueuedJobs.Take(Math.Clamp(concurrency?.Invoke() ?? 1, 1, 4)).ToArray();
            if (queued.Length == 0) return;

            async Task Advance(string job)
            {
                CollectionState result;
                try { result = await Collection(new { op = "step", job }, token); }
                catch (SourceFailure)
                {
                    // Pause and deletion can win the race with the in-flight step.
                    result = await Collection(new { op = "library" }, token);
                    if (result.QueuedJobs.Contains(job)) throw;
                }
                changed(result);
            }

            await Task.WhenAll(queued.Select(Advance));
            state = await Collection(new { op = "library" }, token);
        }
    }
}
