using ReVenera;
using System.Runtime.InteropServices;

if (args.Length != 2) throw new ArgumentException("Checks <HomeSamples directory> <results.json>");
Console.WriteLine($"Native bridge {RuntimeInformation.OSDescription} {RuntimeInformation.ProcessArchitecture}");

static void Check(bool result)
{
    if (!result) throw new InvalidOperationException("Unexpected reader state");
}

static void Reject<T>(Action test) where T : Exception
{
    try { test(); }
    catch (T) { return; }
    throw new InvalidOperationException("Expected " + typeof(T).Name);
}

Slot[] slots = [new("local.a"), new("local.b", true), new("local.c")];
Check(Layout.Visible(slots).SequenceEqual(["local.a", "local.c"]));
Check(Layout.Visible(slots, new Placement(1, ["local.c", "local.b", "local.a"], ["local.c"]))
    .SequenceEqual(["local.b", "local.a"]));
Reject<InvalidDataException>(() => Layout.Visible([new("bad")]));
Reject<InvalidDataException>(() => Layout.Visible([slots[0], slots[0]]));
Reject<InvalidDataException>(() => Layout.Visible([new("a." + new string('x', 65536))]));
Reject<InvalidDataException>(() => Layout.Visible(slots, new Placement(2, [], [])));
Reject<OperationCanceledException>(() => Layout.Visible(slots, token: new CancellationToken(true)));
Parallel.For(0, 128, _ => Check(Layout.Visible(slots).Length == 2));
new Replay(args[0]).Run(args[1]);
var root = Directory.CreateTempSubdirectory();
try
{
    var dir = Path.Combine(root.FullName, "Shelf");
    var source = Path.Combine(root.FullName, "远行.pdf");
    File.WriteAllText(source, "original");
    var library = new Library(dir);
    Check(!library.Books.Any() && !library.History.Any() && !library.Favorites.Any());
    Task<bool> Valid(string file) => Task.FromResult(File.ReadAllText(file) == "original");
    Task Import(Func<string, Task<bool>> validate, CancellationToken token = default) =>
        library.ImportAsync(source, validate, token);

    using var cancellation = new CancellationTokenSource();
    Reject<OperationCanceledException>(() => Import(file =>
    {
        cancellation.Cancel();
        return Valid(file);
    }, cancellation.Token).GetAwaiter().GetResult());
    Reject<UnauthorizedAccessException>(() => Import(_ => throw new UnauthorizedAccessException()).GetAwaiter().GetResult());
    Reject<InvalidDataException>(() => Import(_ => Task.FromResult(false)).GetAwaiter().GetResult());
    Check(!Directory.EnumerateFiles(Path.Combine(dir, "Books")).Any());
    string name = await library.ImportAsync(source, Valid, default);
    File.WriteAllText(source, "different");
    Reject<IOException>(() => Import(Valid).GetAwaiter().GetResult());
    Check(File.ReadAllText(library.FileFor(name)) == "original" && File.ReadAllText(source) == "different");
    Reject<FileNotFoundException>(() => library.FileFor("../远行.pdf"));
    Check(library.Search("远").Single() == name && !library.Search("不存在").Any());
    library.Toggle(name);
    library.Record(name, 7);
    library.Record(name, 1);
    string[] modules = Library.Modules.Select(slot => slot.Id).Reverse().ToArray();
    library.Configure(new Placement(1, modules, modules));
    var bounds = new WindowBounds(-1600, -400, 3030, 240);
    library.Close(bounds, Section.Favorites);
    var restart = new Library(dir);
    Check(restart.State.Pages[name] == 1 && restart.History.Single() == name && restart.Favorites.Single() == name);
    Check(restart.State.Selected == Section.Favorites && restart.State.Bounds == bounds);
    Check(bounds.In(new(0, 0, 1920, 1080)) == new WindowBounds(0, 0, 1920, 420));
    Check(Layout.Visible(Library.Modules, restart.State.Layout).Length == 0);
    restart.Configure(null);
    Check(Layout.Visible(Library.Modules, restart.State.Layout).Length == 2);
    File.Delete(library.FileFor(name));
    Check(!new Library(dir).History.Any());
    foreach (string data in new[] { "{", "{\"Version\":2}", "{\"Pages\":null}", "{\"Layout\":{}}" })
    {
        var json = Path.Combine(dir, "Library.json");
        File.WriteAllText(json, data);
        var protectedLibrary = new Library(dir);
        Check(protectedLibrary.ReadOnly);
        Reject<InvalidDataException>(() => protectedLibrary.Close(bounds, Section.Local));
        Check(File.ReadAllText(json) == data);
    }
    Console.WriteLine("Library: cancel, denial, corruption, duplicates, restart, layout and window bounds passed");
}
finally { root.Delete(true); }
