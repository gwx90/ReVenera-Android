using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private Grid Artwork(string key, string reference, double width, CancellationToken active) =>
            Thumbnail(width, active, reference.Length == 0 ? null :
                t => ComicSource.Online(shelf, key, reference, true, t));

        private Grid LocalArtwork(string name, LocalPicture? page, double width, CancellationToken active) =>
            Thumbnail(width, active, async t =>
            {
                var path = owner.library.FileFor(name);
                return Library.IsPdf(name)
                    ? (await PdfSource.Render(path, page?.Page ?? 0, 480, t)).Image
                    : await ComicSource.Render(path, page?.Key, t, thumbnail: true);
            });

        private static Grid Thumbnail(double width, CancellationToken active,
                                      Func<CancellationToken, Task<WriteableBitmap>>? fetch)
        {
            var frame = new Grid { Width = width, Height = width * 4 / 3 };
            var placeholder = Icon("\uE8F1");
            frame.Children.Add(placeholder);
            if (fetch == null) return frame;
            var image = new Image { Stretch = Stretch.Uniform };
            frame.Children.Add(image);
            // A long list should only fetch covers near the viewport. Never give
            // an untrusted image reference to the XAML URI loader.
            CancellationTokenSource? loading = null;
            image.EffectiveViewportChanged += async (_, args) =>
            {
                if (active.IsCancellationRequested) return;
                var bounds = args.EffectiveViewport;
                if (bounds.Bottom < -240 || bounds.Top > frame.Height + 240 || bounds.Height <= 0)
                {
                    loading?.Cancel();
                    loading = null;
                    image.Source = null;
                    placeholder.Visibility = Visibility.Visible;
                    return;
                }
                if (image.Source != null || loading != null) return;
                using var scope = CancellationTokenSource.CreateLinkedTokenSource(active);
                loading = scope;
                try
                {
                    var bitmap = await fetch(scope.Token);
                    scope.Token.ThrowIfCancellationRequested();
                    image.Source = bitmap;
                    placeholder.Visibility = Visibility.Collapsed;
                }
                catch (Exception) { } // Titles and navigation survive missing covers.
                finally { if (loading == scope) loading = null; }
            };
            image.Unloaded += (_, _) =>
            {
                loading?.Cancel();
                loading = null;
                image.Source = null;
            };
            return frame;
        }

        private async Task OpenTag(SourceItem source, OnlineDetails detail, OnlineTag tag, string focus)
        {
            var target = await shelf.Browse<TagDestination>(detail.TagRequest(tag, source.ScriptDigest, source.SessionId), token);
            token.ThrowIfCancellationRequested();
            bool search = target.Kind == "search";
            if (search) owner.SaveSearch(target.Keyword);
            owner.Navigate(new(search ? Section.Search : Section.Categories, Browse: new()
            {
                Keyword = target.Keyword, Draft = target.Keyword, Source = source.Key,
                Tag = target, TagScript = source.ScriptDigest
            }), focus);
        }

        private void Tags(StackPanel area, string key, string[] tags, string prefix,
                          SourceItem? source = null, OnlineDetails? detail = null, Dictionary<string, string>? labels = null)
        {
            if (tags.Length == 0) return;
            var grid = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
            int index = 0;
            var entries = detail?.DisplayTags ?? tags.Select(t => new OnlineTag(t, "", labels?.GetValueOrDefault(t) ?? t)).ToArray();
            foreach (var tag in entries.Where(t => !string.IsNullOrWhiteSpace(t.Keyword)).Distinct())
            {
                string id = prefix + "." + index++;
                grid.Children.Add(owner.ButtonFor(Text(tag.Label, "CaptionTextBlockStyle"), L("搜索标签 ", "Search tag ") + tag.Label,
                    () =>
                    {
                        if (source != null && detail != null) Run(() => OpenTag(source, detail, tag, id), id);
                        else owner.OpenSearch(tag.Keyword, key, id);
                    }, id));
            }
            Arrange(grid, 120, 6);
            area.Children.Add(grid);
        }

        private void Cards(StackPanel area, SourceItem source, IReadOnlyList<OnlineBook> books,
                           CancellationToken active, string prefix, bool ranked = false)
        {
            var cards = new Grid { RowSpacing = 12, ColumnSpacing = 12 };
            for (int index = 0; index < books.Count; index++)
            {
                var book = books[index];
                if (book.Key != source.Key) continue;
                string id = $"{prefix}.{source.Key}.{index}";
                string title = ranked ? $"{index + 1:00}  {book.Title}" : book.Title;
                var info = new StackPanel { Spacing = 4, VerticalAlignment = VerticalAlignment.Center };
                info.Children.Add(Text(title, "BodyStrongTextBlockStyle"));
                if (book.Subtitle.Length > 0) info.Children.Add(Text(book.Subtitle));
                info.Children.Add(Text(source.Name, "CaptionTextBlockStyle"));
                var cover = new Grid { ColumnSpacing = 12 };
                cover.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                cover.ColumnDefinitions.Add(new ColumnDefinition());
                cover.Children.Add(Artwork(book.Key, book.Cover, 72, active));
                Grid.SetColumn(info, 1);
                cover.Children.Add(info);
                var card = new StackPanel { Spacing = 8 };
                if (book.Details)
                    card.Children.Add(owner.ButtonFor(cover, L($"打开 {title}，{book.Subtitle}，来自 {source.Name}", $"Open {title}, {book.Subtitle}, from {source.Name}"), () =>
                        owner.Navigate(new(owner.here.Section, Online: new(book)), id), id, "ShelfCard"));
                else card.Children.Add(Identify(cover, id, title + L("，来自 ", ", from ") + source.Name));
                if (source.Search) Tags(card, book.Key, book.Tags, id + ".tag", labels: book.TagLabels);
                cards.Children.Add(card);
            }
            Arrange(cards, 288, 3);
            area.Children.Add(cards);
        }

        private async void Details(StackPanel body, ShelfState state, Work work, CancellationToken active)
        {
            if (work.Detail == null) work.Reversed = owner.library.State.ReverseChapters;
            string key = work.Book.Key;
            if (work.Offline)
            {
                try
                {
                    var offline = await shelf.Browse<OnlineDetails>(new { op = "offlineDetail", key, id = work.Book.Id }, active);
                    if (!offline.Book.Same(work.Book)) throw new SourceFailure("wrong_source");
                    active.ThrowIfCancellationRequested();
                    owner.Saved(() => owner.library.LinkHistory(offline));
                    work.Detail = offline;
                    if (owner.here.Reading) OpenReader(body, work, null);
                    else
                    {
                        body.Children.Add(Heading(offline.Book.Title));
                        body.Children.Add(Text(L("已下载到本机", "Downloaded on this device")));
                        Chapters(body, work, offline);
                        owner.RestoreOnline();
                    }
                }
                catch (Exception e)
                {
                    if (!active.IsCancellationRequested)
                    {
                        body.Children.Add(Text(e is SourceFailure f ? SourceMessage(f) : L("无法读取本机下载的章节。", "Cannot read downloaded chapters.")));
                        body.Children.Add(owner.ActionButton(L("查看下载", "View downloads"), Destinations[Section.Downloads].Icon,
                            () => owner.Select(Section.Downloads), "online.downloads"));
                    }
                }
                return;
            }
            var item = state.Items.FirstOrDefault(i => i.Key == key);
            if (item == null)
            {
                body.Children.Add(Text(L("此漫画源已移除。", "This source was removed.")));
                body.Children.Add(owner.ActionButton(L("管理漫画源", "Manage sources"), Destinations[Section.Sources].Icon,
                    () => owner.Select(Section.Sources), "sources.manage"));
                return;
            }
            if (!item.Enabled)
            {
                Failure(body, item, new SourceFailure("disabled"), null);
                return;
            }
            try
            {
                if (work.Detail == null || work.Revision != Revision(item))
                {
                    body.Children.Add(Identify(new ProgressBar { IsIndeterminate = true }, "online.loading", L("正在读取漫画详情", "Loading comic details")));
                    var result = await shelf.Browse<OnlineDetails>(new { op = "detail", key, item.ScriptDigest, item.SessionId, id = work.Book.Id }, active);
                    active.ThrowIfCancellationRequested();
                    if (result.Book.Key != key || result.Book.Id != work.Book.Id) throw new SourceFailure("wrong_source");
                    owner.Saved(() => owner.library.LinkHistory(result));
                    work.Detail = result;
                    work.Revision = Revision(item);
                    body.Children.Clear();
                }
                var detail = work.Detail;
                if (owner.here.Reading)
                {
                    OpenReader(body, work, item);
                    return;
                }
                body.Children.Add(Heading(detail.Book.Title));
                body.Children.Add(Row(Text(item.Name, "BodyStrongTextBlockStyle"),
                    owner.ActionButton(L("刷新详情", "Refresh details"), "\uE72C", () =>
                    {
                        work.Detail = null;
                        owner.Show(owner.here);
                    }, "online.detail.refresh")));
                var metadata = new Grid { ColumnSpacing = 16 };
                metadata.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                metadata.ColumnDefinitions.Add(new ColumnDefinition());
                metadata.Children.Add(Artwork(key, detail.Book.Cover, 112, active));
                var summary = new StackPanel { Spacing = 8 };
                if (detail.Author.Length != 0) summary.Children.Add(Text(L("作者 · ", "Author · ") + detail.Author));
                if (detail.Rating.Length != 0) summary.Children.Add(Text(L("评分 · ", "Rating · ") + detail.Rating));
                if (detail.Book.Subtitle.Length > 0 && detail.Book.Subtitle != detail.Author)
                    summary.Children.Add(Text(detail.Book.Subtitle));
                if (detail.Description.Length != 0) summary.Children.Add(Text(detail.Description));
                Grid.SetColumn(summary, 1);
                metadata.Children.Add(summary);
                body.Children.Add(metadata);
                AddBookActions(body, detail);
                if (item.Search || detail.TagTarget)
                    Tags(body, key, detail.Book.Tags, "online.tag", item, detail);
                else if (detail.Book.Tags.Length > 0)
                    body.Children.Add(Text(string.Join(" · ", detail.DisplayTags.Select(tag => tag.Label)), "CaptionTextBlockStyle"));
                if (detail.Chapters.Length != 0) Chapters(body, work, detail);
                if (detail.Thumbnails.Length != 0)
                {
                    body.Children.Add(Heading(L("预览", "Preview"), true));
                    var strip = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                    int number = 0;
                    foreach (var reference in detail.Thumbnails)
                    {
                        string label = L("预览图 ", "Preview ") + ++number;
                        strip.Children.Add(CommandImage(label, reference, key, "online.preview." + number, active));
                    }
                    Arrange(strip, 152, 6);
                    body.Children.Add(strip);
                }
                var related = owner.library.Visible(detail.Related);
                if (related.Length != 0)
                {
                    body.Children.Add(Heading(L("相关推荐", "Related"), true));
                    Cards(body, item, related, active, "online.related");
                }
                var comments = owner.library.VisibleComments(detail.Comments);
                if (comments.Length != 0)
                {
                    body.Children.Add(Heading(L("评论", "Comments"), true));
                    foreach (string text in comments) body.Children.Add(Text(text));
                }
                owner.RestoreOnline();
            }
            catch (Exception error)
            {
                if (active.IsCancellationRequested) return;
                body.Children.Clear();
                Failure(body, item, error, () => owner.Show(owner.here));
            }
        }

        private void OpenReader(StackPanel body, Work work, SourceItem? item)
        {
            var detail = work.Detail!;
            int? selected = owner.here.Chapter is { } chapter
                ? Library.ChapterIndex(detail, chapter) : null;
            var target = owner.library.Target(detail, complete: !work.Offline, selected);
            int index = target.Index;
            if (index < 0 && owner.here.Chapter == null && detail.Chapters.Length > 0)
            {
                owner.Show(owner.here with { Reading = false });
                return;
            }
            if (index < 0 || index >= detail.Chapters.Length)
            {
                body.Children.Add(Text(L("此章节不可用，请返回详情重新选择。", "Chapter unavailable. Choose another one in Details.")));
                return;
            }
            owner.here = owner.here with { Chapter = detail.Chapters[index] };
            owner.Reader(detail.Book.Title, new OnlineReader(shelf, detail, index, target.Page, owner.here.FromEnd, work.Offline, error =>
            {
                body.Children.Clear();
                if (item != null && error is SourceFailure { Code: "login_required" or "login_expired" } failure)
                    Failure(body, item, failure, null);
            }));
        }

        private Button CommandImage(string label, string reference, string key, string id, CancellationToken active, bool caption = false)
        {
            return owner.ButtonFor(caption ? label : Artwork(key, reference, 112, active), label, () => Run(async () =>
            {
                var bitmap = await ComicSource.Online(shelf, key, reference, false, active);
                await Preview(label, bitmap);
            }, id), id);
        }

        private async Task Preview(string label, WriteableBitmap bitmap)
        {
            var view = new ScrollViewer
            {
                ZoomMode = ZoomMode.Enabled, MinZoomFactor = 1, MaxZoomFactor = 5,
                HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                Content = new Image { Source = bitmap, Stretch = Stretch.Uniform, Width = 312,
                    Height = Math.Clamp(owner.nav.ActualHeight - 260, 160, 520) }
            };
            var dialog = Dialog(label, view, "");
            dialog.CloseButtonText = L("关闭", "Close");
            await Show(dialog);
        }

        private void Chapters(StackPanel body, Work work, OnlineDetails detail)
        {
            void Open(int index, string id) => owner.Navigate(
                owner.here with { Chapter = detail.Chapters[index], Reading = true }, id);
            var target = owner.library.Target(detail, complete: !work.Offline);
            bool standalone = detail.Chapters.Length == 1 && detail.Chapters[0].Id.Length == 0;
            string title = L("开始阅读", "Start reading");
            if (target.Kind == ReaderTargetKind.Resumed)
            {
                var episode = detail.Chapters[target.Index];
                var label = standalone ? "" : episode.Label + " · ";
                var pageNumber = Reading.Number(target.Page);
                title = L($"继续阅读 · {label}第 {pageNumber} 页", $"Continue reading · {label}Page {pageNumber}");
            }
            bool missing = target.Kind == ReaderTargetKind.Missing;
            if (missing)
                body.Children.Add(Text(L("当前目录中找不到上次阅读的章节，已保留原进度。请选择要打开的章节。",
                    "Your last chapter is unavailable here. Your position is saved. Choose a chapter to read.")));
            if (!missing || standalone)
                body.Children.Add(owner.ButtonFor(Text(title), title, () => Open(missing ? 0 : target.Index, "online.read"),
                    "online.read", "AccentButtonStyle"));
            if (standalone) return;
            var positions = owner.library.ChapterMarks(detail, complete: !work.Offline);
            var chapters = new StackPanel { Spacing = 12 };
            void ListChapters()
            {
                chapters.Children.Clear();
                var order = Enumerable.Range(0, detail.Chapters.Length);
                foreach (var group in (work.Reversed ? order.Reverse() : order).GroupBy(i => detail.Chapters[i].Group))
                {
                    if (group.Key.Length > 0) chapters.Children.Add(Heading(group.Key, true));
                    var choices = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                    foreach (int index in group)
                    {
                        var chapter = detail.Chapters[index];
                        string id = "online.chapter." + index;
                        var text = string.IsNullOrWhiteSpace(chapter.Title) ? L($"第 {index + 1} 话", $"Chapter {index + 1}") : chapter.Title;
                        string progress = positions[index] is { } mark
                            ? L($" · 第 {Reading.Number(mark.Page)} 页", $" · Page {Reading.Number(mark.Page)}") : "";
                        choices.Children.Add(owner.ButtonFor(Text(text + progress), L("阅读 ", "Read ") + chapter.Label + progress,
                            () => Open(index, id), id));
                    }
                    Arrange(choices, 168, 5);
                    chapters.Children.Add(choices);
                }
            }
            if (detail.Chapters.Length > 1)
            {
                var reverse = Identify(new ToggleSwitch
                {
                    Header = L("章节顺序", "Chapter order"), OnContent = L("倒序", "Descending"), OffContent = L("正序", "Ascending"), IsOn = work.Reversed
                }, "online.reverse", L("章节倒序", "Reverse order"));
                owner.controls["online.reverse"] = reverse;
                reverse.Toggled += (_, _) => { work.Reversed = reverse.IsOn; ListChapters(); };
                body.Children.Add(reverse);
            }
            ListChapters();
            body.Children.Add(chapters);
        }
    }
}
