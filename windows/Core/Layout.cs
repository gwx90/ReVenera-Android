using System.Runtime.InteropServices;
using System.Text.Json;

namespace ReVenera;

internal sealed record Slot(string Id, bool Hidden = false);
internal enum LayoutChange { Hide, Show, Move, Add, Copy, Remove }
internal sealed record Placement(int SchemaVersion, string[] OrderedIds, string[] HiddenIds)
{
    internal bool Valid(IEnumerable<string> expected) =>
        SharedRules.Call<bool>(new { op = "layoutValid", saved = this, expected });

    internal bool CanAdd(string id, bool repeatable = false) =>
        SharedRules.Call<bool>(new { op = "canAdd", saved = this, id, repeatable });

    internal Placement Edit(LayoutChange change, string id, IEnumerable<string> removable, string target = "") =>
        SharedRules.Call<Placement>(new { op = "edit", saved = this, removable, change = change.ToString(), id, target });
}

internal static partial class Layout
{
    internal static Placement Default(Slot[] entries) => SharedRules.Call<Placement>(new { op = "layoutDefault", entries });

    [LibraryImport("revenera_windows", EntryPoint = "rv_layout_v1")]
    [DefaultDllImportSearchPaths(DllImportSearchPath.AssemblyDirectory | DllImportSearchPath.System32)]
    private static unsafe partial int Resolve(byte* json, nuint size, byte* output, nuint capacity);

    internal static unsafe string[] Visible(Slot[] entries, Placement? saved = null, CancellationToken token = default)
    {
        token.ThrowIfCancellationRequested();
        var bytes = JsonSerializer.SerializeToUtf8Bytes(new { entries, saved }, JsonSerializerOptions.Web);
        fixed (byte* input = bytes)
        {
            var count = Resolve(input, (nuint)bytes.Length, null, 0);
            if (count <= 0 || count > 65536)
                throw new InvalidDataException(count switch
                {
                    -1 => "布局格式无效或超过 64 KB。",
                    -2 => "模块标识无效。",
                    -3 => "同一模块实例重复注册。",
                    -5 => "布局版本过新，原文件已保留。",
                    _ => "无法解析首页布局。"
                });
            token.ThrowIfCancellationRequested();
            byte[] result = new byte[count];
            fixed (byte* output = result)
                if (Resolve(input, (nuint)bytes.Length, output, (nuint)count) != count)
                    throw new InvalidDataException("布局计算返回了不同长度。");
            token.ThrowIfCancellationRequested();
            return JsonSerializer.Deserialize<string[]>(result) ?? throw new InvalidDataException();
        }
    }
}
