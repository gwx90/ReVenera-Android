using System.Text.Json.Nodes;

namespace ReVenera;

// The pinned, offline C1 catalog is only an input to this executable. No tests or
// manifests are packaged into the reader. The shared Rust DLL decides visibility.
internal class Replay(string folder)
{
    private static JsonNode Read(string dir, string file) =>
        JsonNode.Parse(File.ReadAllBytes(Path.Combine(dir, file + ".json"))) ?? throw new InvalidDataException(file);

    private readonly JsonNode layout = Read(folder, "layout");
    private readonly JsonNode host = Read(folder, "host");
    private readonly JsonNode[] manifests = [Read(folder, "continue-reading"), Read(folder, "weekly-ranking")];

    internal void Run(string output)
    {
        var cases = new JsonObject();
        foreach (var scenario in Read(folder, "cases").AsArray().OfType<JsonObject>())
        {
            var results = new JsonArray();
            cases[scenario["id"]!.GetValue<string>()] = results;
            if ((int)(scenario["layoutVersion"] ?? layout["layoutVersion"]!) != 2)
            {
                results.Add(Result(null, "future-layout"));
                continue;
            }
            var instances = layout["instances"]!.DeepClone().AsArray().OfType<JsonObject>()
                .ToDictionary(slot => (string)slot["instanceId"]!);
            foreach (var (id, slot) in instances)
            {
                if (scenario["instances"]?[id] is not JsonObject change) continue;
                foreach (var (key, value) in change) slot[key] = value?.DeepClone();
            }
            var slots = instances.Select(pair => new Slot(pair.Key, (bool)pair.Value["hidden"]!)).ToArray();
            foreach (string id in Layout.Visible(slots)) results.Add(Panel(instances[id], scenario));
        }
        var report = new JsonObject { ["suiteVersion"] = 1, ["cases"] = cases };
        File.WriteAllText(output, report.ToJsonString());
        Console.WriteLine($"C1 replay passed through the native layout engine for {cases.Count} scenarios");
    }

    private static bool Contains(JsonNode? list, string id) =>
        list?.AsArray().Any(value => value?.GetValue<string>() == id) == true;

    private JsonObject Panel(JsonObject slot, JsonObject scenario)
    {
        string id = (string)slot["instanceId"]!;
        var manifest = manifests.Single(m => JsonNode.DeepEquals(m["pluginId"], slot["pluginId"]));
        var revision = manifest == manifests[1] ? scenario["manifestVersion"] : null;
        if ((int)(revision ?? manifest["manifestVersion"]!) != 1 || (int)manifest["hostApiVersion"]! != 1)
            return Result(slot, "future-manifest");
        JsonNode Lookup(string list, string key) =>
            manifest[list]!.AsArray().Single(v => JsonNode.DeepEquals(v?[key], slot[key]))!;
        var provider = Lookup("providers", "providerId");
        var view = Lookup("components", "componentId");
        string kind = (string)view["capability"]!;
        var component = ((string)provider["capability"]!, kind) switch
        {
            ("data.recent-reading", "view.continue-reading") => "ContinueReading",
            ("data.source-ranking", "view.ranked-list") => "RankedList",
            ("data.source-ranking", "view.comic-grid") when Contains(scenario["unsupported"], kind)
                && Contains(manifest["optionalCapabilities"], kind) => "ComicList",
            ("data.source-ranking", "view.comic-grid") => "ComicGrid",
            _ => throw new InvalidDataException()
        };
        var recent = component == "ContinueReading";
        var grant = new JsonObject
        {
            ["version"] = manifest["pluginVersion"]!.DeepClone(),
            ["name"] = recent ? "history.read" : "ranking.query"
        };
        foreach (var key in new[] { "pluginId", "instanceId", "providerId", "sourceKey" })
            grant[key] = slot[key]?.DeepClone();
        bool Allowed(JsonNode? grants) => grants?.AsArray().Any(g => JsonNode.DeepEquals(g, grant)) == true;
        if (Contains(scenario["deny"], id) || !(Allowed(host["grants"]) || Allowed(scenario["grant"])))
            return Result(slot, "denied", component);
        if (recent && Contains(provider["actions"], "resume"))
            return Result(slot, null, component, (scenario["history"] ?? host["history"])!.AsArray());
        if (!Contains(provider["actions"], "query-ranking") || !Contains(provider["actions"], "open-details") ||
            !Contains(slot["filters"]?["period"], "week")) throw new InvalidDataException();
        string keyName = (string)slot["sourceKey"]!;
        var source = scenario["sources"] is JsonObject sources && sources.TryGetPropertyValue(keyName, out var change)
            ? change : host["sources"]?[keyName];
        if (source is null) return Result(slot, "missing-source", component);
        if (source["week"] is not JsonArray chart) return Result(slot, "no-week", component);
        var query = new JsonObject
        {
            ["action"] = "query-ranking", ["sourceKey"] = keyName,
            ["filters"] = slot["filters"]!.DeepClone(), ["sort"] = slot["sort"]!.DeepClone()
        };
        return Result(slot, null, component, chart, query);
    }

    private static JsonObject Result(JsonObject? slot, string? error, string? component = null,
                                     JsonArray? items = null, JsonObject? query = null)
    {
        var commands = new JsonArray();
        var result = new JsonObject
        {
            ["instanceId"] = slot?["instanceId"]?.DeepClone() ?? "host",
            ["state"] = error != null ? "error" : items?.Count > 0 ? "ready" : "empty",
            ["error"] = error, ["query"] = query, ["items"] = items?.DeepClone() ?? new JsonArray(),
            ["commands"] = commands
        };
        if (slot != null) result["sourceKey"] = slot["sourceKey"]?.DeepClone();
        if (component != null) result["component"] = component;
        foreach (var book in items?.OfType<JsonObject>() ?? [])
        {
            var progress = book["progress"];
            if (progress == null && !JsonNode.DeepEquals(slot?["sourceKey"], book["sourceKey"]))
                throw new InvalidDataException();
            var command = new JsonObject { ["action"] = progress is null ? "open-details" : "resume" };
            foreach (var key in new[] { "sourceKey", "comicId" }) command[key] = book[key]!.DeepClone();
            if (progress != null)
                foreach (var key in new[] { "chapterId", "chapterGroup", "episode", "page" })
                    command[key] = progress[key]!.DeepClone();
            else
                foreach (var key in new[] { "title", "cover" }) command[key] = book[key]?.DeepClone();
            commands.Add(command);
        }
        return result;
    }
}
