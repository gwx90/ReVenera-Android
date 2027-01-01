using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;

namespace ReVenera;

// Keep one spread or the current page and its neighbours in memory. In scroll
// mode rebase the window at a visible point, keeping the user's zoom and pan.
internal sealed class PageStrip
{
    internal readonly ScrollViewer View = new()
    {
        HorizontalContentAlignment = HorizontalAlignment.Center,
        VerticalContentAlignment = VerticalAlignment.Center,
        ZoomMode = ZoomMode.Enabled, MinZoomFactor = 1, MaxZoomFactor = 5,
        HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
        VerticalScrollBarVisibility = ScrollBarVisibility.Auto
    };
    internal event Action<uint, double>? Scrolled;
    private readonly StackPanel strip = new();
    private readonly Dictionary<uint, Image> shown = [];
    private uint selected;
    private bool continuous;
    private int adjusting;

    internal PageStrip()
    {
        View.Content = strip;
        View.SizeChanged += (_, _) => Fit(keepZoom: true);
        View.ViewChanged += (_, args) =>
        {
            if (!continuous || args.IsIntermediate || adjusting != 0 || shown.Count == 0) return;
            double y = View.VerticalOffset / View.ZoomFactor;
            foreach (var (number, image) in shown)
            {
                // Select the image at the top edge. Round tiny layout shifts at
                // a boundary in favour of the following page.
                if (y + 1 < image.Height)
                {
                    if (number != selected) Scrolled?.Invoke(number, y);
                    break;
                }
                y -= image.Height;
            }
        };
    }

    internal WriteableBitmap? Bitmap(uint page) => shown.GetValueOrDefault(page)?.Source as WriteableBitmap;

    internal void Display(Reading reading, uint page, IReadOnlyDictionary<uint, WriteableBitmap> images,
                          ReaderMode mode, bool rtl, double? offset)
    {
        selected = page;
        continuous = mode == ReaderMode.Scroll;
        strip.Orientation = continuous ? Orientation.Vertical : Orientation.Horizontal;
        strip.Children.Clear();
        shown.Clear();
        var order = mode == ReaderMode.Spread && rtl ? images.Keys.OrderDescending() : images.Keys.Order();
        foreach (uint number in order)
        {
            var image = new Image { Source = images[number], Stretch = Stretch.Uniform };
            ReaderWindow.Identify(image, number == selected ? "page" : "page." + number,
                                  $"第 {number + 1} 页，共 {reading.Total} 页");
            shown.Add(number, image);
            strip.Children.Add(image);
        }
        Fit(offset.HasValue, offset ?? 0);
    }

    private void Fit(bool keepZoom, double offset = 0)
    {
        if (shown.Count == 0 || View.ActualWidth <= 0 || View.ActualHeight <= 0) return;
        double width = View.ActualWidth / (continuous ? 1 : shown.Count);
        double y = 0;
        foreach (var (number, image) in shown)
        {
            var bitmap = (WriteableBitmap)image.Source;
            image.Width = width;
            image.Height = continuous ? Math.Max(View.ActualHeight, width * bitmap.PixelHeight / bitmap.PixelWidth)
                                      : View.ActualHeight;
            if (continuous && number < selected) y += image.Height;
        }
        float zoom = keepZoom ? View.ZoomFactor : 1;
        adjusting++;
        View.UpdateLayout();
        View.ChangeView(keepZoom ? View.HorizontalOffset : 0, (y + offset) * zoom, zoom, true);
        View.DispatcherQueue.TryEnqueue(() => adjusting--);
    }

    internal void ResetZoom() => Fit(keepZoom: false);
}
