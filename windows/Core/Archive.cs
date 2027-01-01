using System.Runtime.InteropServices;
using System.Text.Json;

namespace ReVenera;

internal sealed record ComicPage(string Key, string Group, string Chapter)
{
    public string Label => string.Join(" · ", new[] { Group, Chapter }.Where(s => !string.IsNullOrWhiteSpace(s)));
}
internal sealed record ComicIndex(string Title, string Cover, uint Resume, ComicPage[] Pages, bool Missing = false)
{
    // The reader, PDF backend and old preferences all use zero-based absolute pages.
    public IEnumerable<int> Chapters => Enumerable.Range(0, Pages.Length)
        .Where(i => i == 0 || Pages[i].Group != Pages[i - 1].Group || Pages[i].Chapter != Pages[i - 1].Chapter);
}

internal static partial class Archive
{
    [LibraryImport("revenera_windows", EntryPoint = "rv_comic_v1")]
    [DefaultDllImportSearchPaths(DllImportSearchPath.AssemblyDirectory | DllImportSearchPath.System32)]
    private static unsafe partial int Read(byte* json, nuint length, out nint data);

    [LibraryImport("revenera_windows", EntryPoint = "rv_free_comic_v1")]
    [DefaultDllImportSearchPaths(DllImportSearchPath.AssemblyDirectory | DllImportSearchPath.System32)]
    private static partial void Free(nint data, int length);

    private static unsafe byte[] Request(object request, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var json = JsonSerializer.SerializeToUtf8Bytes(request, JsonSerializerOptions.Web);
        fixed (byte* input = json)
        {
            int length = Read(input, (nuint)json.Length, out var data);
            if (length <= 0 || data == 0)
                throw new InvalidDataException(length switch
                {
                    -2 => "无法读取漫画，请检查文件和访问权限。",
                    -3 => "压缩包无法打开，请检查文件是否损坏或加密。",
                    -5 => "页面图片已损坏或格式不受支持。",
                    -6 => "漫画超出文件大小、页数或图像容量限制。",
                    -7 => "找不到此页，请检查书库副本。",
                    _ => "无法读取漫画，请检查文件后重试。"
                });
            try
            {
                token.ThrowIfCancellationRequested();
                return new ReadOnlySpan<byte>((void*)data, length).ToArray();
            }
            finally { Free(data, length); }
        }
    }

    public static ComicIndex Index(string path, bool verify, string key, uint fallback, CancellationToken token)
    {
        var json = Request(new { action = "index", path, verify, key, fallback }, token);
        var index = JsonSerializer.Deserialize<ComicIndex>(json, JsonSerializerOptions.Web);
        if (index is not { Pages.Length: > 0 } || index.Resume >= index.Pages.Length)
            throw new InvalidDataException("漫画没有可阅读的页面。");
        return index;
    }

    public static void FromFolder(string path, string destination, CancellationToken token) =>
        Request(new { action = "folder", path, destination }, token);

    public static byte[] Image(string path, string key, CancellationToken token) =>
        Request(new { action = "page", path, key }, token);
}
