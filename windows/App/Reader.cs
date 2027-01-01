using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private void Reader(string book)
    {
        page.Children.Add(Heading(library.Title(book), true));
        var token = change.Token;
        var path = library.FileFor(book);
        var index = library.State.Pages.GetValueOrDefault(book);
        var mode = library.State.Mode;
        var direction = library.State.Direction;
        bool busy = false, opened = false;
        Reading? reading = null;
        uint? missing = null;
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
        ComboBox directions = null!;
        var status = Text("正在打开…");
        var chapters = Identify(new ComboBox { HorizontalAlignment = HorizontalAlignment.Stretch,
            Visibility = Visibility.Collapsed }, "chapter", "分组与章节");
        controls["chapter"] = chapters;
        chapters.SelectionChanged += (_, _) =>
        {
            int chapter = chapters.SelectedIndex;
            if (!busy && chapter >= 0 && chapter < starts.Length) Turn((uint)starts[chapter]);
        };
        chapters.SizeChanged += (_, _) => { if (viewport.IsLoaded) Resize(); };
        page.Children.Add(chapters);

        jump = Identify(new NumberBox { Width = 104, Minimum = 1, SmallChange = 1,
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact }, "jump", "跳转到第几页");
        controls["jump"] = jump;
        jump.ValueChanged += (_, args) =>
        {
            if (busy || reading == null) return;
            if (!double.IsFinite(args.NewValue)) { jump.Value = index + 1; return; }
            uint target = (uint)Math.Clamp(Math.Round(args.NewValue), 1, reading.Total) - 1;
            if (target != index) Turn(target);
            else if (args.NewValue != index + 1) jump.Value = index + 1;
        };
        void Move(bool forward)
        {
            if (busy || reading == null) return;
            uint target = forward ? index + reading.Span(index, mode) : reading.Previous(index, mode);
            if (target != index && target < reading.Total) Turn(target);
        }
        strip.Turn += Move;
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
            bool rtl = direction == ReaderDirection.RightToLeft;
            bool vertical = direction == ReaderDirection.TopToBottom;
            previous.Content = Icon(vertical ? "\uE70E" : rtl ? "\uE76C" : "\uE76B");
            next.Content = Icon(vertical ? "\uE70D" : rtl ? "\uE76B" : "\uE76C");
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
            try { library.SetReading(mode, direction); }
            catch (Exception e) { Warn(e.Message); }
        }
        modes = Choice("mode", "阅读模式", ["单页", "双页", "连续"], (int)mode, selected =>
        {
            if (busy || mode == (ReaderMode)selected) return;
            mode = (ReaderMode)selected;
            StoreReading();
            Turn(index);
        });
        modes.Header = null;
        directions = Choice("direction", "阅读方向", ["从左向右", "从右向左", "从上向下"], (int)direction, selected =>
        {
            if (busy || direction == (ReaderDirection)selected) return;
            direction = (ReaderDirection)selected;
            Direction();
            StoreReading();
            Turn(index);
        });
        directions.Header = null;
        var buttons = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
        buttons.SizeChanged += (_, _) => { if (viewport.IsLoaded) Resize(); };
        buttons.Children.Add(navigation);
        buttons.Children.Add(Row(modes, directions));
        buttons.Children.Add(Row(smaller, zoom, fit));
        Arrange(buttons, 264, 3);
        page.Children.Add(buttons);
        page.Children.Add(viewport);
        strip.Scrolled += (number, offset) => Turn(number, offset);

        async void Turn(uint requested, double? offset = null, bool reopen = false)
        {
            if (busy || token.IsCancellationRequested) return;
            busy = true;
            previous.IsEnabled = next.IsEnabled = jump.IsEnabled = chapters.IsEnabled =
                modes.IsEnabled = directions.IsEnabled = false;
            try
            {
                var images = new Dictionary<uint, WriteableBitmap>();
                var source = reading;
                if (!library.ReadOnly) notice.IsOpen = false;
                if (source == null || reopen)
                {
                    if (Library.IsPdf(book))
                    {
                        var result = await PdfSource.Render(path, requested, 2048, token);
                        source = new(result.Total, null);
                        requested = result.Page;
                        images[requested] = result.Image;
                    }
                    else
                    {
                        // A retry can follow a repaired or reordered archive. Rebuild
                        // the index and bypass bitmaps from the previous copy.
                        var key = source?.Entry(requested)?.Key;
                        var comic = await Task.Run(() => key == null ? library.Index(book, token)
                            : Archive.Index(path, false, key, requested, token), token);
                        token.ThrowIfCancellationRequested();
                        requested = comic.Resume;
                        source = new((uint)comic.Pages.Length, comic);
                        missing = comic.Missing ? requested : null;
                    }
                }
                async Task<WriteableBitmap> Load(uint page)
                {
                    if (!reopen && strip.Bitmap(page) is { } cached) return cached;
                    return source.Entry(page) is { } entry ? await ComicSource.Render(path, entry.Key, token)
                                                           : (await PdfSource.Render(path, page, 2048, token)).Image;
                }
                uint span = source.Span(requested, mode);
                if (!images.ContainsKey(requested)) images[requested] = await Load(requested);
                if (span == 2) images[requested + 1] = await Load(requested + 1);
                if (mode == ReaderMode.Scroll)
                {
                    foreach (uint adjacent in new[] { requested - 1, requested + 1 })
                    {
                        if (adjacent >= source.Total) continue;
                        try { images[adjacent] = await Load(adjacent); }
                        catch (Exception e) when (e is not OperationCanceledException)
                        {
                            // A damaged neighbour must not prevent opening the requested page.
                            if (!token.IsCancellationRequested) Warn("相邻页面无法预载，可手动翻页重试。");
                        }
                    }
                }
                token.ThrowIfCancellationRequested();
                if (source != reading && source.Comic is { } archive)
                {
                    starts = archive.Chapters.ToArray();
                    chapters.ItemsSource = starts.Select(i => archive.Pages[i].Label).ToArray();
                    chapters.Visibility = Visibility.Visible;
                }
                strip.Display(source, requested, images, new(mode, direction), offset);
                reading = source;
                index = requested;
                jump.Maximum = reading.Total;
                jump.Value = index + 1;
                chapters.SelectedIndex = Array.FindLastIndex(starts, n => n <= index);
                status.Text = (span == 2 ? $"–{index + 2} " : "") + $"/ {reading.Total}";
                if (controls.Remove("retry", out var retry)) page.Children.Remove(retry);
                if (missing == requested)
                    Warn("原来的章节或页面已缺失，已按保存的页码定位。翻页后会更新阅读记录。");
                else if (!library.ReadOnly)
                {
                    try
                    {
                        missing = null;
                        library.Record(book, index, reading.Entry(index), !opened);
                        opened = true;
                    }
                    catch (Exception) { Warn("无法保存页码，请检查存储空间和访问权限。"); }
                }
            }
            catch (OperationCanceledException) { }
            catch (Exception error)
            {
                if (token.IsCancellationRequested) return;
                if (reading != null)
                {
                    jump.Value = index + 1;
                    chapters.SelectedIndex = Array.FindLastIndex(starts, n => n <= index);
                }
                status.Text = "加载失败";
                Warn(error is InvalidDataException ? error.Message : "无法打开该页，请检查书库副本和访问权限。");
                if (controls.Remove("retry", out var retry)) page.Children.Remove(retry);
                page.Children.Insert(page.Children.IndexOf(viewport),
                    ActionButton("重试", "\uE72C", () => Turn(requested, reopen: true), "retry"));
            }
            finally
            {
                if (!token.IsCancellationRequested)
                {
                    previous.IsEnabled = reading != null && index > 0;
                    next.IsEnabled = reading != null && index + reading.Span(index, mode) < reading.Total;
                    jump.IsEnabled = chapters.IsEnabled = reading != null;
                    modes.IsEnabled = directions.IsEnabled = true;
                }
                busy = false;
            }
        }
        Turn(index);
    }
}
