using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.System;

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
        HorizontalScrollMode = ScrollMode.Enabled, VerticalScrollMode = ScrollMode.Enabled,
        HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
        VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
        IsTabStop = true
    };
    internal event Action<uint, double>? Scrolled;
    internal event Action<bool>? Turn;
    private readonly StackPanel strip = new();
    private readonly SortedDictionary<uint, Image> shown = [];
    private uint selected;
    private PageAxis axis;
    private int adjusting;

    internal PageStrip()
    {
        View.Content = strip;
        View.SizeChanged += (_, _) => Fit(keepZoom: true);
        View.ViewChanged += (_, args) =>
        {
            if (!axis.Continuous || args.IsIntermediate || adjusting != 0 || shown.Count == 0) return;
            double offset = (axis.Vertical ? View.VerticalOffset :
                axis.LogicalOffset(View.HorizontalOffset, View.ScrollableWidth)) / View.ZoomFactor;
            foreach (var (number, image) in shown)
            {
                // Round tiny layout shifts at a boundary in favour of the following page.
                double length = axis.Vertical ? image.Height : image.Width;
                if (offset + 1 < length)
                {
                    if (number != selected) Scrolled?.Invoke(number, offset);
                    break;
                }
                offset -= length;
            }
        };
        // Keep normal panning and Ctrl+wheel zoom when enlarged. Page Up/Down
        // remain available even if the ScrollViewer consumes the key.
        View.AddHandler(UIElement.KeyDownEvent, new KeyEventHandler((_, e) =>
        {
            int step = e.Key switch
            {
                VirtualKey.PageUp => -1, VirtualKey.PageDown => 1,
                _ when View.ZoomFactor > 1 => 0,
                VirtualKey.Left => axis.Step(-1, 0), VirtualKey.Right => axis.Step(1, 0),
                VirtualKey.Up => axis.Step(0, -1), VirtualKey.Down => axis.Step(0, 1),
                _ => 0
            };
            if (step == 0) return;
            e.Handled = true;
            Turn?.Invoke(step > 0);
        }), true);
        strip.PointerWheelChanged += (_, e) =>
        {
            if (View.ZoomFactor > 1 || e.KeyModifiers != VirtualKeyModifiers.None) return;
            var properties = e.GetCurrentPoint(strip).Properties;
            int delta = properties.MouseWheelDelta;
            if (delta == 0 || properties.IsHorizontalMouseWheel || axis.Continuous && axis.Vertical) return;
            e.Handled = true;
            if (!axis.Continuous) Turn?.Invoke(delta < 0);
            else View.ChangeView(View.HorizontalOffset - axis.Step(delta, 0), null, null, true);
        };
    }

    internal WriteableBitmap? Bitmap(uint page) => shown.GetValueOrDefault(page)?.Source as WriteableBitmap;

    internal void Display(Reading reading, uint page, IReadOnlyDictionary<uint, WriteableBitmap> images,
                          PageAxis layout, double? offset)
    {
        selected = page;
        axis = layout;
        strip.Orientation = axis.Vertical ? Orientation.Vertical : Orientation.Horizontal;
        strip.Children.Clear();
        shown.Clear();
        var order = axis.Reverse ? images.Keys.OrderDescending() : images.Keys.Order();
        foreach (uint number in order)
        {
            var image = new Image { Source = images[number], Stretch = Stretch.Uniform };
            var visible = Reading.Number(number);
            ReaderWindow.Identify(image, number == selected ? "page" : "page." + number,
                                  ReaderWindow.L($"第 {visible} 页，共 {reading.Total} 页", $"Page {visible} of {reading.Total}"));
            shown.Add(number, image);
            strip.Children.Add(image);
        }
        Fit(offset.HasValue, offset ?? 0);
    }

    private void Fit(bool keepZoom, double offset = 0)
    {
        if (shown.Count == 0 || View.ActualWidth <= 0 || View.ActualHeight <= 0) return;
        double width = View.ActualWidth, height = View.ActualHeight;
        double distance = 0, totalWidth = 0;
        foreach (var (number, image) in shown)
        {
            var bitmap = (WriteableBitmap)image.Source;
            if (axis.Continuous)
            {
                image.Width = axis.Vertical ? width : Math.Max(width, height * bitmap.PixelWidth / bitmap.PixelHeight);
                image.Height = axis.Vertical ? Math.Max(height, width * bitmap.PixelHeight / bitmap.PixelWidth) : height;
                if (number < selected) distance += axis.Vertical ? image.Height : image.Width;
            }
            else
            {
                image.Width = axis.Vertical ? width : width / shown.Count;
                image.Height = axis.Vertical ? height / shown.Count : height;
            }
            totalWidth += image.Width;
        }
        float zoom = keepZoom ? View.ZoomFactor : 1;
        double target = (distance + Math.Max(0, offset)) * zoom;
        double x = keepZoom ? View.HorizontalOffset : 0;
        double y = keepZoom ? View.VerticalOffset : 0;
        if (axis.Continuous)
        {
            if (axis.Vertical) y = target;
            else x = Math.Max(0, axis.LogicalOffset(target, totalWidth * zoom - width));
        }
        adjusting++;
        View.UpdateLayout();
        View.ChangeView(x, y, zoom, true);
        View.DispatcherQueue.TryEnqueue(() => adjusting--);
    }

    internal void ResetZoom() => Fit(keepZoom: false);
}
