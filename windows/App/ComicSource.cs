using Microsoft.UI.Xaml.Media.Imaging;
using System.Runtime.InteropServices.WindowsRuntime;
using Windows.Graphics.Imaging;

namespace ReVenera;

internal static class ComicSource
{
    // Bounded background work keeps several shelf modules from decompressing
    // large archives in parallel. Thumbnails never replace the reader's source.
    private static readonly SemaphoreSlim gate = new(2);

    internal static async Task<WriteableBitmap> Render(string path, string? key, CancellationToken token)
    {
        await gate.WaitAsync(token);
        try
        {
            var bytes = await Task.Run(() =>
            {
                var entry = key ?? Archive.Index(path, false, "", 0, token).Cover;
                return Archive.Image(path, entry, token);
            }, token);
            token.ThrowIfCancellationRequested();
            using var stream = new MemoryStream(bytes).AsRandomAccessStream();
            var decoder = await BitmapDecoder.CreateAsync(stream);
            token.ThrowIfCancellationRequested();
            double scale = Math.Min(1, Math.Min((key == null ? 480.0 : 4096.0) / decoder.PixelWidth,
                                                (key == null ? 640.0 : 4096.0) / decoder.PixelHeight));
            int width = Math.Max(1, (int)(decoder.PixelWidth * scale));
            int height = Math.Max(1, (int)(decoder.PixelHeight * scale));
            var pixels = await decoder.GetPixelDataAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied,
                new BitmapTransform { ScaledWidth = (uint)width, ScaledHeight = (uint)height },
                ExifOrientationMode.IgnoreExifOrientation, ColorManagementMode.DoNotColorManage);
            token.ThrowIfCancellationRequested();
            var bitmap = new WriteableBitmap(width, height);
            using var output = bitmap.PixelBuffer.AsStream();
            output.Write(pixels.DetachPixelData());
            bitmap.Invalidate();
            return bitmap;
        }
        finally { gate.Release(); }
    }
}
