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
using Windows.Graphics.Imaging;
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
        if (name == "NarrowSettings")
        {
            Require(search.TransformToVisual(nav).TransformPoint(default).X >= 96, "Search clears pane buttons");
            var background = pixels.ToArray();
            int index = (view.PixelWidth * (view.PixelHeight - 16) + 24) * 4;
            Require(background[index] < 128 && background[index + 3] == 255, "Dark theme has a solid dark background");
        }
        if (view.PixelWidth < 360 || view.PixelHeight < 360) throw new InvalidOperationException("Missing window");
        using var file = File.Create(Path.Combine(Review.Results, name + ".png")).AsRandomAccessStream();
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, file);
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied, (uint)view.PixelWidth,
                             (uint)view.PixelHeight, 96, 96, pixels.ToArray());
        await encoder.FlushAsync();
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
        {
            Review.Log("No app keyboard focus in runner session");
            Back();
            return;
        }
        Require(PostKey(target, 0x0100, 0x1b, 0x10001) != 0 &&
                PostKey(target, 0x0101, 0x1b, unchecked((int)0xc0010001)) != 0, "Posted Esc to this window");
        await Task.Delay(450);
        Require(here.Book == null && here.Query == "远行", "Esc restored the filtered list");
        Require(ReferenceEquals(FocusManager.GetFocusedElement(nav.XamlRoot), controls["book.远行.pdf"]), "Focus returned to the selected title");
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ContrastState
    {
        internal uint Size;
        internal uint Flags;
        internal nint Scheme;
    }

    [LibraryImport("user32.dll", EntryPoint = "SystemParametersInfoW")]
    private static partial int Contrast(uint action, uint size, ref ContrastState state, uint notify);

    private async Task CheckContrast()
    {
        // Never change a developer's desktop. This test is limited to ephemeral hosted CI.
        if (Environment.GetEnvironmentVariable("RUNNER_ENVIRONMENT") != "github-hosted" ||
            Environment.GetEnvironmentVariable("GITHUB_ACTIONS") != "true") return;
        nav.RequestedTheme = ElementTheme.Default;
        var state = new ContrastState { Size = (uint)Marshal.SizeOf<ContrastState>() };
        const uint get = 0x0042, set = 0x0043, on = 1, broadcast = 2;
        if (Contrast(get, state.Size, ref state, 0) == 0) { Review.Log("No contrast settings available"); return; }
        var original = state.Flags;
        state.Flags |= on;
        state.Scheme = 0;
        // Use the existing contrast scheme. No write to the user's profile.
        if (Contrast(set, state.Size, ref state, broadcast) == 0) { Review.Log("Cannot switch contrast theme"); return; }
        try
        {
            var settings = new Windows.UI.ViewManagement.AccessibilitySettings();
            for (int i = 0; i < 20 && !settings.HighContrast; i++) await Task.Delay(100);
            if (!settings.HighContrast) { Review.Log("Contrast theme unavailable in session"); return; }
            Require(controls.ContainsKey("book.远行.pdf"), "High contrast preserves book controls");
            await Capture("Contrast");
        }
        finally
        {
            state.Flags = original;
            Require(Contrast(set, state.Size, ref state, broadcast) != 0, "Restored contrast settings");
            // Returning from SPI does not mean XAML has processed the theme change.
            var restored = new Windows.UI.ViewManagement.AccessibilitySettings();
            for (int i = 0; i < 30 && restored.HighContrast != ((original & on) != 0); i++) await Task.Delay(100);
            Require(restored.HighContrast == ((original & on) != 0), "Theme restored before close");
            await Task.Delay(1800);
        }
    }

    private async void RunReview()
    {
        try
        {
            Review.Log("Navigation view loaded");
            AppWindow.Resize(new(1120, 860));
            await Capture("Empty");
            Require(library.Books.Length == 0, "No sample titles");
            var a = Review.Comic("远行", false);
            var b = Review.Comic("雾港旧事", true);
            await Import(a);
            for (int i = 0; i < 80 && !controls["next"].IsEnabled; i++) await Task.Delay(100);
            Require(controls["next"].IsEnabled, "PDF has two pages");
            await Invoke(controls["next"]);
            await Capture("Page");
            Require(library.State.Pages["远行.pdf"] == 1, "Page two saved");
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
            foreach (Section section in Enum.GetValues<Section>()) Select(section);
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
            await CheckContrast();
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
            Close();
            Directory.Delete(Review.Temp, true);
            Review.Log("PASS Windows");

        }
        catch (Exception e) { Review.Fail(e); }
    }
}
#endif
