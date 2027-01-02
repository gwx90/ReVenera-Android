using System.Runtime.CompilerServices;
using System.Security.Cryptography;

namespace ReVenera;

internal static class SourceChecks
{
    private static void Verify(bool condition, [CallerArgumentExpression(nameof(condition))] string? step = null)
    {
        if (!condition) throw new InvalidOperationException("Unexpected source state in " + step);
    }

    private static void Expect(string code, Action action)
    {
        try { action(); }
        catch (SourceFailure failure) when (failure.Code == code) { return; }
        throw new InvalidOperationException("Expected " + code);
    }

    internal static async Task Run(string root)
    {
        string fixture = Path.Combine(AppContext.BaseDirectory, "SourceFixtures");
        string script = File.ReadAllText(Path.Combine(fixture, "source.js"));
        string other = File.ReadAllText(Path.Combine(fixture, "second.js"));
        var directory = Path.Combine(root, "漫画源");
        var secret = RandomNumberGenerator.GetBytes(32);
        const string key = "b2_local";
        var state = new { op = "state" };
        var rank = new { op = "rank", key, period = "day" };
        var login = new { op = "login", key, username = "fixture", password = "accept" };
        var grant = new { op = "grant", key, value = true };
        using (var direct = new SourceShelf(directory, true, secret))
        {
            Verify(direct.Request<ShelfState>(state) is { External: true, Persistent: true, Items.Length: 0 });
            Verify(direct.Request<CatalogEntry[]>(new { op = "catalog", url = "official" }).Length > 0);
            var preview = direct.Request<InstallPreview>(new { op = "prepare", script });
            Verify(!preview.Update && preview.Key == key && preview.Name == "卷册");
            Verify(direct.Request<ShelfState>(state).Items.Length == 0);
            var installed = direct.Request<ShelfState>(new { op = "commit", ticket = preview.Ticket });
            Verify(installed.Items.Single() is { Login: true, Logged: false, Granted: false, Enabled: true });
            Expect("denied", () => direct.Request<SourceRanking>(rank));
            direct.Request<ShelfState>(grant);
            Expect("login_required", () => direct.Request<SourceRanking>(rank));
            Expect("login_failed", () => direct.Request<ShelfState>(new
                { op = "login", key, username = "fixture", password = "wrong" }));
            Verify(direct.Request<ShelfState>(login).Items.Single().Logged);
            Verify(direct.Request<SourceBook>(new { op = "probe", key }).Title == "风眼");
            var books = await direct.Run<SourceRanking>(rank, CancellationToken.None, key);
            Verify(books.Comics[0] is { Id: "卷/二", Title: "风向" });

            var second = direct.Request<InstallPreview>(new { op = "prepare", script = other });
            direct.Request<ShelfState>(new { op = "commit", ticket = second.Ticket });
            var switched = direct.Request<ShelfState>(new { op = "select", key = second.Key });
            Verify(switched.Selected == "b2_other" && !switched.Items.Single(i => i.Key == second.Key).Logged);
            Verify(direct.Request<SourceBook>(new { op = "probe", key = second.Key }) is { Id: "007", Title: "另一部" });
            using var cancelled = new CancellationTokenSource();
            cancelled.Cancel();
            try
            {
                await direct.Run<SourceRanking>(rank, cancelled.Token, key);
                throw new InvalidOperationException("A cancelled ranking completed");
            }
            catch (OperationCanceledException) { }
        }
        using (var hidden = new SourceShelf(directory, false, secret))
            Verify(hidden.Request<ShelfState>(state) is { Items.Length: 0, Selected: "" });
        using (var locked = new SourceShelf(directory, true, RandomNumberGenerator.GetBytes(32)))
            Verify(!locked.Request<ShelfState>(state).Items.Single(i => i.Key == key).Logged);
        using (var again = new SourceShelf(directory, true, secret))
        {
            Verify(again.Request<ShelfState>(state).Selected == "b2_other");
            Verify(again.Request<SourceRanking>(rank).Comics[0].Title == "风向");
            var update = again.Request<InstallPreview>(new { op = "prepare", script = script.Replace("1.0.0", "1.1.0") });
            Verify(update.Update);
            var updated = again.Request<ShelfState>(new { op = "commit", ticket = update.Ticket });
            Verify(updated.Items.Single(i => i.Key == key) is { Logged: false, Granted: false, Version: "1.1.0" });
            Expect("older_version", () => again.Request<InstallPreview>(new { op = "prepare", script }));
            again.Request<ShelfState>(login);
            var signedOut = again.Request<ShelfState>(new { op = "logout", key });
            Verify(!signedOut.Items.Single(i => i.Key == key).Logged);
            again.Request<ShelfState>(new { op = "enable", key, value = false });
            Expect("disabled", () => again.Request<SourceBook>(new { op = "probe", key }));
            Verify(again.Request<ShelfState>(new { op = "remove", key }).Items.Single().Key == "b2_other");
        }
        string volatileStore = Path.Combine(root, "临时登录");
        using (var memory = new SourceShelf(volatileStore, true, []))
        {
            // A deliberately pending month request and a real account expiration.
            var pending = script.Replace("if (period !== 'day') throw new Error('Source failure')",
                "if (period === 'month') return new Promise(() => {})");
            var preview = memory.Request<InstallPreview>(new { op = "prepare", script = pending });
            memory.Request<ShelfState>(new { op = "commit", ticket = preview.Ticket });
            memory.Request<ShelfState>(grant);
            memory.Request<ShelfState>(login);
            using var cancellation = new CancellationTokenSource();
            var waiting = memory.Run<SourceRanking>(new { op = "rank", key, period = "month" }, cancellation.Token, key);
            await Task.Delay(100);
            cancellation.Cancel();
            try
            {
                await waiting.WaitAsync(TimeSpan.FromSeconds(5));
                throw new InvalidOperationException("Pending source operation completed");
            }
            catch (OperationCanceledException) { }
            Verify(memory.Request<SourceRanking>(rank).Comics[0].Title == "风向");
            var expired = script.Replace("if (period !== 'day') throw new Error('Source failure')",
                "if (period === 'month') throw new Error('Login required')");
            preview = memory.Request<InstallPreview>(new { op = "prepare", script = expired });
            memory.Request<ShelfState>(new { op = "commit", ticket = preview.Ticket });
            memory.Request<ShelfState>(grant);
            memory.Request<ShelfState>(login);
            Expect("login_expired", () => memory.Request<SourceRanking>(new { op = "rank", key, period = "month" }));
            Verify(!memory.Request<ShelfState>(state).Items.Single().Logged);
            memory.Request<ShelfState>(login);
        }
        using (var restarted = new SourceShelf(volatileStore, true, []))
            Verify(!restarted.Request<ShelfState>(state).Items.Single().Logged);
        using (var browser = new SourceShelf(Path.Combine(root, "网页登录"), true, []))
        {
            string website = File.ReadAllText(Path.Combine(fixture, "web.js"));
            SourceItem Install(string code)
            {
                var preview = browser.Request<InstallPreview>(new { op = "prepare", script = code });
                return browser.Request<ShelfState>(new { op = "commit", preview.Ticket,
                    origins = new[] { "https://login.example.invalid", "https://other.example.invalid" } }).Items.Single();
            }
            var item = Install(website);
            var request = new { op = "web", item.Key, item.ScriptDigest, title = "Done",
                url = "https://login.example.invalid/done", cookies = "session=fixture", storage = new { token = "accepted" } };
            Expect("invalid_origin", () => browser.Request<ShelfState>(request with { url = "https://other.example.invalid/done" }));
            Verify(browser.Request<ShelfState>(request).Items.Single().Logged);
            browser.Request<ShelfState>(new { op = "grant", item.Key, item.ScriptDigest, value = true });
            Expect("login_expired", () => browser.Request<SourceRanking>(new { op = "rank", item.Key, period = "day" }));
            Verify(!browser.Request<ShelfState>(state).Items.Single().Logged);
            Verify(browser.Request<ShelfState>(new { op = "cookies", item.Key, item.ScriptDigest,
                values = new[] { "accepted" } }).Items.Single().Logged);
            var updated = Install(website + "\n// edited");
            Expect("stale", () => browser.Request<ShelfState>(request));
            Verify(!browser.Request<ShelfState>(state).Items.Single().Logged);
            Verify(browser.Request<ShelfState>(request with { ScriptDigest = updated.ScriptDigest }).Items.Single().Logged);
        }
        string optionsRoot = Path.Combine(root, "源设置");
        string marker = Guid.NewGuid().ToString("N");
        var fields = new { op = "settings", key };
        using (var options = new SourceShelf(optionsRoot, true, secret))
        {
            var preview = options.Request<InstallPreview>(new { op = "prepare", script });
            options.Request<ShelfState>(new { op = "commit", ticket = preview.Ticket });
            var saved = options.Request<SourceScript>(new { op = "script", key });
            Verify(saved.Script == script && options.Request<SourceSetting[]>(fields).Length == 0);
            Expect("wrong_source", () => options.Request<InstallPreview>(new { op = "prepare", key, script = other }));
            var edited = saved.Script.Replace("account = {", """
                settings = {
                    safe: { type: 'switch', default: false },
                    theme: { type: 'select', default: 'blue', options: [
                        { value: 'blue', text: '蓝色' }, { value: 'red', text: '红色' }] },
                    text: { type: 'input', default: '', validator: '^[a-z0-9]{4,}$' },
                    action: { type: 'callback', buttonText: '执行', callback() { this.buttonText = '已执行' } }
                };
                account = {
                """);
            preview = options.Request<InstallPreview>(new { op = "prepare", key, script = edited });
            Verify(preview.Update && options.Request<SourceScript>(new { op = "script", key }).Script == saved.Script);
            options.Request<ShelfState>(new { op = "commit", ticket = preview.Ticket });
            SourceSetting Set(string field, string input) => options.Request<SourceSetting[]>(
                new { op = "setting", key, field, input }).Single(s => s.Key == field);
            var first = options.Request<SourceSetting[]>(fields);
            Verify(first.Length == 4 && first.Single(s => s.Key == "theme").Options[1].Text == "红色");
            Verify(first.Single(s => s.Key == "action").ButtonText == "执行");
            Verify(Set("safe", "true").Value == "true" && Set("theme", "red").Value == "red");
            Expect("invalid_arguments", () => Set("text", "!"));
            Verify(Set("text", marker).Value == marker && Set("action", "").ButtonText == "已执行");
            Verify(options.Request<AvailableUpdates>(new { op = "updates" }) is { Items.Length: 0, Failed.Length: 0 });
        }
        Verify(Directory.EnumerateFiles(optionsRoot).All(path => !File.ReadAllText(path).Contains(marker)));
        using (var restored = new SourceShelf(optionsRoot, true, secret))
            Verify(restored.Request<SourceSetting[]>(fields).Single(s => s.Key == "text").Value == marker);
        using var limited = new SourceShelf(Path.Combine(root, "内置"), false, []);
        Verify(limited.Request<ShelfState>(state) is { External: false, Persistent: false });
        Expect("denied", () => limited.Request<InstallPreview>(new { op = "prepare", script }));
        Expect("denied", () => limited.Request<SourceSetting[]>(fields));
        Expect("denied", () => limited.Request<SourceScript>(new { op = "script", key }));
        Expect("denied", () => limited.Request<AvailableUpdates>(new { op = "updates" }));
        var builtin = limited.Request<InstallPreview>(new { op = "prepare", builtin = "xkcd" });
        Verify(limited.Request<ShelfState>(new { op = "commit", ticket = builtin.Ticket }).Items.Single().Builtin == "xkcd");
        Console.WriteLine("Windows source bridge, ranking, session, update and channel checks passed");
    }
}
