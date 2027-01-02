using System.Runtime.InteropServices;
using System.Text.Json;

namespace ReVenera;

// Synchronous, immutable snapshots. Most replies fit in the stack buffer;
// only a longer layout needs another call. Rust never retains either pointer.
internal static partial class SharedRules
{
    [LibraryImport("revenera_windows", EntryPoint = "rv_rules_v1")]
    [DefaultDllImportSearchPaths(DllImportSearchPath.AssemblyDirectory | DllImportSearchPath.System32)]
    private static unsafe partial int Run(byte* json, nuint size, byte* output, nuint capacity);

    internal static unsafe T Call<T>(object request, int maximum = 65536)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(request, JsonSerializerOptions.Web);
        fixed (byte* input = bytes)
        {
            const int capacity = 256;
            byte* small = stackalloc byte[capacity];
            int count = Run(input, (nuint)bytes.Length, small, capacity);
            if (count <= 0 || count > maximum) throw new InvalidDataException("无法读取布局或阅读数据。");
            if (count <= capacity)
                return JsonSerializer.Deserialize<T>(new ReadOnlySpan<byte>(small, count), JsonSerializerOptions.Web)!;
            var result = new byte[count];
            fixed (byte* output = result)
                if (Run(input, (nuint)bytes.Length, output, (nuint)count) != count)
                    throw new InvalidDataException("共享核心返回了不同长度。");
            return JsonSerializer.Deserialize<T>(result, JsonSerializerOptions.Web)!;
        }
    }
}
