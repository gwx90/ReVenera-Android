using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ReVenera;

// The JSON contract uses one-based page numbers. Unknown page counts are zero.
internal sealed record PortablePage(string Id, uint Page, string Digest = "", string Title = "", uint Total = 0,
    string PageKey = "", string Group = "", string Chapter = "", string Mode = "");
internal sealed record PortableSettings(string? Start, string? Theme, string? Mode);
internal sealed record PortableOnline(string Book, string Chapter, uint Page, uint Total = 0, HistoryTitle? Android = null);
internal sealed record HostData(PortablePage[]? Local, PortableOnline[]? Online, PortableSettings? Preferences, PortablePage[]? Pictures);
internal sealed record BackupCounts(int Local, int Online, int Folders, int Favorites, int Downloads, int Pictures = 0);
internal sealed record Inspection(HostData Host, long Revision, BackupCounts Summary, string[]? LocalFavorites,
    bool OmitsData, Dictionary<string, string>? FileHints = null, int Skipped = 0, int AndroidOnly = 0);
internal sealed record RestorePlan(Inspection Data, string Content, Preferences Before, Preferences Next,
    Dictionary<string, string> LocalMap, int Missing, string[] Exclude, bool OmitsData)
{
    public Dictionary<string, string> Fingerprints { get; init; } = [];
}
internal sealed record Backup(string Content, string Etag = "")
{
    internal const int Maximum = 16 << 20;

    internal static string Decode(byte[] data)
    {
        if (data.Length is 0 or > Maximum) throw new SourceFailure("limit");
        try { return new UTF8Encoding(false, true).GetString(data).TrimStart('\uFEFF'); }
        catch (DecoderFallbackException) { throw new InvalidDataException("请使用 UTF-8 编码的 ReVenera 书库文件。"); }
    }
}

// The core only returns strong ETags. Keep a version in one live form,
// and only after committing the exact document that supplied this version.
internal sealed class WebDavReview
{
    internal string Tag { get; private set; } = "";
    internal int Generation { get; private set; }

    internal void Reset()
    {
        Generation++;
        Tag = "";
    }

    internal async Task Merge(Backup remote, Func<string, Task<RestorePlan?>> apply)
    {
        Reset();
        int generation = Generation;
        var merged = await apply(remote.Content);
        if (generation == Generation && merged is { Missing: 0, OmitsData: false } && merged.Content == remote.Content)
            Tag = remote.Etag;
    }
}

internal partial record Preferences
{
    public PortablePage[] Pending { get; init; } = [];
    public PortablePage[] PendingImages { get; init; } = [];
}

internal sealed partial class Library
{
    private static readonly Dictionary<Section, string> Starts = new()
    {
        [Section.Home] = "home", [Section.Favorites] = "favorites", [Section.Explore] = "explore",
        [Section.Categories] = "categories", [Section.Updates] = "follow", [Section.Local] = "library",
        [Section.History] = "history"
    };

    private static async Task<string> Digest(string path, CancellationToken token)
    {
        if (File.GetAttributes(path).HasFlag(FileAttributes.ReparsePoint))
            throw new IOException("无法使用指向其他文件的书库副本。");
        await using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 65536,
            FileOptions.Asynchronous | FileOptions.SequentialScan);
        return Convert.ToHexStringLower(await SHA256.HashDataAsync(stream, token));
    }

    private static bool PortableHash(string hash) => hash is { Length: 64 } && hash.All(char.IsAsciiHexDigitLower);

    internal async Task<string> Export(SourceShelf shelf, string[] exclude, CancellationToken token)
    {
        var snapshot = state;
        bool history = !exclude.Contains("history"), pictures = !exclude.Contains("pictures"), prefs = !exclude.Contains("preferences");
        var local = new List<PortablePage>();
        var bookmarks = new List<PortablePage>();
        var digests = new Dictionary<string, string>();
        var known = Books.ToHashSet();
        async Task<string> Fingerprint(string name)
        {
            if (digests.TryGetValue(name, out var digest)) return digest;
            return digests[name] = await Digest(FileFor(name), token);
        }
        if (history)
        {
            foreach (string name in snapshot.History.Where(known.Contains))
            {
                if (!snapshot.Pages.TryGetValue(name, out var number)) continue;
                string mode = "";
                if (prefs && snapshot.PerBook.TryGetValue(ReaderKey(name), out var layer) &&
                    (layer.Mode != null || layer.Direction != null))
                {
                    // Device preferences do not travel with a portable book.
                    var portable = layer.Over(snapshot.Global);
                    mode = WriteMode(portable.Mode!.Value, portable.Direction!.Value);
                }
                local.Add(new(name, Reading.Number(number), await Fingerprint(name), Title(name),
                    PageKey: snapshot.PageKeys.GetValueOrDefault(name, ""), Mode: mode));
            }
            var present = local.Select(p => p.Id).ToHashSet();
            local.AddRange(snapshot.Pending.Where(p => !present.Contains(p.Id))
                .Select(p => prefs ? p : p with { Mode = "" }));
        }
        if (pictures)
        {
            foreach (var p in snapshot.LocalPictures.Where(p => known.Contains(p.Book)))
                bookmarks.Add(new(p.Book, Reading.Number(p.Page), await Fingerprint(p.Book), Title(p.Book), PageKey: p.Key));
            bookmarks.AddRange(snapshot.PendingImages);
        }
        if (history && snapshot.OnlineMarks.Any(m => !PortableHash(m.Book) || !PortableHash(m.Chapter)))
            throw new SourceFailure("legacy_history");
        var online = history ? snapshot.OnlineMarks
            .Select(m => new { m.Book, m.Chapter, Page = Reading.Number(m.Page), m.Total }).ToArray() : [];
        var settings = new Dictionary<string, string>();
        if (prefs)
        {
            settings["mode"] = WriteMode(snapshot.Mode, snapshot.Direction);
            settings["theme"] = snapshot.Theme.ToString().ToLowerInvariant();
            if (snapshot.Launch is { } start && Starts.TryGetValue(start, out var value)) settings["start"] = value;
        }
        if (state != snapshot) throw new SourceFailure("conflict");
        var host = new { local, online, pictures = bookmarks, preferences = settings };
        return (await shelf.Run<Backup>(new { op = "backupExport", host, exclude }, token, null)).Content;
    }

    private sealed record CopyEntry(string Id, string Digest);
    private sealed record CopyPlan(int[] Fingerprint, int[] Targets);

    // Never pass a name from the document to a file API. The core asks for
    // fingerprints by index, and selects only from our authorized copies.
    private async Task<(Dictionary<string, string> Names, Dictionary<string, string> Fingerprints)> Match(
        PortablePage[] rows, string[] favorites, Dictionary<string, string>? hints, CancellationToken token)
    {
        var names = new Dictionary<string, string>();
        var fingerprints = new Dictionary<string, string>();
        var entries = rows.Select(r => new CopyEntry(r.Id, r.Digest ?? ""))
            .Concat(favorites.Select(id => new CopyEntry(id, "")))
            .Concat((hints ?? []).Select(p => new CopyEntry(p.Key, p.Value))).ToArray();
        if (entries.Length == 0) return (names, fingerprints);
        var known = Books;
        var copies = await Task.Run(() => known.Where(name => File.Exists(Path.Combine(folder, name)))
            .Select(name => new CopyEntry(name, "")).ToArray(), token);
        while (true)
        {
            var plan = await Task.Run(() => SharedRules.Call<CopyPlan>(new { op = "backupCopies", entries, copies },
                maximum: 2 << 20), token);
            if (plan.Fingerprint.Length == 0)
            {
                for (int i = 0; i < entries.Length; i++)
                {
                    if (plan.Targets[i] < 0) continue;
                    var target = copies[plan.Targets[i]];
                    names[entries[i].Id] = target.Id;
                    fingerprints[target.Id] = target.Digest;
                }
                return (names, fingerprints);
            }
            foreach (int index in plan.Fingerprint)
            {
                var copy = copies[index];
                copies[index] = copy with { Digest = await Digest(FileFor(copy.Id), token) };
            }
        }
    }

    private async Task ResolvePages(PortablePage[] local, PortablePage[] pictures,
        Dictionary<string, string> matches, CancellationToken token)
    {
        var groups = new[] { local, pictures }.SelectMany(rows => rows.Select((row, i) => (rows, i, row)))
            .Where(point => matches.ContainsKey(point.row.Id)).GroupBy(point => matches[point.row.Id]);
        foreach (var group in groups)
        {
            var path = FileFor(group.Key);
            await Task.Run(() =>
            {
                ComicPage[] pages = IsPdf(path) ? [] : Archive.Index(path, false, "", 0, token).Pages;
                int total = pages.Length > 0 ? pages.Length : pdfPageCount?.Invoke(path, token) ??
                    throw new InvalidDataException("无法读取 PDF 页数。");
                var indices = SharedRules.Call<int[]>(new
                {
                    op = "backupPages", keys = pages.Select(p => p.Key), total,
                    entries = group.Select(p => new { key = p.row.PageKey ?? "", p.row.Page })
                }, maximum: 2 << 20);
                int n = 0;
                foreach (var (rows, i, row) in group)
                {
                    int index = indices[n++];
                    if (index < 0) throw new SourceFailure("different_file");
                    var page = pages.Length == 0 ? null : pages[index];
                    rows[i] = row with { Page = (uint)index + 1, Total = (uint)total, PageKey = page?.Key ?? "",
                        Chapter = page?.Chapter ?? "", Group = page?.Group ?? "" };
                }
            }, token);
        }
    }

    private static Preferences MergePages(Preferences before, PortablePage[] local, PortablePage[] pictures,
        Dictionary<string, string> matches, long stamp)
    {
        var pages = new Dictionary<string, uint>(before.Pages);
        var keys = new Dictionary<string, string>(before.PageKeys);
        var labels = new Dictionary<string, string>(before.Chapters);
        var titles = new Dictionary<string, string>(before.Titles);
        var layers = new Dictionary<string, ReaderLayer>(before.PerBook);
        var order = new List<string>();
        var times = new Dictionary<string, long>(before.LocalOrder);
        var restored = new List<LocalPicture>();
        foreach (var row in local)
        {
            if (!matches.TryGetValue(row.Id, out var name)) continue;
            pages[name] = Reading.Index(row.Page);
            keys[name] = row.PageKey ?? "";
            labels[name] = string.Join(" · ", new[] { row.Group, row.Chapter }.Where(s => !string.IsNullOrWhiteSpace(s)));
            if (row.Title is { Length: > 0 and <= 120 } && !row.Title.Any(char.IsControl)) titles[name] = row.Title;
            if (!string.IsNullOrEmpty(row.Mode))
            {
                var (mode, direction) = ReadMode(row.Mode);
                string key = ReaderKey(name);
                layers[key] = layers.GetValueOrDefault(key, new()) with { Mode = mode, Direction = direction };
            }
            times[name] = stamp;
            order.Add(name);
        }
        foreach (var row in pictures)
            if (matches.TryGetValue(row.Id, out var name))
                restored.Add(new(name, row.PageKey ?? "", Reading.Index(row.Page), string.Join(" · ",
                    new[] { row.Group, row.Chapter }.Where(s => !string.IsNullOrWhiteSpace(s)))));
        return before with
        {
            LocalOrder = times, History = LocalHistory(order.Concat(before.History), times), Titles = titles, PerBook = layers,
            Pages = pages, PageKeys = keys, Chapters = labels,
            LocalPictures = [.. restored.Concat(before.LocalPictures).DistinctBy(p => p.Identity)],
            Pending = [.. local.Concat(before.Pending).Where(p => !matches.ContainsKey(p.Id)).DistinctBy(p => p.Id)],
            PendingImages = [.. pictures.Concat(before.PendingImages).Where(p => !matches.ContainsKey(p.Id))
                .DistinctBy(p => Reading.BookmarkKey(p.Id, p.PageKey ?? "", Reading.Index(p.Page)))]
        };
    }

    private async Task LinkPending(string name, CancellationToken token)
    {
        if (ReadOnly || state.Pending.Length + state.PendingImages.Length == 0) return;
        var before = state;
        var (matches, _) = await Match([.. before.Pending, .. before.PendingImages], [], null, token);
        var map = matches.Where(pair => pair.Value == name).ToDictionary();
        if (map.Count == 0) return;
        var local = before.Pending.Where(p => map.ContainsKey(p.Id)).ToArray();
        var pictures = before.PendingImages.Where(p => map.ContainsKey(p.Id)).ToArray();
        await ResolvePages(local, pictures, map, token);
        if (ReferenceEquals(state, before)) Save(MergePages(before, local, pictures, map, DateTime.UtcNow.Ticks));
    }

    internal async Task<RestorePlan> Inspect(SourceShelf shelf, string content, CancellationToken token)
    {
        if (ReadOnly) throw new SourceFailure("storage");
        if (Encoding.UTF8.GetByteCount(content) is 0 or > Backup.Maximum) throw new SourceFailure("limit");
        var before = state;
        var exclude = before.Exclude;
        var data = await shelf.Run<Inspection>(new { op = "backupInspect", content, exclude }, token, null);
        var host = data.Host;
        var local = host.Local?.ToArray() ?? [];
        var pictures = host.Pictures?.ToArray() ?? [];
        var all = local.Concat(pictures).ToArray();
        var favorites = data.LocalFavorites ?? [];
        var (map, fingerprints) = await Match(all, favorites, data.FileHints, token);
        await ResolvePages(local, pictures, map, token);
        var missing = all.Select(p => p.Id).Union(favorites).Count(id => !map.ContainsKey(id));
        // v1 carries separate ordered lists without a shared clock.
        long stamp = DateTime.UtcNow.Ticks;
        var next = MergePages(before, local, pictures, map, stamp);
        var online = (host.Online ?? []).Select(m =>
            new OnlineMark(m.Book, m.Chapter, Reading.Index(m.Page), m.Total, stamp)).ToArray();
        var titles = new Dictionary<string, HistoryTitle>(before.OnlineTitles);
        foreach (var entry in host.Online ?? [])
            if (entry.Android is { } hint) RememberTitle(titles, entry.Book, hint);
        var restored = favorites.Where(map.ContainsKey).Select(id => map[id]).Distinct().ToArray();
        next = next with
        {
            Favorites = [.. before.Favorites.Concat(restored).Distinct()],
            RemovedStars = [.. before.RemovedStars.Except(restored)],
            OnlineTitles = titles, OnlineMarks = MergeOnline(before.OnlineMarks, online)
        };
        if (host.Preferences is { } settings)
        {
            if (!string.IsNullOrEmpty(settings.Theme))
                next = next with { Theme = Enum.Parse<ColorMode>(settings.Theme, true) };
            if (!string.IsNullOrEmpty(settings.Start))
                next = next with { Launch = Starts.Single(e => e.Value == settings.Start).Key };
            if (!string.IsNullOrEmpty(settings.Mode))
            {
                var (mode, direction) = ReadMode(settings.Mode);
                next = next with { Mode = mode, Direction = direction };
            }
        }
        if (!next.ValidOptions || !Enum.IsDefined(next.Theme)) throw new SourceFailure("invalid_arguments");
        if (before != state) throw new SourceFailure("conflict");
        return new(data, content, before, next, map, missing, exclude, data.OmitsData) { Fingerprints = fingerprints };
    }

    private bool restoring;
    internal bool Restoring => restoring;
    internal async Task<CollectionState> Restore(SourceShelf shelf, RestorePlan plan, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (restoring || !ReferenceEquals(state, plan.Before)) throw new SourceFailure("conflict");
        // Keep the previous file on the same volume. File.Replace leaves a
        // rollback copy even when the following native call runs out of space.
        var prior = metadata + ".rollback";
        var temp = metadata + "." + Guid.NewGuid().ToString("N");
        bool existed = File.Exists(metadata);
        restoring = true;
        try
        {
            foreach (var (name, expected) in plan.Fingerprints)
                if (!Books.Contains(name) || await Digest(FileFor(name), token) != expected)
                    throw new SourceFailure("conflict");
            await File.WriteAllBytesAsync(temp, JsonSerializer.SerializeToUtf8Bytes(plan.Next), token);
            token.ThrowIfCancellationRequested();
            if (existed) File.Replace(temp, metadata, prior);
            else File.Move(temp, metadata);
            try
            {
                // Once the host file is in place cancellation must not mask a
                // successful native commit. The core checks the reviewed revision.
                var result = await shelf.Collection(new { op = "backupApply", plan.Content, plan.Data.Revision,
                    plan.LocalMap, plan.Exclude });
                state = plan.Next;
                try { if (existed) File.Delete(prior); }
                catch (Exception e) when (e is UnauthorizedAccessException or IOException) { }
                return result;
            }
            catch
            {
                if (existed) File.Move(prior, metadata, true);
                else File.Delete(metadata);
                throw;
            }
        }
        finally
        {
            restoring = false;
            try { File.Delete(temp); }
            catch (Exception e) when (e is UnauthorizedAccessException or IOException) { }
        }
    }
}
