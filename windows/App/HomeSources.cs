using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    // Only the source and channel the user selected can appear in this instance.
    // Fetch menu metadata on demand, never a preview page while editing.
    private async Task<HomeOrigin?> ChooseHomeSource(HomeFeed feed)
    {
        var token = change.Token;
        try
        {
            var shelf = await OpenShelf();
            var state = await shelf.Browse<ShelfState>(new { op = "state" }, token);
            var options = state.Items.Where(s => s.Enabled && (!feed.IsRanking || s.Ranking.Length != 0)).ToArray();
            if (options.Length == 0)
            {
                Warn(feed.IsRanking ? L("请先添加支持排行的漫画源。", "Add a source with rankings first.")
                                    : L("请先添加并启用漫画源。", "Add and enable a comic source first."));
                return null;
            }
            var pick = new ComboBox
            {
                Header = L("漫画源", "Source"), HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = options.Select(s => $"{s.Name} · {s.Key}").ToArray(),
                SelectedIndex = Math.Max(0, Array.FindIndex(options, s => s.Key == feed.Online?.Key))
            };
            if (!await Ask(L("首页内容来源", "Home content"), pick, L("下一步", "Next"), token)) return null;
            var item = options[pick.SelectedIndex];
            var channels = feed.IsRanking ? HomeOnline.Periods(item)
                : (await shelf.Browse<BrowseInfo>(new { op = "browseInfo", key = item.Key, kind = "discover" }, token)).Discover;
            if (channels.Length == 0)
            {
                Warn(L("此来源没有推荐栏目，请选择其他漫画源。", "This source has no discovery feeds. Choose another source."));
                return null;
            }
            var channel = new ComboBox
            {
                Header = feed.IsRanking ? L("排行周期", "Ranking period") : L("推荐栏目", "Discovery feed"),
                ItemsSource = channels.Select(c => c.Title).ToArray(), HorizontalAlignment = HorizontalAlignment.Stretch,
                SelectedIndex = Math.Max(0, Array.FindIndex(channels, c => item.Key == feed.Online?.Key && c.Id == feed.Online.Channel))
            };
            var choices = new StackPanel { Spacing = 12 };
            choices.Children.Add(channel);
            choices.Children.Add(Text(L("选择后，请为这份模块重新授权并保存。", "Allow this module to read the selected source, then save.")));
            if (!await Ask(item.Name, choices, L("选择", "Select"), token)) return null;
            var entry = channels[channel.SelectedIndex];
            var origin = new HomeOrigin(item.Key, item.ScriptDigest, entry.Id, $"{item.Name} · {entry.Title}");
            if (!origin.Valid) throw new SourceFailure("invalid_source");
            return origin;
        }
        catch (Exception error)
        {
            if (!token.IsCancellationRequested) Warn(SourceMessage(error is SourceFailure ? error : new SourceFailure("source_error")));
            return null;
        }
    }

    private sealed partial class SourcePane
    {
        internal void HomeSection(StackPanel area, HomeFeed feed, DateOnly date)
        {
            string prefix = "home." + feed.Id;
            HomeOnline? session = null;
            int batch = feed.IsRanking ? 0 : owner.dailyBatch;
            bool loading = false;

            void Error(Exception error)
            {
                if (token.IsCancellationRequested) return;
                area.Children.Clear();
                area.Children.Add(Text(SourceMessage(error is SourceFailure ? error : new SourceFailure("source_error"))));
                area.Children.Add(Row(owner.ActionButton(L("重试", "Retry"), "\uE72C", () => Load(refresh: true), prefix + ".retry"),
                    owner.ActionButton(L("管理漫画源", "Manage sources"), "\uE713", () => owner.Select(Section.Sources), prefix + ".sources")));
            }

            async void Open(OnlineBook book, string id)
            {
                if (loading || token.IsCancellationRequested) return;
                try
                {
                    if (await session!.CanOpen(book, token))
                        owner.Navigate(new(Section.Home, Online: new(book)), id);
                    else Error(new SourceFailure("stale"));
                }
                catch (Exception error) { Error(error); }
            }

            Button Card(OnlineBook book, int index)
            {
                string id = prefix + ".book." + index;
                string title = feed.IsRanking ? $"{index + 1:D2}  {book.Title}" : book.Title;
                var text = new StackPanel { Spacing = 8, VerticalAlignment = VerticalAlignment.Center };
                var heading = Text(title, "BodyStrongTextBlockStyle");
                if (feed.View == FeedView.Carousel) { heading.MaxLines = 2; heading.TextTrimming = TextTrimming.CharacterEllipsis; }
                text.Children.Add(heading);
                if (book.Subtitle.Length > 0) text.Children.Add(Text(book.Subtitle));
                var body = new Grid { ColumnSpacing = 12 };
                body.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                body.ColumnDefinitions.Add(new ColumnDefinition());
                body.Children.Add(Artwork(book.Key, book.Cover, feed.View == FeedView.Carousel ? 108 : 72, token));
                Grid.SetColumn(text, 1);
                body.Children.Add(text);
                var button = owner.ButtonFor(body, $"{title} · {book.Subtitle} · {feed.Online!.Label}", () => Open(book, id), id, "ShelfCard");
                button.IsEnabled = book.Details;
                return button;
            }

            async void Load(bool more = false, bool refresh = false, bool shuffle = false)
            {
                if (loading || token.IsCancellationRequested ||
                    !owner.library.Permits(feed, shuffle || refresh || more ? "refresh" : "read")) return;
                loading = true;
                foreach (var id in owner.controls.Keys.Where(id => id.StartsWith(prefix + ".", StringComparison.Ordinal)).ToArray())
                    owner.controls.Remove(id);
                area.Children.Clear();
                area.Children.Add(new ProgressBar { IsIndeterminate = true });
                try
                {
                    shelf = await owner.OpenShelf();
                    token.ThrowIfCancellationRequested();
                    session ??= new HomeOnline(owner.library, shelf, feed);
                    var today = owner.HomeDate();
                    if (date != today) { date = today; batch = 0; }
                    else if (shuffle) batch = batch == int.MaxValue ? 0 : batch + 1;
                    if (shuffle) owner.carouselSelection.Remove(feed.Id);
                    var result = await session.Load(date, batch, token, more, refresh);
                    token.ThrowIfCancellationRequested();
                    if (!feed.IsRanking) owner.dailyBatch = batch;
                    area.Children.Clear();
                    var tools = Row(owner.ActionButton(L("刷新", "Refresh"), "\uE72C", () => Load(refresh: true), prefix + ".refresh"));
                    if (result.CanShuffle)
                        tools.Children.Add(owner.ActionButton(L("换一批", "Shuffle"), "\uE8B1", () => Load(shuffle: true), prefix + ".shuffle"));
                    area.Children.Add(tools);
                    var cards = result.Books.Select(Card).ToArray();
                    if (cards.Length == 0) area.Children.Add(Text(L("暂无符合条件的漫画。", "No matching comics.")));
                    else if (feed.View == FeedView.Carousel)
                        owner.Carousel(area, feed.Id, feed.Online!.Label, result.Books.Select(b => b.Id).ToArray(), cards);
                    else
                    {
                        var grid = new Grid { RowSpacing = 12, ColumnSpacing = 12 };
                        foreach (var card in cards) grid.Children.Add(card);
                        Arrange(grid, 272, feed.View == FeedView.Grid ? 3 : 1);
                        area.Children.Add(grid);
                    }
                    if (result.More)
                        area.Children.Add(owner.ActionButton(L("加载更多", "Load more"), "\uE710", () => Load(more: true), prefix + ".more"));
                    if (shuffle || more || refresh)
                    {
                        var id = prefix + (more && result.More ? ".more" : shuffle && result.CanShuffle ? ".shuffle" : ".refresh");
                        owner.controls[id].Focus(FocusState.Keyboard);
                    }
                }
                catch (Exception error) { Error(error); }
                finally { loading = false; }
            }
            Load();
        }
    }
}
