using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private static string HomeLabel(HomeOrigin origin)
    {
        var label = origin.Label;
        if (origin.Additional is { Length: > 0 } others)
            label += L($" · {others.Length + 1} 个来源", $" · {others.Length + 1} sources");
        if (origin.Tags is { Length: > 0 } tags)
            label += L($" · {tags.Length} 个标签", $" · {tags.Length} tags");
        return label;
    }

    // Only request menu metadata while editing. Load books after the user has
    // confirmed the selected sources, granted access and saved the module.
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
                Header = feed.IsRanking ? L("漫画源", "Source") : L("主漫画源", "Primary source"), HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = options.Select(s => $"{s.Name} · {s.Key}").ToArray(),
                SelectedIndex = Math.Max(0, Array.FindIndex(options, s => s.Key == feed.Online?.Key))
            };
            if (!await Ask(L("首页内容来源", "Home content"), pick, L("下一步", "Next"), token)) return null;
            var item = options[pick.SelectedIndex];
            var channels = feed.IsRanking ? HomeOnline.Periods(item)
                : (await shelf.Browse<BrowseInfo>(new { op = "browseInfo", key = item.Key, kind = "discover" }, token)).Discover;
            var previous = feed.Online?.Key == item.Key ? feed.Online : null;
            var channel = new ComboBox
            {
                Header = feed.IsRanking ? L("排行周期", "Ranking period") : L("推荐栏目", "Discovery feed"),
                ItemsSource = channels.Select(c => c.Title).ToArray(), HorizontalAlignment = HorizontalAlignment.Stretch,
                SelectedIndex = channels.Length == 0 ? -1 : Math.Max(0, Array.FindIndex(channels, c => c.Id == previous?.Channel))
            };
            var choices = new StackPanel { Spacing = 12 };
            if (channels.Length > 0) choices.Children.Add(channel);
            var extras = new List<(CheckBox Box, SourceItem Item)>();
            var tags = new TextBox
            {
                Header = L("标签（可选）", "Tags (optional)"),
                PlaceholderText = L("多个标签用逗号分隔", "Separate tags with commas"),
                Text = string.Join(", ", previous?.Tags ?? [])
            };
            if (!feed.IsRanking)
            {
                var sources = new StackPanel { Spacing = 4 };
                foreach (var source in options.Where(candidate => candidate.Key != item.Key))
                {
                    string name = $"{source.Name} · {source.Key}";
                    var box = Identify(new CheckBox
                    {
                        Content = Text(name), Tag = source.Key,
                        IsChecked = previous?.Additional?.Any(binding => binding.Key == source.Key) == true
                    }, "home.extra." + source.Key, name);
                    extras.Add((box, source));
                    sources.Children.Add(box);
                }
                if (extras.Count > 0)
                {
                    choices.Children.Add(Text(L("其他漫画源（可多选）", "Additional sources (optional)")));
                    choices.Children.Add(new ScrollViewer { Content = sources, MaxHeight = 144 });
                }
                choices.Children.Add(tags);
                choices.Children.Add(Text(L("有标签时优先使用匹配分类，找不到时搜索。留空则使用上方栏目和其他来源的首个栏目。",
                    "Tags use matching categories or search. Leave blank to use the selected feed and the first feed of each additional source.")));
            }
            var hint = Text("");
            choices.Children.Add(hint);
            void Configure(ContentDialog dialog)
            {
                void Validate()
                {
                    var terms = HomeOrigin.ParseTags(tags.Text);
                    channel.IsEnabled = terms.Length == 0;
                    string? error = null;
                    if (!HomeOrigin.ValidTags(terms))
                        error = L("最多 32 个标签，请检查标签长度。", "Use up to 32 tags and check their length.");
                    else if (extras.Count(option => option.Box.IsChecked == true) >= HomeOrigin.MaxSources)
                        error = L("含主漫画源最多选择 64 个来源。", "Choose up to 64 sources including the primary source.");
                    else if (terms.Length == 0 && channel.SelectedIndex < 0)
                        error = L("此来源没有推荐栏目，请输入标签或选择其他来源。", "This source has no discovery feed. Enter tags or choose another source.");
                    dialog.IsPrimaryButtonEnabled = error == null;
                    hint.Text = error ?? L("选择后，请为这份模块重新授权并保存。", "Allow this module to access the selected sources, then save.");
                }
                channel.SelectionChanged += (_, _) => Validate();
                tags.TextChanged += (_, _) => Validate();
                foreach (var (box, _) in extras)
                {
                    box.Checked += (_, _) => Validate();
                    box.Unchecked += (_, _) => Validate();
                }
                Validate();
            }
            if (!await Ask(item.Name, choices, L("选择", "Select"), token, Configure)) return null;
            var terms = HomeOrigin.ParseTags(tags.Text);
            var added = extras.Where(option => option.Box.IsChecked == true)
                .Select(option => new HomeBinding(option.Item.Key, option.Item.ScriptDigest)).ToArray();
            var entry = terms.Length == 0 ? channels[channel.SelectedIndex] : null;
            var origin = new HomeOrigin(item.Key, item.ScriptDigest, entry?.Id ?? "",
                entry == null ? item.Name : $"{item.Name} · {entry.Title}",
                Additional: added.Length == 0 ? null : added, Tags: terms.Length == 0 ? null : terms);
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
            var resume = owner.onlineRotation;
            int batch = resume != null && resume.Matches(feed, date) ? resume.Number : 0;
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
                string source = feed.Online!.Label;
                if (feed.Online.Additional is { Length: > 0 })
                {
                    source = session!.SourceName(book);
                    text.Children.Add(Text(source, "CaptionTextBlockStyle"));
                }
                if (book.Subtitle.Length > 0) text.Children.Add(Text(book.Subtitle));
                var body = new Grid { ColumnSpacing = 12 };
                body.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                body.ColumnDefinitions.Add(new ColumnDefinition());
                body.Children.Add(Artwork(book.Key, book.Cover, feed.View == FeedView.Carousel ? 108 : 72, token));
                Grid.SetColumn(text, 1);
                body.Children.Add(text);
                var button = owner.ButtonFor(body, $"{title} · {book.Subtitle} · {source}", () => Open(book, id), id, "ShelfCard");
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
                    session ??= new HomeOnline(owner.library, shelf, feed, resume);
                    var today = owner.HomeDate();
                    if (date != today) { date = today; batch = 0; }
                    else if (shuffle) batch = batch == int.MaxValue ? 0 : batch + 1;
                    if (shuffle) owner.carouselSelection.Remove(feed.Id);
                    var result = await session.Load(date, batch, token, more, refresh);
                    token.ThrowIfCancellationRequested();
                    if (!feed.IsRanking) owner.onlineRotation = session.Rotation;
                    area.Children.Clear();
                    var tools = Row(owner.ActionButton(L("刷新", "Refresh"), "\uE72C", () => Load(refresh: true), prefix + ".refresh"));
                    if (result.CanShuffle)
                        tools.Children.Add(owner.ActionButton(L("换一批", "Shuffle"), "\uE8B1", () => Load(shuffle: true), prefix + ".shuffle"));
                    area.Children.Add(tools);
                    var cards = result.Books.Select(Card).ToArray();
                    if (cards.Length == 0) area.Children.Add(Text(L("暂无符合条件的漫画。", "No matching comics.")));
                    else if (feed.View == FeedView.Carousel)
                        owner.Carousel(area, feed.Id, HomeLabel(feed.Online!), result.Books.Select(Library.ReaderKey).ToArray(), cards);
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
