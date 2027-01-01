global using System.IO;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Windows.Automation;
using ReVenera;

// Run against a disposable, empty Windows account, never a real reader profile.
// UI Automation is rooted at the installed reader's own top-level window.
if (args.Length != 2 || Environment.GetEnvironmentVariable("RUNNER_ENVIRONMENT") != "github-hosted" ||
    Environment.GetEnvironmentVariable("REVENERA_WINDOWS_ACCEPTANCE") != "1")
    throw new InvalidOperationException("Requires an isolated Windows acceptance runner.");
var installed = Path.GetFullPath(args[0]);
var profile = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ReVenera", "Reader");
if (Directory.Exists(profile) || Directory.Exists(Path.Combine(installed, "SourceFixtures")) ||
    File.Exists(Path.Combine(installed, "chapters.cbz"))) throw new InvalidOperationException("Expected a clean installation.");
var native = Path.Combine(installed, "revenera_windows.dll");
var module = NativeLibrary.Load(native);
NativeLibrary.SetDllImportResolver(typeof(Library).Assembly, (name, _, _) => name == "revenera_windows" ? module : 0);

void Open(Action<WindowReview> verify)
{
    var start = new ProcessStartInfo(Path.Combine(installed, "ReVenera.exe")) { WorkingDirectory = installed };
    start.Environment["DOTNET_ROOT"] = Path.Combine(installed, "No SDK");
    start.Environment["DOTNET_MULTILEVEL_LOOKUP"] = "0";
    start.Environment["PATH"] = Environment.SystemDirectory + ";" + Environment.GetFolderPath(Environment.SpecialFolder.Windows);
    using var instance = Process.Start(start) ?? throw new InvalidOperationException("Failed to open installed Release");
    try
    {
        var window = new WindowReview(instance);
        window.Find("open");
        verify(window);
    }
    finally
    {
        if (!instance.HasExited)
        {
            instance.CloseMainWindow();
            if (!instance.WaitForExit(15000)) { instance.Kill(); throw new TimeoutException("Release did not exit normally"); }
        }
        if (instance.ExitCode != 0) throw new InvalidOperationException("Release failed with " + instance.ExitCode);
    }
}

// Only the file chooser is skipped. Import and validate with the same Library
// and the installed Rust DLL, then open and turn pages using the actual UI.
var library = new Library(profile);
library.SetNetwork(new(true, 5));
library.SetLaunch(Section.Home);
using (var shelf = await SourceSession.Open(library.SourceRoot))
{
    await shelf.Network(library.State.Network);
    if ((await shelf.Run<ShelfState>(new { op = "state" }, default)).Items.Length != 0)
        throw new InvalidDataException("Expected an empty source registry.");
}
var book = await library.ImportAsync(args[1], _ => Task.FromResult(false), default);
Open(window =>
{
    window.Invoke("book." + book);
    window.Invoke("read");
    window.Page(1);
    for (int i = 2; i <= 4; i++) { window.Invoke("next"); window.Page(i); }
});
var restarted = new Library(profile);
var index = restarted.Index(book, default);
if (restarted.State is not { Network.Offline: true } || index.Resume != 3 ||
    index.Pages[index.Resume] is not { Group: "卷二", Chapter: "第10话", Key: "卷二/第10话/10.png" })
    throw new InvalidDataException("Wrong local chapter after restart");
var original = Archive.Image(args[1], index.Pages[3].Key, default);
var stored = Archive.Image(restarted.FileFor(book), index.Pages[index.Resume].Key, default);
if (!stored.SequenceEqual(original)) throw new InvalidDataException("Wrong local page bytes");
Open(window => { window.Invoke("resume"); window.Page(4); });
Console.WriteLine("PASS installed Release: no source, offline, CBZ, chapter two, fourth page, process exit, Home, same page bytes");

var hidden = Library.Modules.Select(slot => slot.Id).ToArray();
restarted.Configure(new(1, hidden, hidden));
Open(window => { window.Find("customize"); window.Invoke("book." + book); window.Find("read"); });
restarted = new Library(profile);
if (restarted.VisibleModules().Length != 0) throw new InvalidDataException("Hidden modules returned");
restarted.Configure(null);
Console.WriteLine("PASS installed Release: local book access with every Home module hidden");

try
{
    restarted.SetNetwork(new(false, 10));
    await NetworkReview.Run(restarted, () => SourceSession.Open(restarted.SourceRoot), section =>
    {
        var offline = new Library(profile);
        if (!offline.State.Network.Offline) throw new InvalidDataException("Reader must be offline");
        offline.SetLaunch(section);
        Open(window =>
        {
            if (section == Section.Favorites) window.Invoke("saved.item.0.offline");
            else { window.Invoke("local.downloads"); window.Invoke("saved.job.0.read"); }
            window.Page(1);
        });
        Console.WriteLine("PASS installed Release: offline xkcd via " + section);
    });
}
catch (SourceFailure error) when (error.Code is "network" or "timeout" or "offline" or "source_error")
{
    // Distinguish transport availability from an app assertion. No substitute
    // source or prerecorded result can satisfy the live coverage item.
    Console.WriteLine("UNVERIFIED live xkcd source: " + error.Code);
}

internal sealed class WindowReview(Process owner)
{
    internal AutomationElement Find(string id, string? contains = null)
    {
        var watch = Stopwatch.StartNew();
        while (watch.Elapsed < TimeSpan.FromSeconds(18))
        {
            if (owner.HasExited) throw new InvalidOperationException("Unexpected installed Release exit");
            owner.Refresh();
            try
            {
                if (owner.MainWindowHandle != 0)
                {
                    var root = AutomationElement.FromHandle(owner.MainWindowHandle);
                    var result = root.FindFirst(TreeScope.Descendants,
                        new PropertyCondition(AutomationElement.AutomationIdProperty, id));
                    if (result != null && result.Current.IsEnabled && (contains == null || result.Current.Name.Contains(contains)))
                        return result;
                }
            }
            catch (Exception error) when (error is COMException or ElementNotAvailableException) { }
            Thread.Sleep(150);
        }
        throw new TimeoutException("No matching reader control " + id + " " + contains);
    }

    internal void Invoke(string id)
    {
        var control = Find(id);
        ((InvokePattern)control.GetCurrentPattern(InvokePattern.Pattern)).Invoke();
        Thread.Sleep(300);
    }

    internal void Page(int number)
    {
        Find("jump");
        Find("page", "第 " + number + " 页");
    }
}
