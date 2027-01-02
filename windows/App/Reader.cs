using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed record OnlineReader(SourceShelf Shelf, OnlineDetails Detail, int Index, uint Page, bool FromEnd, bool Offline,
                                       Action<Exception?> Report)
    {
        internal OnlineChapter Chapter => Detail.Chapters[Index];
        internal ChapterTurns Nearby { get; } = Reading.Adjacent(Detail.Chapters, Index);
        private string[] images = [];

        internal async Task<Reading> Open(CancellationToken token)
        {
            var reply = await Shelf.Browse<OnlinePages>(Chapter.Pages(Detail.Book, Offline), token);
            if (reply.Images.Length == 0) throw new InvalidDataException(L("此章节暂时没有可读的页面。", "No pages available in this chapter."));
            images = reply.Images;
            return new((uint)images.Length, null);
        }

        internal Task<CollectionState> Save(uint page, CancellationToken token) =>
            Shelf.Collection(new { op = "picture", book = Detail.Book, chapter = Chapter,
                page, url = images[page] }, token);

        internal Task<WriteableBitmap> Image(uint index, CancellationToken token) =>
            ComicSource.Online(Shelf, Detail.Book.Key, images[index], false, token);
    }

    private void Reader(string book, OnlineReader? online = null)
    {
        page.Children.Add(Heading(online == null ? library.Title(book) : online.Detail.Book.Title, true));
        var token = change.Token;
        var path = online == null ? library.FileFor(book) : "";
        var destination = here;
        var index = destination.GoToPage ?? online?.Page ?? library.State.Pages.GetValueOrDefault(book);
        var key = online == null ? Library.ReaderKey(book) : Library.ReaderKey(online.Detail.Book);
        var settings = library.Effective(key);
        var mode = settings.Mode!.Value;
        var direction = settings.Direction!.Value;
        bool busy = false, opened = false;
        Reading? reading = null;
        PageTurns? turns = null;
        uint? missing = null;
        int[] starts = [];
        var strip = new PageStrip();
        var viewport = Identify(strip.View, "reader.viewport", L("漫画阅读区，使用方向键或 Page Up 和 Page Down 翻页", "Reader. Turn pages with the arrow keys or Page Up and Page Down."));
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
        viewport.Loaded += (_, _) =>
        {
            Resize();
            if (online != null) viewport.Focus(FocusState.Programmatic);
        };

        NumberBox jump = null!;
        Button previous = null!, next = null!, picture = null!;
        ComboBox modes = null!;
        ComboBox directions = null!;
        var status = Text(L("正在打开…", "Opening…"));
        var chapters = Identify(new ComboBox { HorizontalAlignment = HorizontalAlignment.Stretch,
            Visibility = Visibility.Collapsed }, "chapter", L("分组与章节", "Volume and chapter"));
        controls["chapter"] = chapters;
        void SwitchChapter(int? target, bool fromEnd = false, bool fromStart = false)
        {
            if (token.IsCancellationRequested || online == null || target is not int chapter || chapter < 0 ||
                chapter >= online.Detail.Chapters.Length || chapter == online.Index) return;
            Show(here with { Chapter = online.Detail.Chapters[chapter], FromEnd = fromEnd, GoToPage = fromStart ? 0u : null });
        }
        if (online != null)
        {
            chapters.ItemsSource = online.Detail.Chapters.Select(c => c.Label).ToArray();
            chapters.SelectedIndex = online.Index;
            if (online.Detail.Chapters.Length > 1) chapters.Visibility = Visibility.Visible;
        }
        chapters.SelectionChanged += (_, _) =>
        {
            if (busy) return;
            int chapter = chapters.SelectedIndex;
            if (online != null) SwitchChapter(chapter);
            else if (chapter >= 0 && chapter < starts.Length) Turn((uint)starts[chapter]);
        };
        chapters.SizeChanged += (_, _) => { if (viewport.IsLoaded) Resize(); };
        if (online != null && online.Detail.Chapters.Length > 1)
        {
            var toolbar = new Grid { ColumnSpacing = 8 };
            toolbar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            toolbar.ColumnDefinitions.Add(new ColumnDefinition());
            toolbar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var earlier = Tool("chapter.previous", L("上一章", "Previous chapter"), "\uE892", () => SwitchChapter(online.Nearby.Previous));
            var later = Tool("chapter.next", L("下一章", "Next chapter"), "\uE893", () => SwitchChapter(online.Nearby.Next));
            earlier.IsEnabled = online.Nearby.Previous.HasValue;
            later.IsEnabled = online.Nearby.Next.HasValue;
            Grid.SetColumn(chapters, 1);
            Grid.SetColumn(later, 2);
            toolbar.Children.Add(earlier);
            toolbar.Children.Add(chapters);
            toolbar.Children.Add(later);
            page.Children.Add(toolbar);
        }
        else page.Children.Add(chapters);

        jump = Identify(new NumberBox { Width = 104, Minimum = 1, SmallChange = 1,
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact }, "jump", L("跳转到第几页", "Go to page"));
        controls["jump"] = jump;
        jump.ValueChanged += (_, args) =>
        {
            if (busy || reading == null) return;
            uint current = Reading.Number(index);
            if (!double.IsFinite(args.NewValue)) { jump.Value = current; return; }
            uint target = Reading.Index((uint)Math.Clamp(Math.Round(args.NewValue), 1, reading.Total));
            if (target != index) Turn(target);
            else if (args.NewValue != current) jump.Value = current;
        };
        void Move(bool forward)
        {
            if (busy || reading == null || turns == null) return;
            if ((forward ? turns.Next : turns.Previous) is not int target) return;
            if (target < 0) SwitchChapter(online?.Nearby.Previous, fromEnd: true);
            else if (target == reading.Total) SwitchChapter(online?.Nearby.Next, fromStart: true);
            else Turn((uint)target);
        }
        strip.Turn += Move;
        Button Tool(string id, string label, string glyph, Action invoke)
        {
            var button = ButtonFor(Icon(glyph), label, invoke, id);
            ToolTipService.SetToolTip(button, label);
            return button;
        }
        previous = Tool("previous", L("上一页", "Previous page"), "\uE76B", () => Move(false));
        next = Tool("next", L("下一页", "Next page"), "\uE76C", () => Move(true));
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
        var zoom = Tool("zoom", L("放大", "Zoom in"), "\uE8A3", () => viewport.ChangeView(null, null,
            Math.Min(5, viewport.ZoomFactor + .25f)));
        var smaller = Tool("smaller", L("缩小", "Zoom out"), "\uE71F", () => viewport.ChangeView(null, null,
            Math.Max(1, viewport.ZoomFactor - .25f)));
        var fit = Tool("fit", L("适应窗口", "Fit to window"), "\uE9A6", strip.ResetZoom);

        void StoreReading(bool changeMode)
        {
            if (library.ReadOnly) return;
            try { library.Adjust(key, changeMode ? mode : null, changeMode ? null : direction); }
            catch (Exception e) { Warn(SourceMessage(e)); }
        }
        modes = Choice("mode", L("阅读模式", "Reading mode"), [L("单页", "Single"), L("双页", "Spread"), L("连续", "Continuous")], (int)mode, selected =>
        {
            if (busy || mode == (ReaderMode)selected) return;
            mode = (ReaderMode)selected;
            StoreReading(true);
            Turn(index);
        });
        modes.Header = null;
        directions = Choice("direction", L("阅读方向", "Direction"), [L("从左向右", "Left to right"), L("从右向左", "Right to left"), L("从上向下", "Top to bottom")], (int)direction, selected =>
        {
            if (busy || direction == (ReaderDirection)selected) return;
            direction = (ReaderDirection)selected;
            Direction();
            StoreReading(false);
            Turn(index);
        });
        directions.Header = null;
        var buttons = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
        buttons.SizeChanged += (_, _) => { if (viewport.IsLoaded) Resize(); };
        buttons.Children.Add(navigation);
        buttons.Children.Add(Row(modes, directions));
        async void SavePage()
        {
            if (busy || reading == null || token.IsCancellationRequested || picking) return;
            var target = index;
            try
            {
                if (turns?.Count == 2)
                {
                    var first = Reading.Number(index);
                    var second = Reading.Number(index + 1);
                    var choose = new ComboBox { Header = L("选择页面", "Select page"),
                        ItemsSource = new[] { L($"第 {first} 页", $"Page {first}"), L($"第 {second} 页", $"Page {second}") } };
                    choose.SelectedIndex = 0;
                    if (!await Ask(L("收藏图片", "Save picture"), choose, L("收藏", "Favorites"), token)) return;
                    target += (uint)choose.SelectedIndex;
                }
                if (online == null) library.SavePicture(book, target, reading.Entry(target));
                else await online.Save(target, token);
                var number = Reading.Number(target);
                if (!token.IsCancellationRequested) Inform(L($"已收藏第 {number} 页。", $"Saved page {number}."));
            }
            catch (Exception e) { if (!token.IsCancellationRequested) Warn(SourceMessage(e)); }
        }
        picture = Tool("reader.picture", L("收藏图片", "Save picture"), "\uE91B", SavePage);
        if (settings.DoubleTap == true) viewport.DoubleTapped += (_, e) =>
        {
            if (busy) return;
            e.Handled = true;
            if (viewport.ZoomFactor > 1) strip.ResetZoom();
            else viewport.ChangeView(null, null, Math.Min(2f, viewport.MaxZoomFactor));
        };
        status.Visibility = settings.Numbers == true ? Visibility.Visible : Visibility.Collapsed;
        var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(settings.Seconds!.Value) };
        Button play = null!;
        play = Tool("reader.auto", L("自动翻页", "Auto turn"), "\uE768", Toggle);
        void Toggle()
        {
            if (timer.IsEnabled) timer.Stop(); else timer.Start();
            play.Content = Icon(timer.IsEnabled ? "\uE769" : "\uE768");
            string label = timer.IsEnabled ? L("暂停自动翻页", "Pause auto turn") : L("自动翻页", "Auto turn");
            Identify(play, "reader.auto", label);
            ToolTipService.SetToolTip(play, label);
        }
        timer.Tick += (_, _) =>
        {
            if (busy) return;
            if (inactive || picking || covered || token.IsCancellationRequested || turns is not { Automatic: >= 0 }) Toggle();
            else Turn((uint)turns.Automatic);
        };
        viewport.Unloaded += (_, _) => timer.Stop();
        var settingsButton = Tool("reader.preferences", L("本书阅读偏好", "This book"), "\uE713", () => EditReading(false, key));
        settingsButton.IsEnabled = !library.ReadOnly;
        buttons.Children.Add(Row(smaller, zoom, fit, picture, play, settingsButton));
        Arrange(buttons, 264, 3);
        page.Children.Add(buttons);
        page.Children.Add(viewport);
        strip.Scrolled += (number, offset) => Turn(number, offset);

        async void Turn(uint requested, double? offset = null, bool reopen = false)
        {
            if (busy || token.IsCancellationRequested) return;
            busy = true;
            picture.IsEnabled = previous.IsEnabled = next.IsEnabled = jump.IsEnabled = chapters.IsEnabled =
                modes.IsEnabled = directions.IsEnabled = false;
            try
            {
                var images = new Dictionary<uint, WriteableBitmap>();
                var source = reading;
                if (!library.ReadOnly) notice.IsOpen = false;
                if (source == null || reopen)
                {
                    if (online != null)
                    {
                        source = await online.Open(token);
                        requested = Reading.Clamp(online.FromEnd && reading == null ? source.Total : requested, source.Total);
                    }
                    else if (Library.IsPdf(book))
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
                        var entryKey = source?.Entry(requested)?.Key ?? (destination.GoToPage.HasValue ? destination.PageKey : null);
                        var comic = await Task.Run(() => entryKey == null ? library.Index(book, token)
                            : Archive.Index(path, false, entryKey, requested, token), token);
                        token.ThrowIfCancellationRequested();
                        requested = comic.Resume;
                        source = new((uint)comic.Pages.Length, comic);
                        missing = comic.Missing ? requested : null;
                    }
                }
                async Task<WriteableBitmap> Load(uint page)
                {
                    if (!reopen && strip.Bitmap(page) is { } cached) return cached;
                    if (online != null) return await online.Image(page, token);
                    return source.Entry(page) is { } entry ? await ComicSource.Render(path, entry.Key, token)
                                                           : (await PdfSource.Render(path, page, 2048, token)).Image;
                }
                var planned = source.Turns(requested, mode, online?.Nearby.Previous != null, online?.Nearby.Next != null);
                uint span = planned.Count;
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
                            if (!token.IsCancellationRequested) Warn(L("相邻页面无法预载，可手动翻页重试。", "Cannot preload nearby pages. Turn the page to retry."));
                        }
                    }
                }
                token.ThrowIfCancellationRequested();
                if (source != reading && source.Comic is { } archive)
                {
                    starts = source.Starts;
                    chapters.ItemsSource = starts.Select(i => archive.Pages[i].Label).ToArray();
                    chapters.Visibility = Visibility.Visible;
                }
                online?.Report(null);
                strip.Display(source, requested, images, new(mode, direction), offset);
                reading = source;
                turns = planned;
                index = requested;
                jump.Maximum = reading.Total;
                jump.Value = Reading.Number(index);
                chapters.SelectedIndex = online?.Index ?? Array.FindLastIndex(starts, n => n <= index);
                status.Text = (span == 2 ? $"–{Reading.Number(index + 1)} " : "") + $"/ {reading.Total}";
                if (controls.Remove("retry", out var retry)) page.Children.Remove(retry);
                bool firstPage = !opened;
                opened = true;
                if (!library.State.PrivateReading && here.Visit == null && (online != null || library.Favorites.Contains(book)))
                {
                    // Chapter changes use a copy of the current location.
                    // Only opening a new reader creates a fresh visit.
                    var visit = Guid.NewGuid().ToString("N");
                    here = here with { Visit = visit };
                    lastRead = MarkRead(lastRead, online?.Detail.Book ?? library.LocalBook(book), visit);
                }
                if (missing == requested)
                    Warn(L("原来的章节或页面已缺失，已按保存的页码定位。翻页后会更新阅读记录。", "The original chapter or page is missing. Using the saved page number until you turn the page."));
                else if (!library.ReadOnly && !library.State.PrivateReading)
                {
                    try
                    {
                        missing = null;
                        if (online == null) library.Record(book, index, reading.Entry(index), firstPage);
                        else library.RecordOnline(online.Detail.Book, online.Chapter, index, reading.Total);
                    }
                    catch (Exception) { Warn(L("无法保存页码，请检查存储空间和访问权限。", "Cannot save position. Check free space and permissions.")); }
                }
            }
            catch (OperationCanceledException) { }
            catch (Exception error)
            {
                if (token.IsCancellationRequested) return;
                if (reading != null)
                {
                    jump.Value = Reading.Number(index);
                    chapters.SelectedIndex = online?.Index ?? Array.FindLastIndex(starts, n => n <= index);
                }
                status.Text = L("加载失败", "Loading failed");
                online?.Report(error);
                Warn(error is InvalidDataException or SourceFailure ? SourceMessage(error) :
                    online == null ? L("无法打开该页，请检查书库副本和访问权限。", "Cannot open this page. Check your library copy and permissions.") : L("无法读取在线页面，请检查网络后重试。", "Cannot load the online page. Check your connection."));
                if (controls.Remove("retry", out var retry)) page.Children.Remove(retry);
                page.Children.Insert(page.Children.IndexOf(viewport),
                    ActionButton(L("重试", "Retry"), "\uE72C", () => Turn(requested, reopen: true), "retry"));
            }
            finally
            {
                if (!token.IsCancellationRequested)
                {
                    previous.IsEnabled = turns?.Previous != null;
                    next.IsEnabled = turns?.Next != null;
                    jump.IsEnabled = reading != null;
                    picture.IsEnabled = reading != null && missing != index;
                    chapters.IsEnabled = reading != null || online != null;
                    modes.IsEnabled = directions.IsEnabled = true;
                }
                busy = false;
            }
        }
        Turn(index);
    }
}
