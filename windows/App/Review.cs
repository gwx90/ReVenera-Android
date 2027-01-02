#if DEBUG
using System.Text;
using System.Runtime.InteropServices;
using Microsoft.UI.Xaml.Input;
using WinRT.Interop;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Automation.Provider;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Media;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;
using System.Runtime.InteropServices.WindowsRuntime;

namespace ReVenera;

// Opt-in checks run in a disposable, empty data directory. Capture this app's XAML tree only.
internal static class Review
{
    internal static bool Enabled => Environment.GetCommandLineArgs().Contains("--review");
    internal static string Temp { get; } = Directory.CreateTempSubdirectory("ReVenera-").FullName;
    internal static string Results => Environment.GetEnvironmentVariable("REVENERA_REVIEW") ?? Temp;

    internal static void Log(string message)
    {
        Directory.CreateDirectory(Results);
        File.AppendAllText(Path.Combine(Results, "Review.txt"), message + Environment.NewLine);
    }

    internal static void Fail(Exception error)
    {
        Log("FAIL " + error);
        Environment.Exit(1);
    }

    internal static string Comic(string title, bool reverse)
    {
        // Two distinct vector pages and a real cross-reference table, without network or fonts.
        const string dawn = "0.33 0.24 0.64 rg 0 0 360 480 re f 1 .65 .49 rg 0 0 360 320 re f " +
            "1 .9 .62 rg 248 296 m 336 296 336 164 248 164 c 160 164 160 296 248 296 c f " +
            ".67 .28 .47 rg 0 0 m 0 150 l 80 213 l 132 184 l 228 250 l 360 128 l 360 0 l f " +
            ".23 .16 .4 rg 0 0 m 0 198 l 180 98 l 360 154 l 360 0 l f " +
            "1 .72 .41 rg 0 94 360 5 re f .85 .26 .22 rg 74 99 214 30 re f " +
            "1 .95 .75 rg 84 110 52 11 re 146 110 52 11 re 208 110 52 11 re f";
        const string evening = ".10 .15 .38 rg 0 0 360 480 re f .23 .46 .68 rg 0 0 360 200 re f " +
            ".96 .92 .67 rg 112 340 m 188 340 188 226 112 226 c 36 226 36 340 112 340 c f " +
            ".18 .38 .55 rg 0 134 m 116 159 l 222 289 l 360 142 l 360 0 l 0 0 l f " +
            ".08 .2 .32 rg 0 92 m 250 155 l 360 206 l 360 0 l 0 0 l f " +
            ".96 .97 1 rg 175 80 m 186 194 l 211 194 l 225 80 l f .85 .25 .26 rg 180 145 39 28 re f " +
            ".98 .68 .32 rg 182 195 36 21 re f 175 217 50 6 re f 182 125 36 7 re f";
        static string Stream(string value) => $"<< /Length {value.Length} >>\nstream\n{value}\nendstream";
        string[] entries =
        [
            "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /Resources << >> /MediaBox [0 0 360 480] /Contents 5 0 R >>",
            "<< /Type /Page /Parent 2 0 R /Resources << >> /MediaBox [0 0 360 480] /Contents 6 0 R >>",
            Stream(reverse ? evening : dawn), Stream(reverse ? dawn : evening)
        ];
        var pdf = new StringBuilder("%PDF-1.4\n");
        var table = new StringBuilder("xref\n0 7\n0000000000 65535 f \n");
        for (int i = 0; i < entries.Length; i++)
        {
            table.Append($"{pdf.Length:D10} 00000 n \n");
            pdf.Append($"{i + 1} 0 obj\n{entries[i]}\nendobj\n");
        }
        int offset = pdf.Length;
        pdf.Append(table).Append($"trailer\n<< /Size 7 /Root 1 0 R >>\nstartxref\n{offset}\n%%EOF\n");
        var path = Path.Combine(Temp, title + ".pdf");
        File.WriteAllText(path, pdf.ToString(), Encoding.ASCII);
        return path;
    }
}

internal sealed partial class ReaderWindow
{
    private ScrollViewer? reviewViewport;
    private async Task Capture(string name)
    {
        await Task.Delay(700);
        var view = new RenderTargetBitmap();
        await view.RenderAsync(nav);
        var pixels = await view.GetPixelsAsync();
        if (name == "Page")
        {
            // Page two has a yellow moon on navy. A clipped corner has no moon.
            var data = pixels.ToArray();
            int yellow = 0;
            for (int i = 0; i < data.Length; i += 4)
                if (data[i] is > 125 and < 200 && data[i + 1] > 202 && data[i + 2] > 224) yellow++;
            Require(yellow > 400, "Visible second-page moon");
        }
        if (name is "Chapter" or "OnlineReader")
        {
            var data = pixels.ToArray();
            int green = 0;
            for (int i = 0; i < data.Length; i += 4)
                if (data[i] is > 90 and < 125 && data[i + 1] is > 115 and < 150 && data[i + 2] < 40) green++;
            Require(green > 10000, "Visible green page from volume two");
        }
        if (name is "Scrolled" or "OfflineReader" or "RestoredPage")
        {
            var data = pixels.ToArray();
            int blue = 0;
            for (int i = 0; i < data.Length; i += 4)
                if (data[i] is > 155 and < 190 && data[i + 1] is > 65 and < 95 && data[i + 2] is > 55 and < 87) blue++;
            Require(blue > 10000, "Visible blue fourth page after scrolling");
        }
        if (name == "NarrowSettings")
        {
            Require(search.TransformToVisual(nav).TransformPoint(default).X >= 96, "Search clears pane buttons");
            var background = pixels.ToArray();
            int index = (view.PixelWidth * (view.PixelHeight - 16) + 24) * 4;
            Require(background[index] < 128 && background[index + 3] == 255, "Dark theme has a solid dark background");
        }
        if (view.PixelWidth < 360 || view.PixelHeight < 360) throw new InvalidOperationException("Missing window");
        using var file = new InMemoryRandomAccessStream();
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, file);
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied, (uint)view.PixelWidth,
                             (uint)view.PixelHeight, 96, 96, pixels.ToArray());
        await encoder.FlushAsync();
        file.Seek(0);
        using var reader = new DataReader(file);
        await reader.LoadAsync(checked((uint)file.Size));
        await File.WriteAllBytesAsync(Path.Combine(Review.Results, name + ".png"),
                                      reader.ReadBuffer((uint)file.Size).ToArray());
        Review.Log($"{name} {view.PixelWidth}x{view.PixelHeight}, scale {nav.XamlRoot.RasterizationScale}");
    }

    private static void Require(bool ok, string step)
    {
        if (!ok) throw new InvalidOperationException(step);
        Review.Log(step);
    }

    private async Task Invoke(FrameworkElement element)
    {
        var peer = FrameworkElementAutomationPeer.CreatePeerForElement(element);
        if (peer?.GetPattern(PatternInterface.Invoke) is not IInvokeProvider provider)
            throw new InvalidOperationException("Missing Invoke pattern " + element.GetType().Name);
        provider.Invoke();
        await Task.Delay(400);
    }

    [LibraryImport("user32.dll")]
    private static partial nint GetFocus();

    [LibraryImport("user32.dll")]
    private static partial int IsChild(nint parent, nint child);

    [LibraryImport("user32.dll", EntryPoint = "PostMessageW")]
    private static partial int PostKey(nint target, uint message, nuint key, nint flags);

    // Post Esc only to the input queue of this app's own focused child.
    private async Task CheckEscape()
    {
        controls["read"].Focus(FocusState.Keyboard);
        await Task.Delay(250);
        nint window = WindowNative.GetWindowHandle(this), target = GetFocus();
        if (target == 0 || (target != window && IsChild(window, target) == 0))
            throw new InvalidOperationException("No app keyboard focus in runner session");
        Require(PostKey(target, 0x0100, 0x1b, 0x10001) != 0 &&
                PostKey(target, 0x0101, 0x1b, unchecked((int)0xc0010001)) != 0, "Posted Esc to this window");
        await Task.Delay(450);
        Require(here.Book == null && here.Query == "远行", "Esc restored the filtered list");
        Require(ReferenceEquals(FocusManager.GetFocusedElement(nav.XamlRoot), controls["book.远行.pdf"]), "Focus returned to the selected title");
    }

    private void Finish(string message)
    {
        Close();
        Directory.Delete(Review.Temp, true);
        Review.Log(message);
    }

    private async Task ReviewContrast()
    {
        Require(new Windows.UI.ViewManagement.AccessibilitySettings().HighContrast, "System high contrast active");
        await library.ImportAsync(Review.Comic("远行", false), PdfSource.Valid, change.Token);
        await library.ImportAsync(Review.Comic("雾港旧事", true), PdfSource.Valid, change.Token);
        library.Toggle("远行.pdf");
        AppWindow.Resize(new(560, 680));
        Select(Section.Local);
        nav.IsPaneOpen = false;
        Require(controls.ContainsKey("book.远行.pdf"), "High contrast preserves book controls");
        await Capture("Contrast");
        Finish("PASS high contrast");
    }

    private async Task ReviewSources()
    {
        async Task<Control> Ready(string id)
        {
            for (int i = 0; i < 100; i++)
            {
                if (controls.TryGetValue(id, out var control) && control.IsLoaded && control.IsEnabled) return control;
                await Task.Delay(50);
            }
            throw new InvalidOperationException("Missing source control " + id);
        }

        async Task Observed(Func<bool> condition, string label)
        {
            for (int i = 0; i < 100 && !condition(); i++) await Task.Delay(50);
            if (!condition()) await Capture("BeforeFailure");
            Require(condition(), label);
        }

        static IEnumerable<DependencyObject> Descendants(DependencyObject element)
        {
            yield return element;
            for (int i = 0; i < VisualTreeHelper.GetChildrenCount(element); i++)
                foreach (var child in Descendants(VisualTreeHelper.GetChild(element, i))) yield return child;
        }

        Select(Section.Sources);
        await Ready("sources.file");
        var shelf = await sourceSession!;
        var state = new { op = "state" };
        Require(shelf.Request<ShelfState>(state) is { Persistent: true, Items.Length: 0 }, "Private Windows source vault");
        string script = await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "SourceFixtures", "source.js"));
        var preview = await shelf.Run<InstallPreview>(new { op = "prepare", script }, change.Token);
        var key = preview.Key;
        await shelf.Run<ShelfState>(new { op = "commit", ticket = preview.Ticket }, change.Token);
        Select(Section.Explore);
        await Invoke(await Ready("sources.allow"));
        await Invoke(await Ready("sources.login." + key));
        var popup = VisualTreeHelper.GetOpenPopupsForXamlRoot(nav.XamlRoot)
            .SelectMany(p => Descendants(p.Child)).ToArray();
        popup.OfType<TextBox>().Single(t => t.Header as string == "账号").Text = "fixture";
        popup.OfType<PasswordBox>().Single(t => t.Header as string == "密码").Password = "accept";
        await Invoke(popup.OfType<Button>().Single(b => b.Content as string == "登录"));
        await Ready("sources.refresh");
        Require(here.Section == Section.Explore && Descendants(page).OfType<TextBlock>()
            .Any(t => t.Text.Contains("风向")), "Granted login restored the selected ranking");
        await Capture("SourceRanking");
        using (var reopened = await Task.Run(() => SourceSession.Open(library.SourceRoot)))
            Require(reopened.Request<ShelfState>(state).Items.Single().Logged, "Session restored with the user key");
        await Invoke(await Ready("sources.manage"));
        ((Expander)await Ready("sources.item." + key)).IsExpanded = true;
        await Ready("sources.logout." + key);
        Require(controls.ContainsKey("sources.settings." + key) && controls.ContainsKey("sources.edit." + key)
            && controls.ContainsKey("sources.updates"), "External source controls");
        await Capture("SourceAccount");
        await Invoke(controls["sources.logout." + key]);
        await Ready("sources.login." + key);
        Require(!shelf.Request<ShelfState>(state).Items.Single().Logged, "Source logout");
        script = await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "SourceFixtures", "second.js"));
        preview = await shelf.Run<InstallPreview>(new { op = "prepare", script }, change.Token);
        await shelf.Run<ShelfState>(new { op = "commit", ticket = preview.Ticket }, change.Token);
        Select(Section.Explore);
        await Invoke(await Ready("sources.preview"));
        await Ready("sources.preview");
        Require(Descendants(page).OfType<InfoBar>().Any(info => info.IsOpen && info.Message.Contains("另一部")),
            "Preview a source without rankings");

        script = await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "SourceFixtures", "browse.js"));
        preview = await shelf.Run<InstallPreview>(new { op = "prepare", script }, change.Token);
        await shelf.Run<ShelfState>(new { op = "commit", ticket = preview.Ticket }, change.Token);
        var sources = await shelf.Browse<ShelfState>(new { op = "grant", key = "f5_a", value = true }, change.Token);
        var example = sources.Items.Single(item => item.Key == "f5_a");
        var discovery = await shelf.Browse<BrowseInfo>(new { op = "browseInfo", key = example.Key, kind = "discover" }, change.Token);
        var daily = (HomeFeed.Recommendations() with { Limit = 1 })
            .From(new HomeOrigin(example.Key, example.ScriptDigest, discovery.Discover[0].Id, "云帆 · 编辑推荐")).WithGrant(true);
        var chart = (HomeFeed.Ranking() with { Limit = 1 })
            .From(new HomeOrigin(example.Key, example.ScriptDigest, "day", "云帆 · 日榜")).WithGrant(true);
        var original = library.State;
        library.Configure(new(1, [daily.Id, chart.Id, .. Library.Modules.Select(m => m.Id)], []), daily, chart);
        Select(Section.Home);
        const string card = "home.local.daily.book.0";
        var before = Microsoft.UI.Xaml.Automation.AutomationProperties.GetName(await Ready(card));
        await Invoke(await Ready("home.local.daily.shuffle"));
        Require(Microsoft.UI.Xaml.Automation.AutomationProperties.GetName(await Ready(card)) != before, "Online Home changes batch");
        await Invoke(await Ready("home." + chart.Id + ".more"));
        await Invoke(await Ready("home." + chart.Id + ".book.1"));
        await Ready("online.read");
        Require(here.Online?.Book is { Key: "f5_a", Id: "卷/二" }, "Home opens the selected ranking result");
        // The primary source only supports search. Its copy of 007 has no
        // details. The second source must remain identifiable and actionable.
        Select(Section.Settings);
        await Invoke(await Ready("online." + daily.Id));
        await ConfirmDialog("下一步", tree =>
        {
            var picker = tree.OfType<ComboBox>().Single(c => c.Header as string == "主漫画源");
            picker.SelectedIndex = Array.FindIndex(picker.Items.Cast<string>().ToArray(),
                name => name.EndsWith(" · b2_other", StringComparison.Ordinal));
        });
        await ConfirmDialog("选择", tree =>
        {
            tree.OfType<CheckBox>().Single(box => box.Tag as string == "f5_a").IsChecked = true;
            tree.OfType<TextBox>().Single(box => box.Header as string == "标签（可选）").Text = "风眼";
        });
        var access = (ToggleSwitch)await Ready("grant." + daily.Id);
        Require(!access.IsOn, "Changing selected daily sources and tags revokes the old grant");
        access.IsOn = true;
        ((ComboBox)await Ready("limit." + daily.Id)).SelectedIndex = Array.IndexOf(HomeFeed.Limits, 3);
        await Invoke(await Ready("save"));
        const string another = "home.local.daily.book.1";
        await Observed(() => controls.TryGetValue(another, out var button) && button.IsLoaded,
            "Two daily results can have identical IDs");
        var pair = new[] { controls[card], controls[another] };
        Require(Microsoft.UI.Xaml.Automation.AutomationProperties.GetName(pair.Single(button => !button.IsEnabled))
            .Contains("另一个书架"), "A title without details remains attributed to its source");
        await Invoke(pair.Single(button => button.IsEnabled));
        await Ready("online.read");
        Require(here.Online?.Book is { Key: "f5_a", Id: "007" }, "Home opens the right secondary source");
        library.Configure(original.Layout, original.Feeds);
        await shelf.Browse<ShelfState>(new { op = "grant", key = "f5_a", value = false }, change.Token);
        Review.Log("PASS Home recommendations, ranking pagination and selected source detail");
        const string first = "online.book.f5_a.0";
        const string next = "online.next.f5_a";
        Select(Section.Categories);
        await Ready(first);
        Require(here.Browse!.Feeds["f5_a"].Feed.Kind == "category", "Open a source category beside local books");
        Select(Section.Explore);
        await Invoke(await Ready(next));
        await Ready("online.book.f5_a.1");
        Require(here.Browse!.Feeds["f5_a"].Feed is { Kind: "discover", Page: 2 }, "Cursor continuation in discovery");

        OpenSearch("风", BrowseView.All, null);
        await Ready("online.refresh.b2_other");
        await Ready(first);
        Require(here.Browse!.Feeds["b2_other"].Feed.Books.Single() is { Id: "007", Details: false }
            && here.Browse.Feeds["f5_a"].Feed.Books[0] is { Id: "007", Details: true }, "Independent search capabilities");
        await Invoke(await Ready(next));
        await Ready("online.book.f5_a.1");
        controls[first].StartBringIntoView();
        await Capture("OnlineSearch");
        await Invoke(await Ready(first));
        await Ready("online.read");
        Require(here.Online?.Detail is { Author: "林舟", Chapters.Length: 2, Related.Length: 1, Thumbnails.Length: 2 },
            "Source-specific details and chapters");
        await Invoke(await Ready("online.tag.0"));
        await Ready(first);
        Require(here.Section == Section.Categories && here.Browse!.Feeds["f5_a"].Feed.Books.Single().Title == "风向",
            "A source tag opens its category and keeps the reverse sort");
        Back();
        await Ready("online.read");
        var order = (ToggleSwitch)await Ready("online.reverse");
        Require(order.OffContent as string == "正序" && order.OnContent as string == "倒序",
            "Chapter ordering uses localized switch labels");
        order.IsOn = true;
        Require(here.Online!.Reversed, "Reverse the directory without changing chapter identities");
        order.IsOn = false;
        await Capture("OnlineDetails");
        await Invoke(await Ready("online.chapter.1"));
        await Ready("jump");
        Require(here is { Reading: true, Chapter: { Id: "e/2", Group: "下卷" } }, "Selected volume and chapter");
        Require(!controls["chapter.previous"].IsEnabled && !controls["chapter.next"].IsEnabled,
            "Chapter buttons stop at volume boundaries");
        await Capture("OnlineReader");
        await Invoke(await Ready("next"));
        await Ready("jump");
        Require(((NumberBox)controls["jump"]).Value == 2, "Second online page");
        var firstVisit = here.Visit;
        Require(firstVisit is { Length: 32 }, "A visible page starts a reading visit");
        Back();
        await Invoke(await Ready("online.read"));
        await Ready("jump");
        Require(((NumberBox)controls["jump"]).Value == 2 && here.Chapter?.Id == "e/2", "Resume the same online chapter");
        var resumedVisit = here.Visit;
        Require(resumedVisit != null && resumedVisit != firstVisit, "Reopening starts a distinct reading visit");
        ((ComboBox)controls["chapter"]).SelectedIndex = 0;
        await Ready("jump");
        Require(here.Chapter?.Id == "01" && here.Visit == resumedVisit, "Changing chapters keeps the reading visit");
        Back();
        await Ready("online.read");
        Back();
        await Ready(first);
        Require(here.Browse is { Keyword: "风", Source: BrowseView.All } && here.Browse.Feeds["f5_a"].Feed.Page == 2,
            "Back restores the multi-source query and both pages");
        async Task PickSubset(string command)
        {
            await Invoke(await Ready("online.scope"));
            var dialog = VisualTreeHelper.GetOpenPopupsForXamlRoot(nav.XamlRoot)
                .SelectMany(p => Descendants(p.Child)).ToArray();
            foreach (var box in dialog.OfType<CheckBox>().Where(b => b.Tag is string))
                box.IsChecked = box.Tag as string is "f5_a" or "b2_other";
            await Invoke(dialog.OfType<Button>().Single(b => b.Content as string == command));
        }
        await PickSubset("取消");
        Require(here.Browse!.Source == BrowseView.All, "Cancel preserves the current search range");
        await PickSubset("应用");
        await Ready("online.refresh.b2_other");
        await Ready(first);
        Require(here.Browse!.Source == SearchScope.Custom && !here.Browse.Feeds.ContainsKey("b2_local")
            && new Library(Review.Temp).State.SearchScope.Keys.Length == 2, "Custom search limits and remembers the chosen sources");
        var recent = library.State.Searches;
        onlinePane!.Submit("https://books.example/007");
        await Invoke(await Ready("online.direct.f5_a"));
        await Ready("online.read");
        Require(here.Online?.Detail?.Book is { Key: "f5_a", Id: "007" } && library.State.Searches.SequenceEqual(recent),
            "Open the matching source without persisting the link");
        Back();
        await Ready("online.direct.f5_a");
        onlinePane!.Submit("007");
        await Ready("online.direct.f5_a");
        await Ready("online.refresh.f5_a");
        onlinePane!.Submit("");
        await Invoke(await Ready("online.history.remove.0"));
        Require(library.State.Searches.SequenceEqual(recent), "Remove one search and preserve the others");
        await Ready("online.history.clear");
        await Invoke(controls["online.history.clear"]);
        Require(library.State.Searches.Length == 0, "Clear online search history");

        async Task ConfirmDialog(string command, Action<DependencyObject[]> prepare)
        {
            for (int i = 0; i < 100; i++)
            {
                var tree = VisualTreeHelper.GetOpenPopupsForXamlRoot(nav.XamlRoot)
                    .SelectMany(p => Descendants(p.Child)).ToArray();
                var confirm = tree.OfType<Button>().FirstOrDefault(b => b.Content as string == command && b.IsLoaded);
                if (confirm == null) { await Task.Delay(50); continue; }
                prepare(tree);
                await Task.Delay(100);
                Require(confirm.IsEnabled, "Enabled dialog action " + command);
                await Invoke(confirm);
                return;
            }
            throw new InvalidOperationException("Missing dialog action " + command);
        }

        Select(Section.Categories);
        await Invoke(await Ready(first));
        await Invoke(await Ready("online.favorite"));
        await ConfirmDialog("保存", tree =>
            tree.OfType<TextBox>().Single(b => b.Header as string == "或新建文件夹").Text = "航海");
        var collection = await shelf.Collection(new { op = "library" });
        Require(collection.Favorites.Any(f => f.Folder == "航海" && f.Book.Key == "f5_a" && f.Book.Id == "007"),
            "Save to a new folder without losing legacy local favorites");
        await Invoke(await Ready("online.remote"));
        await ConfirmDialog("加入网络收藏", tree =>
            tree.OfType<ComboBox>().Single(b => b.Header as string == "网络收藏文件夹").SelectedIndex = 1);
        await Invoke(await Ready("online.download"));
        await ConfirmDialog("开始下载", tree =>
        {
            var type = tree.OfType<ComboBox>().Single(b => b.Header as string == "下载方式");
            Require(type.SelectedIndex == 0 && type.Items.Count == 2, "Default to chapters and offer a package");
            var chapters = tree.OfType<ListView>().Single(b => b.SelectionMode == ListViewSelectionMode.Multiple);
            type.SelectedIndex = 1;
            Require(chapters.Visibility == Visibility.Collapsed, "Package download replaces chapter selection");
            type.SelectedIndex = 0;
            chapters.SelectedIndex = 1;
        });
        Select(Section.Downloads);
        await Ready("saved.job.0.read");
        await Capture("Downloads");
        Require((await shelf.Collection(new { op = "library" })).Downloads.Single() is
            { Status: "complete", Total: 2, Done: 2, Chapter.Id: "e/2" }, "Download one complete chapter");
        Select(Section.Favorites);
        var filter = (TextBox)await Ready("saved.find");
        filter.Text = "海洋";
        // TextChanged is dispatched after setting Text. The first old
        // card can still be loaded, so wait for the result itself.
        await Observed(() => favoritesQuery == "海洋" && !controls.ContainsKey("saved.item.1") &&
            controls.TryGetValue("saved.item.0", out var found) && found.IsLoaded &&
            Descendants(found).OfType<TextBlock>().Any(t => t.Text == "风眼"), "Filter favorites by tag");
        await Capture("Favorites");
        var orderAfterRead = (ComboBox)await Ready("saved.order");
        orderAfterRead.SelectedIndex = 1;
        await Observed(() => controls.GetValueOrDefault("saved.order") is ComboBox { SelectedIndex: 1 } current &&
            current != orderAfterRead, "Saved reading order has been applied");
        var savedBook = collection.Favorites.First(f => f.Book.Key == "f5_a" && f.Book.Id == "007").Book;
        library.RecordOnline(savedBook, new OnlineChapter("removed", "旧章", "已移除"), 7, 9);
        var missing = library.State.OnlineMarks.First();
        await Invoke(await Ready("saved.item.0.read"));
        var chapterChoice = await Ready("online.chapter.1");
        Require(!here.Reading && !controls.ContainsKey("jump") && !controls.ContainsKey("online.read") &&
            new Library(Review.Temp).State.OnlineMarks.First() == missing,
            "Unmatched favorite progress is retained until a chapter is chosen");
        await Invoke(chapterChoice);
        await Ready("jump");
        Back();
        await Ready("online.read");
        Back();
        await Ready("saved.find");
        var reordered = await shelf.Collection(new { op = "library" });
        Require(reordered.Order == "first" && reordered.Favorites[0].Book.Key == "f5_a",
            "Back waits for the selected book to move to the front");
        await Invoke(await Ready("saved.remote"));
        ((ComboBox)await Ready("saved.remote.folder")).SelectedIndex = 1;
        var remote = await Ready("saved.remote.item.0");
        Require(controls.ContainsKey("saved.remote.sync"), "Sync action available on the selected remote folder");
        await Invoke(remote);
        await Ready("online.read");
        Require(here.Online?.Book is { Key: "f5_a", Id: "007" }, "Remote collection routes to selected work");
        Select(Section.Updates);
        await Invoke(await Ready("saved.check"));
        ((ComboBox)await Ready("saved.update.show")).SelectedIndex = 1;
        await Invoke(await Ready("saved.update.0"));
        await Ready("online.read");
        Require(!library.State.UpdateAlerts && here.Online?.Book is { Key: "f5_a", Id: "007" },
            "Manual checks and update navigation without notification permission");

        // Reopen the actual source store with no source capable of serving this book.
        Select(Section.Home);
        await shelf.Collection(new { op = "clearCache" });
        await shelf.Browse<ShelfState>(new { op = "remove", key = "f5_a" }, change.Token);
        shelf.Dispose();
        sourceSession = null;
        Select(Section.Downloads);
        await Invoke(await Ready("saved.job.0.read"));
        await Ready("jump");
        Require(here.Online?.Offline == true && ((NumberBox)controls["jump"]).Value == 2,
            "Reopened downloaded page with source removed");
        await Capture("OfflineReader");
        await Invoke(await Ready("reader.picture"));
        await Invoke(await Ready("previous"));
        Require(((NumberBox)await Ready("jump")).Value == 1, "Leave the saved page");
        Select(Section.Pictures);
        var bookmark = await Ready("saved.picture.0");
        Require(controls.ContainsKey("saved.picture.0.file"), "Picture can be saved or shared");
        await Invoke(bookmark);
        Require(((NumberBox)await Ready("jump")).Value == 2 && here.Online?.Offline == true,
            "Saved picture returns to the exact offline page");
        Select(Section.Home);
        await Invoke(await Ready("resume"));
        Require(((NumberBox)await Ready("jump")).Value == 2 && here.Online?.Offline == true,
            "Home continues the most recent offline chapter");
        Select(Section.History);
        await Invoke(await Ready("history." + Library.ReaderKey(savedBook)));
        Require(((NumberBox)await Ready("jump")).Value == 2 && here.Online?.Offline == true,
            "History reopens the same chapter without the source");
        Review.Log("PASS Favorites, remote folders, manual update checks, offline history and picture bookmarks");
    }

    private async Task ReviewData(string book)
    {
        var shelf = await OpenShelf();
        var number = (NumberBox)controls["jump"];
        number.Value = 4;
        for (int i = 0; i < 100 && (!number.IsEnabled || library.State.Pages[book] != 3); i++) await Task.Delay(50);
        Require(library.State.Pages[book] == 3 && controls.ContainsKey("reader.preferences"), "Book preferences and backup page");
        var snapshot = await ExportBackup(change.Token);
        var key = library.State.PageKeys[book];
        Select(Section.Settings);
        await Invoke(controls["settings.preferences"]);
        ((ComboBox)controls["prefs.language"]).SelectedIndex = 3;
        Require(nav.Language == "en-US" && (string)((ComboBox)controls["prefs.start"]).Header == "Start page" &&
            search.PlaceholderText == "Search local comics or sources", "Language refreshes the current page and toolbar");
        ((ComboBox)controls["prefs.language"]).SelectedIndex = 1;
        Require(nav.Language == "zh-CN" && new Library(Review.Temp).State.Language == "zh-CN", "Language persists");
        var selected = (ComboBox)controls["prefs.start"];
        selected.SelectedIndex = 2;
        Require(new Library(Review.Temp).Start == Section.Favorites, "Startup choice persists");
        selected.SelectedIndex = 0;
        var mask = (ToggleSwitch)controls["prefs.mask"];
        mask.IsOn = true;
        Cover(true);
        Require(nav.Visibility == Visibility.Collapsed && veil.Visibility == Visibility.Visible && Private,
            "Only the privacy curtain remains visible");
        Cover(false);
        mask.IsOn = false;
        await Capture("Preferences");
        Back();
        await Invoke(controls["settings.backup"]);
        var include = (CheckBox)controls["backup.include.downloads"];
        Require(include.IsChecked == true && controls["backup.password"] is PasswordBox, "WebDAV password stays in a password control");
        await Capture("Backup");
        library.ClearProgress([book]);
        var version = currentReview!;
        var remote = new Backup(snapshot, "\"review\"");
        var pending = version.Merge(remote, data => ConfirmBackup(data, change.Token, remote: true));
        await Invoke(await Confirmation("取消"));
        await pending;
        Require(version.Tag == "" && !library.State.Pages.ContainsKey(book), "Cancelled preview cannot replace a server file");
        var confirm = version.Merge(remote, data => ConfirmBackup(data, change.Token, remote: true));
        var primary = await Confirmation("合并并恢复");
        Require(!library.State.Pages.ContainsKey(book), "Preview does not write positions");
        await Invoke(primary);
        await confirm;
        Require(ReferenceEquals(currentReview, version) && version.Tag == remote.Etag &&
            ReferenceEquals(include, controls["backup.include.downloads"]), "Merged version remains on this form only");
        ((TextBox)controls["backup.url"]).Text = "https://other.invalid/backup.json";
        for (int i = 0; i < 40 && version.Tag != ""; i++) await Task.Delay(50);
        Require(version.Tag == "", "Changing URL revokes merge approval");
        Require(new Library(Review.Temp).State.PageKeys[book] == key, "Restart reads the restored archive page key");
        Select(Section.Home);
        await Invoke(controls["resume"]);
        for (int i = 0; i < 100 && (!controls.TryGetValue("jump", out var control) || !control.IsEnabled); i++) await Task.Delay(50);
        Require(here.Book == book && ((NumberBox)controls["jump"]).Value == 4, "Resume restored chapter at page four");
        await Capture("RestoredPage");

        static IEnumerable<DependencyObject> Children(DependencyObject node)
        {
            yield return node;
            for (int i = 0; i < VisualTreeHelper.GetChildrenCount(node); i++)
                foreach (var child in Children(VisualTreeHelper.GetChild(node, i))) yield return child;
        }
        async Task<Button> Confirmation(string command)
        {
            for (int i = 0; i < 120; i++)
            {
                var result = VisualTreeHelper.GetOpenPopupsForXamlRoot(nav.XamlRoot)
                    .SelectMany(p => Children(p.Child)).OfType<Button>()
                    .FirstOrDefault(b => b.Content as string == command && b.IsLoaded && b.IsEnabled);
                if (result != null) return result;
                await Task.Delay(50);
            }
            throw new InvalidOperationException("Restore preview not found");
        }
    }

    private async Task ReviewLocalReading()
    {
        var source = Path.Combine(AppContext.BaseDirectory, "chapters.cbz");
        var book = Path.GetFileName(source);
        async Task WaitForPage(uint index)
        {
            for (int i = 0; i < 80 && (!controls["jump"].IsEnabled ||
                library.State.Pages.GetValueOrDefault(book, uint.MaxValue) != index); i++) await Task.Delay(100);
            Require(controls["jump"].IsEnabled && library.State.Pages.GetValueOrDefault(book, uint.MaxValue) == index,
                    $"CBZ page {index + 1}");
        }
        await Import(source);
        await WaitForPage(0);
        // Make just the temporary imported copy unavailable between page turns.
        var copy = library.FileFor(book);
        File.Move(copy, copy + ".away");
        try
        {
            await Invoke(controls["next"]);
            for (int i = 0; i < 80 && !controls.ContainsKey("retry"); i++) await Task.Delay(100);
            Require(controls.ContainsKey("retry") && library.State.Pages[book] == 0, "Failed page keeps old progress");
        }
        finally { File.Move(copy + ".away", copy); }
        await Invoke(controls["retry"]);
        await WaitForPage(1);
        ((ComboBox)controls["chapter"]).SelectedIndex = 1;
        await WaitForPage(2);
        AppWindow.Resize(new(860, 780));
        await Task.Delay(400);
        Select(Section.Home);
        await Invoke(controls["resume"]);
        await WaitForPage(2);
        await Capture("Chapter");
        Require(library.State.PageKeys[book] == "卷二/第10话/2.png", "Stable page key");
        await ReviewData(book);
        ((NumberBox)controls["jump"]).Value = 3;
        await WaitForPage(2);
        ((ComboBox)controls["mode"]).SelectedIndex = (int)ReaderMode.Spread;
        await WaitForPage(2);
        await Invoke(controls["previous"]);
        await WaitForPage(0);
        ((ComboBox)controls["mode"]).SelectedIndex = (int)ReaderMode.Scroll;
        await WaitForPage(0);
        ((NumberBox)controls["jump"]).Value = 3;
        await WaitForPage(2);
        foreach (var mode in new[] { ReaderMode.Scroll, ReaderMode.Single })
        {
            ((ComboBox)controls["mode"]).SelectedIndex = (int)mode;
            await WaitForPage(2);
            foreach (var direction in new[] { ReaderDirection.RightToLeft, ReaderDirection.TopToBottom, ReaderDirection.LeftToRight })
            {
                ((ComboBox)controls["direction"]).SelectedIndex = (int)direction;
                await WaitForPage(2);
                Require(library.State.Mode == mode && library.State.Direction == direction, $"{mode} {direction}");
                if (mode != ReaderMode.Scroll) continue;
                await Task.Delay(250);
                var viewport = reviewViewport ?? throw new InvalidOperationException("No reader viewport");
                if (direction == ReaderDirection.TopToBottom)
                    viewport.ChangeView(null, viewport.ScrollableHeight, null, true);
                else
                    viewport.ChangeView(direction == ReaderDirection.RightToLeft ? 0 : viewport.ScrollableWidth, null, null, true);
                await WaitForPage(3);
                if (direction == ReaderDirection.TopToBottom) await Capture("Scrolled");
                ((NumberBox)controls["jump"]).Value = 3;
                await WaitForPage(2);
            }
        }
        Select(Section.Settings);
        await Invoke(controls["add.daily"]);
        await Invoke(controls["add.rank"]);
        const string grant = "grant.";
        string original = controls.Keys.Single(id => id.StartsWith(grant + "local.rank.", StringComparison.Ordinal))[grant.Length..];
        ((ToggleSwitch)controls[grant + original]).IsOn = true;
        await Invoke(controls["copy." + original]);
        var ranks = controls.Keys.Where(id => id.StartsWith(grant + "local.rank.", StringComparison.Ordinal))
            .Select(id => id[grant.Length..]).ToArray();
        Require(ranks.Length == 2, "Two editable local rankings");
        var first = original;
        var second = ranks.Single(id => id != first);
        var access = (ToggleSwitch)controls[grant + second];
        Require(!access.IsOn && ((ToggleSwitch)controls[grant + first]).IsOn, "Duplicated rankings start without grants");
        access.IsOn = true;
        ((ComboBox)controls["source." + second]).SelectedIndex = (int)LocalSource.History;
        Require(!access.IsOn, "Changing source clears the old grant");
        ((ComboBox)controls["view." + second]).SelectedIndex = 1;
        access.IsOn = true;
        await Invoke(controls["save"]);
        bool HasBook(string id) => controls.ContainsKey(id + ".book." + book);
        Require(library.State.Feeds.Length == 3 && !HasBook(HomeFeed.Daily) && HasBook(first) && HasBook(second),
                "Only granted modules list the book");
        // Keep both real buttons mounted while the saved instance changes.
        var previous = library.State.Feeds;
        library.Configure(library.State.Layout, previous.Select(feed => feed.Id == first ? feed.WithGrant(false) : feed).ToArray());
        await Invoke(controls[first + ".book." + book]);
        Require(here.Book == null, "A stale ranking card cannot use a revoked grant");
        await Invoke(controls[second + ".book." + book]);
        Require(here.Book == book, "The sibling ranking remains usable");
        library.Configure(library.State.Layout, previous);
        Back();
        await Invoke(controls["edit." + first]);
        ((ToggleSwitch)controls[grant + first]).IsOn = false;
        await Invoke(controls["save"]);
        Require(!HasBook(first) && HasBook(second) && library.State.Feeds.Single(f => f.Id == second).View == FeedView.List,
                "Second ranking keeps its source, view and grant");
        await ReviewCarousel(first);
        library.Configure(null);
        library.Remove(book);
        Require(File.Exists(source) && !library.History.Any(h => h.Local == book), "Removed copy only");
        AppWindow.Resize(new(1120, 860));
    }

    private async Task ReviewCarousel(string ranking)
    {
        Select(Section.Settings);
        var other = await library.ImportAsync(Review.Comic("横向书架", false), PdfSource.Valid, change.Token);
        foreach (string id in new[] { HomeFeed.Daily, ranking })
        {
            ((ComboBox)controls["view." + id]).SelectedIndex = (int)FeedView.Carousel;
            ((ToggleSwitch)controls["grant." + id]).IsOn = true;
        }
        await Invoke(controls["save"]);
        var daily = (FlipView)controls["carousel." + HomeFeed.Daily];
        var rank = (FlipView)controls["carousel." + ranking];
        var pager = (PipsPager)controls["pager." + HomeFeed.Daily];
        daily.StartBringIntoView();
        pager.SelectedPageIndex = 1;
        await Task.Delay(600);
        Require(daily.SelectedIndex == 1 && rank.SelectedIndex == 0, "Independent carousel selection");
        await Invoke((Button)daily.SelectedItem);
        Require(here.Book != null && !here.Reading, "Carousel opens the selected book");
        var opened = here.Book;
        Back();
        await Task.Delay(400);
        var restored = (FlipView)controls["carousel." + HomeFeed.Daily];
        Require(ReferenceEquals(restored.SelectedItem, controls[HomeFeed.Daily + ".book." + opened]),
                "Carousel returns to the same book");
        Select(Section.Settings);
        await Task.Delay(250);
        library.Remove(other);
    }

    private async void RunReview()
    {
        try
        {
            Review.Log("Navigation view loaded");
            if (Environment.GetCommandLineArgs().Contains("--contrast"))
            {
                await ReviewContrast();
                return;
            }
            AppWindow.Resize(new(1120, 860));
            await Capture("Empty");
            Require(library.Books.Length == 0, "No sample titles");
            Require(controls.ContainsKey("folder"), "Folder picker entry on empty shelf");
            var invalid = Path.Combine(Review.Temp, "损坏.pdf");
            File.WriteAllText(invalid, "invalid");
            try { await Import(invalid); throw new InvalidOperationException("Accepted invalid PDF"); }
            catch (InvalidDataException) { Require(library.Books.Length == 0, "Damaged PDF rejected"); }
            await ReviewLocalReading();
            var a = Review.Comic("远行", false);
            var b = Review.Comic("雾港旧事", true);
            await Import(a);
            for (int i = 0; i < 80 && !controls["next"].IsEnabled; i++) await Task.Delay(100);
            Require(controls["next"].IsEnabled, "PDF has two pages");
            await Invoke(controls["next"]);
            await Capture("Page");
            Require(library.State.Pages["远行.pdf"] == 1, "Page two saved");
            await Invoke(controls["zoom"]);
            Require(reviewViewport?.ZoomFactor > 1, "Zoomed in");
            await Invoke(controls["fit"]);
            Require(reviewViewport?.ZoomFactor == 1, "Fit page restored");
            reviewViewport = null;
            Back();
            await Invoke(controls["star"]);
            Require(library.Favorites.Single() == "远行.pdf", "Favorite");
            await Import(b);
            await Task.Delay(800);
            Select(Section.Home);
            nav.IsPaneOpen = true;
            await Capture("Home");
            var button = controls["book.雾港旧事.pdf"];
            var menu = (MenuFlyout)button.ContextFlyout;
            menu.ShowAt(button);
            await Task.Delay(500);
            await Invoke((MenuFlyoutItem)menu.Items[1]);
            menu.Hide();
            Require(library.Favorites.Count() == 2, "Context menu favorite");
            Find("远行");
            await Capture("Search");
            Require(controls.ContainsKey("book.远行.pdf") && !controls.ContainsKey("book.雾港旧事.pdf"), "Filter one book");
            await Invoke(controls["book.远行.pdf"]);
            Require(here.Book == "远行.pdf", "Open result");
            await CheckEscape();
            Require(here.Query == "远行" && here.Book == null, "Restore search");
            Find("");
            await ReviewSources();
            foreach (Section section in Enum.GetValues<Section>()) Select(section);
            Select(Section.Settings);
            nav.RequestedTheme = ElementTheme.Dark;
            AppWindow.Resize(new(560, 680));
            nav.IsPaneOpen = false;
            await Capture("NarrowSettings");
            Require(nav.DisplayMode != NavigationViewDisplayMode.Expanded, "Collapsed pane");
            Require(nav.KeyboardAccelerators.Count >= 4, "Registered keyboard commands");
            var ids = Library.Modules.Select(m => m.Id).ToArray();
            library.Configure(new(1, ids, ids));
            Select(Section.Home);
            Require(!controls.ContainsKey("shortcut.Local") && !controls.ContainsKey("resume"), "Hide both modules");
            Select(Section.Local);
            await Capture("Local");
            library.Close(new(20, 60, 560, 680), Section.Local);
            var restart = new Library(Review.Temp);
            Require(restart.Favorites.Count() == 2 && restart.State.Pages["远行.pdf"] == 1 &&
                    restart.State.Selected == Section.Local && restart.State.Bounds?.Width == 560, "Reopen state");
            if (Environment.GetEnvironmentVariable("RUNNER_ENVIRONMENT") == "github-hosted")
            {
                library.Close(new(20, 60, 800, 720), Section.Home);
                string snapshot = Path.Combine(Review.Results, "..", "Restore");
                Directory.CreateDirectory(Path.Combine(snapshot, "Books"));
                foreach (var book in library.Books)
                    File.Copy(library.FileFor(book), Path.Combine(snapshot, "Books", book), true);
                File.Copy(Path.Combine(Review.Temp, "Library.json"), Path.Combine(snapshot, "Library.json"), true);
            }
            Finish("PASS Windows");
        }
        catch (Exception e) { Review.Fail(e); }
    }
}
#endif
