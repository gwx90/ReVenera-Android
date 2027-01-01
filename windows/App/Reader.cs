using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.System;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private void Reader(string book)
    {
        page.Children.Add(Heading(Path.GetFileNameWithoutExtension(book), true));
        var token = change.Token;
        var path = library.FileFor(book);
        var index = library.State.Pages.GetValueOrDefault(book);
        var mode = library.State.Mode;
        bool rtl = library.State.RightToLeft, busy = false, opened = false;
        Reading? reading = null;
        int[] starts = [];
        var strip = new PageStrip();
        var viewport = strip.View;
#if DEBUG
        if (Review.Enabled) reviewViewport = viewport;
#endif
        void Resize()
        {
            var top = viewport.TransformToVisual(page).TransformPoint(default).Y;
            viewport.Height = Math.Max(208, scroll.ActualHeight - Math.Max(top, 96) - page.Padding.Bottom);
        }
        void Changed(object sender, SizeChangedEventArgs e) => Resize();
        scroll.SizeChanged += Changed;
        viewport.Unloaded += (_, _) => scroll.SizeChanged -= Changed;
        viewport.Loaded += (_, _) => Resize();

        NumberBox jump = null!;
        Button previous = null!, next = null!;
        ComboBox modes = null!;
        ToggleButton direction = null!;
        var status = Text("正在打开…");
        var chapters = Identify(new ComboBox { HorizontalAlignment = HorizontalAlignment.Stretch,
            Visibility = Visibility.Collapsed }, "chapter", "分组与章节");
        controls["chapter"] = chapters;
        chapters.SelectionChanged += (_, _) =>
        {
            if (!busy && chapters.SelectedIndex is int i && i >= 0 && i < starts.Length) Turn((uint)starts[i]);
        };
        chapters.SizeChanged += (_, _) => { if (viewport.IsLoaded) Resize(); };
        page.Children.Add(chapters);

        jump = Identify(new NumberBox { Width = 104, Minimum = 1, SmallChange = 1,
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact }, "jump", "跳转到第几页");
        controls["jump"] = jump;
        jump.ValueChanged += (_, args) =>
        {
            if (busy || !double.IsFinite(args.NewValue)) return;
            uint target = (uint)Math.Round(args.NewValue) - 1;
            if (target != index) Turn(target);
        };
        void Move(bool forward)
        {
            if (busy || reading == null) return;
            uint target = forward ? index + reading.Span(index, mode) : reading.Previous(index, mode);
            if (target != index && target < reading.Total) Turn(target);
        }
        viewport.KeyDown += (_, e) =>
        {
            if (e.Key is not (VirtualKey.Left or VirtualKey.Right or VirtualKey.PageUp or VirtualKey.PageDown)) return;
            Move(e.Key == VirtualKey.PageDown || e.Key == (rtl ? VirtualKey.Left : VirtualKey.Right));
            e.Handled = true;
        };
        Button Tool(string id, string label, string glyph, Action invoke)
        {
            var button = ButtonFor(Icon(glyph), label, invoke, id);
            ToolTipService.SetToolTip(button, label);
            return button;
        }
        previous = Tool("previous", "上一页", "\uE76B", () => Move(false));
        next = Tool("next", "下一页", "\uE76C", () => Move(true));
        var navigation = Row();
        void Direction()
        {
            previous.Content = Icon(rtl ? "\uE76C" : "\uE76B");
            next.Content = Icon(rtl ? "\uE76B" : "\uE76C");
            navigation.Children.Clear();
            navigation.Children.Add(rtl ? next : previous);
            navigation.Children.Add(jump);
            navigation.Children.Add(status);
            navigation.Children.Add(rtl ? previous : next);
        }
        Direction();
        var zoom = Tool("zoom", "放大", "\uE8A3", () => viewport.ChangeView(null, null,
            Math.Min(5, viewport.ZoomFactor + .25f)));
        var smaller = Tool("smaller", "缩小", "\uE71F", () => viewport.ChangeView(null, null,
            Math.Max(1, viewport.ZoomFactor - .25f)));
        var fit = Tool("fit", "适应窗口", "\uE9A6", strip.ResetZoom);

        void StoreReading()
        {
            if (library.ReadOnly) return;
            try { library.SetReading(mode, rtl); }
            catch (Exception e) { Warn(e.Message); }
        }
        modes = Choice("mode", "阅读模式", ["单页", "双页", "垂直滚动"], (int)mode, selected =>
        {
            if (busy || mode == (ReaderMode)selected) return;
            mode = (ReaderMode)selected;
            StoreReading();
            Turn(index);
        });
        modes.Header = null;
        direction = Identify(new ToggleButton { Content = "从右向左", IsChecked = rtl }, "rtl", "从右向左翻页");
        controls["rtl"] = direction;
        direction.Click += (_, _) =>
        {
            rtl = direction.IsChecked == true;
            Direction();
            StoreReading();
            if (mode == ReaderMode.Spread) Turn(index);
        };
        var buttons = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
        buttons.SizeChanged += (_, _) => { if (viewport.IsLoaded) Resize(); };
        buttons.Children.Add(navigation);
        buttons.Children.Add(Row(modes, direction));
        buttons.Children.Add(Row(smaller, zoom, fit));
        Arrange(buttons, 264, 3);
        page.Children.Add(buttons);
        page.Children.Add(viewport);
        strip.Scrolled += (number, offset) => Turn(number, offset);

        async Task<WriteableBitmap> Load(uint page)
        {
            if (strip.Bitmap(page) is { } cached) return cached;
            return reading?.Entry(page) is { } entry ? await ComicSource.Render(path, entry.Key, token)
                                                    : (await PdfSource.Render(path, page, 2048, token)).Image;
        }

        async void Turn(uint requested, double? offset = null)
        {
            if (busy || token.IsCancellationRequested) return;
            busy = true;
            previous.IsEnabled = next.IsEnabled = jump.IsEnabled = chapters.IsEnabled =
                modes.IsEnabled = direction.IsEnabled = false;
            try
            {
                var images = new Dictionary<uint, WriteableBitmap>();
                bool first = reading == null;
                if (reading == null)
                {
                    if (Library.IsPdf(book))
                    {
                        var result = await PdfSource.Render(path, requested, 2048, token);
                        reading = new(result.Total, null);
                        requested = result.Page;
                        images[requested] = result.Image;
                    }
                    else
                    {
                        var comic = await Task.Run(() => library.Index(book, token), token);
                        token.ThrowIfCancellationRequested();
                        requested = comic.Resume;
                        reading = new((uint)comic.Pages.Length, comic);
                        starts = comic.Chapters.ToArray();
                        chapters.ItemsSource = starts.Select(i => comic.Pages[i].Label).ToArray();
                        chapters.Visibility = Visibility.Visible;
                    }
                }
                uint span = reading.Span(requested, mode);
                if (!images.ContainsKey(requested)) images[requested] = await Load(requested);
                if (span == 2) images[requested + 1] = await Load(requested + 1);
                if (mode == ReaderMode.Scroll)
                {
                    foreach (uint adjacent in new[] { requested - 1, requested + 1 })
                    {
                        if (adjacent >= reading.Total) continue;
                        try { images[adjacent] = await Load(adjacent); }
                        catch (Exception e) when (e is not OperationCanceledException)
                        {
                            // A damaged neighbour must not prevent opening the requested page.
                            Warn("相邻页面无法预载，可手动翻页重试。");
                        }
                    }
                }
                token.ThrowIfCancellationRequested();
                strip.Display(reading, requested, images, mode, rtl, offset);
                index = requested;
                jump.Maximum = reading.Total;
                jump.Value = index + 1;
                chapters.SelectedIndex = Array.FindLastIndex(starts, n => n <= index);
                status.Text = (span == 2 ? $"–{index + 2} " : "") + $"/ {reading.Total}";
                if (controls.Remove("retry", out var retry)) page.Children.Remove(retry);
                if (first && reading.Comic?.Missing == true)
                    Warn("原来的章节或页面已缺失，已按保存的页码定位。翻页后会更新阅读记录。");
                else if (!library.ReadOnly)
                {
                    try
                    {
                        library.Record(book, index, reading.Entry(index), !opened);
                        opened = true;
                    }
                    catch (Exception) { Warn("无法保存页码，请检查存储空间和访问权限。"); }
                }
            }
            catch (OperationCanceledException) { }
            catch (Exception)
            {
                if (token.IsCancellationRequested) return;
                status.Text = "加载失败";
                Warn("无法打开该页，请检查书库副本和访问权限。");
                if (controls.Remove("retry", out var retry)) page.Children.Remove(retry);
                page.Children.Insert(page.Children.IndexOf(viewport),
                    ActionButton("重试", "\uE72C", () => { notice.IsOpen = library.ReadOnly; Turn(requested); }, "retry"));
            }
            finally
            {
                if (!token.IsCancellationRequested)
                {
                    previous.IsEnabled = reading != null && index > 0;
                    next.IsEnabled = reading != null && index + reading.Span(index, mode) < reading.Total;
                    jump.IsEnabled = chapters.IsEnabled = reading != null;
                    modes.IsEnabled = direction.IsEnabled = true;
                }
                busy = false;
            }
        }
        Turn(index);
    }
}
