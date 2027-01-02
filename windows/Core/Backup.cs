using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ReVenera;

// The JSON contract uses one-based page numbers. Unknown page counts are zero.
internal sealed record PortablePage(string Id, uint Page, string Digest = "", string Title = "", uint Total = 0,
    string PageKey = "", string Group = "", string Chapter = "", string Mode = "");
internal sealed record PortableSettings(string? Start, string? Theme, string? Mode);
internal sealed record HostData(PortablePage[]? Local, OnlineMark[]? Online, PortableSettings? Preferences, PortablePage[]? Pictures);
internal sealed record BackupCounts(int Local, int Online, int Folders, int Favorites, int Downloads, int Pictures = 0);
internal sealed record Inspection(HostData Host, long Revision, BackupCounts Summary, string[]? LocalFavorites);
internal sealed record RestorePlan(Inspection Data, string Content, Preferences Before, Preferences Next,
    Dictionary<string, string> LocalMap, int Missing, string[] Exclude, bool OmitsData);
internal sealed record Backup(string Content, string Etag = "")
{
    internal const int Maximum = 16 << 20;

    // Inspect the original remote document. The filtered preview alone cannot
    // distinguish an empty category from one deliberately left out.
    internal static bool Omits(string content, string[] exclude)
    {
        using var document = JsonDocument.Parse(content);
        var root = document.RootElement;
        var host = root.GetProperty("host");
        static bool Has(JsonElement parent, string name)
        {
            if (!parent.TryGetProperty(name, out var value)) return false;
            return value.ValueKind switch
            {
                JsonValueKind.Array => value.GetArrayLength() > 0,
                JsonValueKind.Object => value.EnumerateObject().Any(field => Has(value, field.Name)),
                JsonValueKind.String => !string.IsNullOrEmpty(value.GetString()),
                JsonValueKind.Null => false,
                _ => true
            };
        }
        bool Modes(string name) => host.TryGetProperty(name, out var rows) && rows.ValueKind == JsonValueKind.Array &&
            rows.EnumerateArray().Any(row => Has(row, "mode"));
        return exclude.Any(category => category switch
        {
            "history" => Has(host, "local") || Has(host, "online"),
            "favorites" => Has(root, "folders") || Has(root, "favorites"),
            "pictures" => Has(root, "pictures") || Has(host, "pictures"),
            "downloads" => Has(root, "downloads"),
            "preferences" => Has(root, "order") || Has(root, "insert") || Has(host, "preferences") ||
                Modes("local") || Modes("pictures"),
            _ => true
        });
    }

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
        var online = history ? snapshot.OnlineMarks.Where(m => PortableHash(m.Book) && PortableHash(m.Chapter))
            .Select(m => m with { Page = Reading.Number(m.Page) }).ToArray() : [];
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

    // A name from a file is never passed to Path.Combine. Build the list of
    // eligible paths from this installation's book index, then compare bytes.
    private async Task<Dictionary<string, string>> Match(PortablePage[] entries, CancellationToken token)
    {
        var result = new Dictionary<string, string>();
        var byDigest = new Dictionary<string, List<string>>();
        var known = Books.ToHashSet();
        var wanted = entries.Where(p => !string.IsNullOrEmpty(p.Digest)).Select(p => p.Digest).ToHashSet();
        if (wanted.Count != 0)
        {
            foreach (var name in known)
            {
                string digest;
                try { digest = await Digest(FileFor(name), token); }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException) { continue; }
                if (!wanted.Contains(digest)) continue;
                if (!byDigest.TryGetValue(digest, out var matches)) byDigest[digest] = matches = [];
                matches.Add(name);
            }
        }
        foreach (var row in entries)
        {
            if (string.IsNullOrEmpty(row.Digest))
            {
                if (known.Contains(row.Id)) result[row.Id] = row.Id;
                continue;
            }
            if (!byDigest.TryGetValue(row.Digest, out var matches)) continue;
            if (matches.Contains(row.Id)) result[row.Id] = row.Id;
            else if (matches.Count == 1) result[row.Id] = matches[0];
        }
        return result;
    }

    private static Preferences MergePages(Preferences before, PortablePage[] local, PortablePage[] pictures,
        Dictionary<string, string> matches)
    {
        var pages = new Dictionary<string, uint>(before.Pages);
        var keys = new Dictionary<string, string>(before.PageKeys);
        var labels = new Dictionary<string, string>(before.Chapters);
        var titles = new Dictionary<string, string>(before.Titles);
        var layers = new Dictionary<string, ReaderLayer>(before.PerBook);
        var order = new List<string>();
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
            order.Add(name);
        }
        foreach (var row in pictures)
            if (matches.TryGetValue(row.Id, out var name))
                restored.Add(new(name, row.PageKey ?? "", Reading.Index(row.Page), string.Join(" · ",
                    new[] { row.Group, row.Chapter }.Where(s => !string.IsNullOrWhiteSpace(s)))));
        return before with
        {
            History = [.. order.Concat(before.History).Distinct()], Titles = titles, PerBook = layers,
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
        string digest = await Digest(FileFor(name), token);
        bool Eligible(PortablePage p) => string.IsNullOrEmpty(p.Digest) ? p.Id == name : p.Digest == digest;
        var local = state.Pending.Where(Eligible).ToArray();
        var pictures = state.PendingImages.Where(Eligible).ToArray();
        if (local.Length + pictures.Length == 0) return;
        var map = local.Concat(pictures).Select(p => p.Id).Distinct().ToDictionary(id => id, _ => name);
        Save(MergePages(state, local, pictures, map));
    }

    internal async Task<RestorePlan> Inspect(SourceShelf shelf, string content, CancellationToken token)
    {
        if (ReadOnly) throw new SourceFailure("storage");
        if (Encoding.UTF8.GetByteCount(content) is 0 or > Backup.Maximum) throw new SourceFailure("limit");
        var before = state;
        var exclude = before.Exclude;
        var data = await shelf.Run<Inspection>(new { op = "backupInspect", content, exclude }, token, null);
        var host = data.Host;
        var local = host.Local ?? [];
        var pictures = host.Pictures ?? [];
        var all = local.Concat(pictures).ToArray();
        var map = await Match(all, token);
        var favorites = data.LocalFavorites ?? [];
        var indexed = all.Select(p => p.Id).ToHashSet();
        var known = Books.ToHashSet();
        // A favorites-only file has no fingerprints. Prefer identity only
        // when there was no position or picture with a mismatched digest.
        bool Available(string id) => map.ContainsKey(id) || !indexed.Contains(id) && known.Contains(id);
        var missing = indexed.Union(favorites).Count(id => !Available(id));
        var next = MergePages(before, local, pictures, map);
        var online = (host.Online ?? []).Select(m => m with { Page = Reading.Index(m.Page) });
        var restored = favorites.Where(Available).Select(id => map.GetValueOrDefault(id, id)).Distinct().ToArray();
        next = next with
        {
            Favorites = [.. before.Favorites.Concat(restored).Distinct()],
            RemovedStars = [.. before.RemovedStars.Except(restored)],
            OnlineMarks = [.. online.Concat(before.OnlineMarks).DistinctBy(m => (m.Book, m.Chapter)).Take(2048)]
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
        var omitted = exclude.Length > 0 && await Task.Run(() => Backup.Omits(content, exclude), token);
        if (before != state) throw new SourceFailure("conflict");
        return new(data, content, before, next, map, missing, exclude, omitted);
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
