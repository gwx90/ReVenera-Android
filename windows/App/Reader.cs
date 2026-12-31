using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Data.Pdf;
using Windows.Storage.Streams;

namespace ReVenera;

internal static class PdfSource
{
    internal static async Task<bool> Valid(string path)
    {
        using var file = await FileRandomAccessStream.OpenAsync(path, Windows.Storage.FileAccessMode.Read);
        var pdf = await PdfDocument.LoadFromStreamAsync(file);
        return pdf.PageCount > 0;
    }

    internal static async Task<(BitmapImage Image, uint Page, uint Total)> Render(
        string path, uint requested, uint width, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        using var file = await FileRandomAccessStream.OpenAsync(path, Windows.Storage.FileAccessMode.Read);
        var pdf = await PdfDocument.LoadFromStreamAsync(file).AsTask(token);
        if (pdf.PageCount == 0) throw new InvalidDataException();
        var index = Math.Min(requested, pdf.PageCount - 1);
        using var sheet = pdf.GetPage(index);
        using var stream = new InMemoryRandomAccessStream();
        var ratio = sheet.Size.Width / Math.Max(1, sheet.Size.Height);
        var limit = (uint)Math.Clamp(4096 * ratio, 1, 4096);
        var options = new PdfPageRenderOptions { DestinationWidth = Math.Min(width, limit) };
        await sheet.RenderToStreamAsync(stream, options).AsTask(token);
        stream.Seek(0);
        var image = new BitmapImage();
        await image.SetSourceAsync(stream).AsTask(token);
        return (image, index, pdf.PageCount);
    }
}

internal sealed partial class ReaderWindow
{
    private void Reader(string book)
    {
        page.Children.Add(Heading(Path.GetFileNameWithoutExtension(book), true));
        var token = change.Token;
        var index = library.State.Pages.GetValueOrDefault(book);
        var status = Text("正在打开…");
        var image = new Image { Stretch = Stretch.Uniform, HorizontalAlignment = HorizontalAlignment.Center };
        var canvas = new Grid { Children = { image } };
        var viewport = new ScrollViewer
        {
            HorizontalContentAlignment = HorizontalAlignment.Center, VerticalContentAlignment = VerticalAlignment.Center,
            Content = canvas, ZoomMode = ZoomMode.Enabled, MinZoomFactor = 1, MaxZoomFactor = 5,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Auto, VerticalScrollBarVisibility = ScrollBarVisibility.Auto
        };
        // ScrollViewer measures its child unconstrained. Fit a complete page at 1x
        // before applying the user's independent zoom and pan.
        void Resize()
        {
            var top = viewport.TransformToVisual(page).TransformPoint(default).Y;
            viewport.Height = Math.Max(208, scroll.ActualHeight - Math.Max(top, 96) - page.Padding.Bottom);
        }
        void Fit()
        {
            canvas.Width = Math.Max(1, viewport.ActualWidth);
            canvas.Height = Math.Max(1, viewport.ActualHeight);
            if (image.Source is not BitmapImage bitmap || bitmap.PixelWidth == 0 || bitmap.PixelHeight == 0) return;
            double scale = Math.Min(canvas.Width / bitmap.PixelWidth, canvas.Height / bitmap.PixelHeight);
            image.Width = bitmap.PixelWidth * scale;
            image.Height = bitmap.PixelHeight * scale;
        }
        viewport.SizeChanged += (_, _) => Fit();
        void Changed(object sender, SizeChangedEventArgs e) => Resize();
        scroll.SizeChanged += Changed;
        viewport.Unloaded += (_, _) => scroll.SizeChanged -= Changed;
        viewport.Loaded += (_, _) => Resize();
        Button previous = null!, next = null!;
        previous = ActionButton("上一页", "\uE76B", () => Turn(index - 1), "previous");
        next = ActionButton("下一页", "\uE76C", () => Turn(index + 1), "next");
        var zoom = ActionButton("放大", "\uE8A3", () => viewport.ChangeView(null, null,
            Math.Min(5, viewport.ZoomFactor + .25f)), "zoom");
        var fit = ActionButton("适应窗口", "\uE8A4", () => viewport.ChangeView(0, 0, 1), "fit");
        var buttons = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
        buttons.SizeChanged += (_, _) => { if (viewport.IsLoaded) Resize(); };
        buttons.Children.Add(Row(previous, status, next));
        buttons.Children.Add(Row(zoom, fit));
        Arrange(buttons, 300, 2);
        page.Children.Add(buttons);
        page.Children.Add(viewport);

        async void Turn(uint requested)
        {
            previous.IsEnabled = next.IsEnabled = false;
            try
            {
                var result = await PdfSource.Render(library.FileFor(book), requested, 2048, token);
                if (token.IsCancellationRequested) return;
                index = result.Page;
                status.Text = $"{index + 1} / {result.Total}";
                Identify(image, "page", $"第 {index + 1} 页，共 {result.Total} 页");
                image.Source = result.Image;
                Fit();
                viewport.ChangeView(0, 0, 1, true);
                if (controls.Remove("retry", out var retry)) page.Children.Remove(retry);
                previous.IsEnabled = index > 0;
                next.IsEnabled = index + 1 < result.Total;
                if (!library.ReadOnly)
                {
                    try { library.Record(book, index); }
                    catch (Exception) { Warn("无法保存页码，请检查存储空间和访问权限。"); }
                }
            }
            catch (OperationCanceledException) { }
            catch (Exception)
            {
                if (token.IsCancellationRequested) return;
                status.Text = "无法加载";
                Warn("无法打开该页，请检查 PDF 或返回书库重新选择。");
                if (!controls.ContainsKey("retry"))
                    page.Children.Add(ActionButton("重试", "\uE72C", () => Turn(requested), "retry"));
            }
        }

        Turn(index);
    }
}
