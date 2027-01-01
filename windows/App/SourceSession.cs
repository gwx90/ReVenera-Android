using System.Security.Cryptography;
using Windows.Security.Cryptography;
using Windows.Security.Cryptography.DataProtection;

namespace ReVenera;

internal static class SourceSession
{
#if DIRECT_SOURCES
    internal const bool External = true;
#else
    internal const bool External = false;
#endif

    // The shelf never receives a path to a plaintext credential or a reusable
    // Windows secret. Losing the user's protection key must not overwrite it.
    private static async Task<byte[]> ReadKey(string path)
    {
        try
        {
            if (!File.Exists(path))
            {
                var encrypted = await new DataProtectionProvider("LOCAL=user")
                    .ProtectAsync(CryptographicBuffer.GenerateRandom(32));
                CryptographicBuffer.CopyToByteArray(encrypted, out var bytes);
                string temp = path + "." + Guid.NewGuid().ToString("N");
                try
                {
                    await File.WriteAllBytesAsync(temp, bytes);
                    try { File.Move(temp, path); }
                    catch (IOException) when (File.Exists(path)) { } // A second instance won.
                }
                finally { File.Delete(temp); }
            }
            if (new FileInfo(path).Length is <= 0 or > 16384) return [];
            var sealedKey = CryptographicBuffer.CreateFromByteArray(await File.ReadAllBytesAsync(path));
            var plain = await new DataProtectionProvider().UnprotectAsync(sealedKey);
            if (plain.Length != 32) return [];
            CryptographicBuffer.CopyToByteArray(plain, out var key);
            return key;
        }
        catch (Exception) { return []; } // Fall back to a visible, memory-only session.
    }

    internal static async Task<SourceShelf> Open(string root)
    {
        Directory.CreateDirectory(root);
        var key = await ReadKey(Path.Combine(root, "Vault.dpapi"));
        try { return new SourceShelf(root, External, key); }
        finally { CryptographicOperations.ZeroMemory(key); }
    }
}
