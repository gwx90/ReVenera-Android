using System.Runtime.InteropServices.WindowsRuntime;
using System.Runtime.InteropServices;
using Microsoft.UI.Xaml.Media.Imaging;

[assembly: DefaultDllImportSearchPaths(DllImportSearchPath.AssemblyDirectory | DllImportSearchPath.System32)]

namespace ReVenera;

// Render in software into an opaque BGRA buffer. Windows.Data.Pdf retains a D3D
// device until process detach, which can crash WARP on machines without a GPU.
internal static partial class PdfSource
{
    private static readonly object gate = new();
    private static bool initialized, closed;
    private sealed record Raster(byte[] Pixels, int Width, int Height, uint Index, uint Total);

    // PDFium requires all calls, including initialization and cleanup, to be serialized.
    private static T WithDocument<T>(string path, CancellationToken token, Func<nint, uint, T> action)
    {
        lock (gate)
        {
            token.ThrowIfCancellationRequested();
            if (closed) throw new OperationCanceledException();
            if (!initialized)
            {
                FPDF_InitLibrary();
                initialized = true;
            }
            nint document = FPDF_LoadDocument(path, 0);
            if (document == 0) throw new InvalidDataException("无法打开，请检查 PDF 是否损坏或加密。");
            try
            {
                int count = FPDF_GetPageCount(document);
                if (count < 1) throw new InvalidDataException("PDF 中没有可阅读的页面。");
                return action(document, (uint)count);
            }
            finally { FPDF_CloseDocument(document); }
        }
    }

    internal static void Close()
    {
        lock (gate)
        {
            closed = true;
            if (initialized) FPDF_DestroyLibrary();
            initialized = false;
        }
    }

    internal static int PageCount(string path, CancellationToken token) =>
        WithDocument(path, token, (_, total) => checked((int)total));

    internal static Task<bool> Valid(string path) =>
        Task.Run(() => WithDocument(path, default, (_, total) => total > 0));

    internal static async Task<(WriteableBitmap Image, uint Page, uint Total)> Render(
        string path, uint requested, uint width, CancellationToken token)
    {
        var raster = await Task.Run(() => WithDocument(path, token, (document, count) =>
            Draw(document, Reading.Clamp(requested, count), count, width, token)), token);
        token.ThrowIfCancellationRequested();
        var image = new WriteableBitmap(raster.Width, raster.Height);
        using var output = image.PixelBuffer.AsStream();
        output.Write(raster.Pixels);
        image.Invalidate();
        return (image, raster.Index, raster.Total);
    }

    private static unsafe Raster Draw(nint document, uint index, uint count, uint requestedWidth, CancellationToken token)
    {
        nint page = FPDF_LoadPage(document, (int)index);
        if (page == 0) throw new InvalidDataException();
        try
        {
            double w = FPDF_GetPageWidthF(page), h = FPDF_GetPageHeightF(page);
            if (!(w > 0 && h > 0 && double.IsFinite(w) && double.IsFinite(h))) throw new InvalidDataException();
            double scale = Math.Min(Math.Min(requestedWidth, 4096) / w, 4096 / h);
            int width = Math.Clamp((int)Math.Round(w * scale), 1, 4096);
            int height = Math.Clamp((int)Math.Round(h * scale), 1, 4096);
            token.ThrowIfCancellationRequested();
            var bytes = new byte[checked(width * height * 4)];
            Array.Fill(bytes, (byte)255);
            fixed (byte* data = bytes)
            {
                const int bgra = 4, annotations = 1;
                nint bitmap = FPDFBitmap_CreateEx(width, height, bgra, data, width * 4);
                if (bitmap == 0) throw new InvalidDataException();
                try { FPDF_RenderPageBitmap(bitmap, page, 0, 0, width, height, 0, annotations); }
                finally { FPDFBitmap_Destroy(bitmap); }
            }
            return new(bytes, width, height, index, count);
        }
        finally { FPDF_ClosePage(page); }
    }

    [LibraryImport("pdfium")] private static partial void FPDF_InitLibrary();
    [LibraryImport("pdfium")] private static partial void FPDF_DestroyLibrary();
    [LibraryImport("pdfium", StringMarshalling = StringMarshalling.Utf8)]
    private static partial nint FPDF_LoadDocument(string file, nint password);
    [LibraryImport("pdfium")] private static partial void FPDF_CloseDocument(nint document);
    [LibraryImport("pdfium")] private static partial int FPDF_GetPageCount(nint document);
    [LibraryImport("pdfium")] private static partial nint FPDF_LoadPage(nint document, int index);
    [LibraryImport("pdfium")] private static partial void FPDF_ClosePage(nint page);
    [LibraryImport("pdfium")] private static partial float FPDF_GetPageWidthF(nint page);
    [LibraryImport("pdfium")] private static partial float FPDF_GetPageHeightF(nint page);
    [LibraryImport("pdfium")] private static unsafe partial nint FPDFBitmap_CreateEx(
        int width, int height, int format, byte* data, int stride);
    [LibraryImport("pdfium")] private static partial void FPDFBitmap_Destroy(nint bitmap);
    [LibraryImport("pdfium")] private static partial void FPDF_RenderPageBitmap(
        nint bitmap, nint page, int x, int y, int width, int height, int rotate, int flags);
}
