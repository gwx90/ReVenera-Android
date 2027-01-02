using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private static readonly string[] Languages = ["", "zh", "en", "ja"];
        private sealed record Channel(string Kind, string Id, string Label);

        private void FeedSection(StackPanel body, SourceItem item, CancellationToken active)
        {
            string key = item.Key;
            bool search = owner.OnlineSearch;
            bool category = owner.here.Section == Section.Categories;
            var feed = Feed(item);
            var form = new StackPanel { Spacing = 8 };
            var list = new StackPanel { Spacing = 12 };
            var foot = new StackPanel { Spacing = 8 };
            body.Children.Add(form);
            body.Children.Add(list);
            body.Children.Add(foot);
            CancellationTokenSource? pending = null;

            void RenderForm(BrowseInfo info, BrowseFilter[] filters, Channel[] channels)
            {
                form.Children.Clear();
                var fields = new Grid { ColumnSpacing = 12, RowSpacing = 8 };
                if (channels.Length > 0)
                {
                    int selected = Array.FindIndex(channels, c => (c.Kind, c.Id) == (feed.Kind, feed.Channel));
                    fields.Children.Add(owner.Choice("sources.period", category ? L("分类", "Categories") : L("发现与排行", "Explore and rankings"),
                        channels.Select(c => c.Label).ToArray(), selected, index =>
                        {
                            if (active.IsCancellationRequested || index == selected) return;
                            feed.Kind = channels[index].Kind;
                            feed.Channel = channels[index].Id;
                            feed.CategoryFilters = null;
                            feed.Options = [];
                            feed.Reset();
                            Load(focus: "sources.period");
                        }));
                }
                feed.BindFilters(filters);
                for (int i = 0; i < filters.Length; i++)
                {
                    int field = i;
                    string id = $"online.filter.{key}.{field}";
                    var filter = filters[i];
                    if (filter.Options.Length == 0) continue;
                    int chosen = Array.FindIndex(filter.Options, o => o.Id == feed.Options[field]);
                    fields.Children.Add(owner.Choice(id, filter.Title, filter.Options.Select(c => c.Title).ToArray(),
                        chosen, index =>
                        {
                            if (active.IsCancellationRequested || chosen == index) return;
                            feed.Options[field] = filter.Options[index].Id;
                            feed.Reset();
                            Load(focus: id);
                        }));
                }
                if (search && SearchScope.SupportsLanguage(key, View.Keyword))
                {
                    string id = "online.language." + key;
                    fields.Children.Add(owner.Choice(id, L("语言", "Language"), [L("跟随来源", "Source default"), L("中文", "Chinese"), L("英语", "English"), L("日语", "Japanese")],
                        Array.IndexOf(Languages, feed.Language), index =>
                        {
                            if (active.IsCancellationRequested || feed.Language == Languages[index]) return;
                            feed.Language = Languages[index];
                            feed.Reset();
                            Load(focus: id);
                        }));
                }
                if (fields.Children.Count != 0)
                {
                    Arrange(fields, 192, 4);
                    form.Children.Add(fields);
                }
                if (search && key == "xkcd")
                    form.Children.Add(Text(L("输入期号（例如 614），或搜索最新一期的标题和简介。", "Enter an issue number (such as 614) or search the latest title and description."), "CaptionTextBlockStyle"));
                if (search && View.Keyword.Length == 0 && info.Tags.Length != 0)
                    Tags(form, key, info.Tags, "online.suggest." + key, labels: info.TagLabels);
            }

            async void Load(bool more = false, string? focus = null)
            {
                if (active.IsCancellationRequested) return;
                pending?.Cancel();
                using var operation = CancellationTokenSource.CreateLinkedTokenSource(active);
                pending = operation;
                var request = operation.Token;
                foot.Children.Clear();
                if (!more) list.Children.Clear();
                foot.Children.Add(Identify(new ProgressBar { IsIndeterminate = true }, "online.loading." + key,
                    L("正在加载 ", "Loading ") + item.Name));
                try
                {
                    var kind = category ? "category" : search ? "search" : "discover";
                    bool direct = category && View.Tag != null;
                    feed.Info ??= await shelf.Browse<BrowseInfo>(
                        new { op = "browseInfo", key, item.ScriptDigest, item.SessionId, kind, channel = direct ? feed.Channel : "" }, request);
                    request.ThrowIfCancellationRequested();
                    var info = feed.Info;
                    Channel[] channels = search || direct ? [] : category
                        ? info.Categories.Select(c => new Channel("category", c.Id, c.Title)).ToArray()
                        : [.. info.Discover.Select(c => new Channel("discover", c.Id, c.Title)),
                           .. (info.Ranking ?? HomeOnline.Periods(item)).Select(p =>
                               new Channel("rank", p.Id, L("排行 · ", "Ranking · ") + p.Title))];
                    if (direct) feed.CategoryFilters = info.CategoryFilters;
                    else if (search) feed.Kind = "search";
                    else if (channels.Length == 0)
                    {
                        if (!category) throw new SourceFailure("no_ranking");
                        foot.Children.Clear();
                        foot.Children.Add(Text(L("此来源没有分类，请选择其他来源。", "No categories here. Choose a different source.")));
                        return;
                    }
                    else if (!channels.Any(c => (c.Kind, c.Id) == (feed.Kind, feed.Channel)))
                    {
                        feed.Kind = channels[0].Kind;
                        feed.Channel = channels[0].Id;
                    }

                    if (category && feed.CategoryFilters == null)
                    {
                        RenderForm(info, [], channels);
                        var config = await shelf.Browse<BrowseInfo>(
                            new { op = "browseInfo", key, item.ScriptDigest, item.SessionId, channel = feed.Channel }, request);
                        request.ThrowIfCancellationRequested();
                        feed.CategoryFilters = config.CategoryFilters;
                    }
                    if (!more) RenderForm(info, search ? info.Filters : feed.CategoryFilters ?? [], channels);
                    if (focus != null && owner.controls.TryGetValue(focus, out var control))
                        control.Focus(FocusState.Keyboard);
                    if (search && View.Keyword.Length == 0)
                    {
                        foot.Children.Clear();
                        return;
                    }
                    if (feed.Kind == "rank" && !item.Granted) throw new SourceFailure("denied");
                    if (feed.Page == 0 || more)
                    {
                        var response = await shelf.Browse<OnlinePage>(feed.NextRequest(View.Keyword), request);
                        request.ThrowIfCancellationRequested();
                        feed.Append(response);
                    }
                    foot.Children.Clear();
                    list.Children.Clear();
                    var visible = owner.library.Visible(feed.Books);
                    if (visible.Length == 0) list.Children.Add(Text(L("暂无符合条件的漫画。", "No matching comics.")));
                    else Cards(list, item, visible, active, "online.book", feed.Kind == "rank");
                    var commands = Row();
                    if (feed.More)
                        commands.Children.Add(owner.ActionButton(L("加载更多", "Load more"), "\uE710", () => Load(more: true), "online.next." + key));
                    commands.Children.Add(owner.ActionButton(L("刷新", "Refresh"), "\uE72C", () =>
                    {
                        feed.Reset();
                        Load();
                    }, search ? "online.refresh." + key : "sources.refresh"));
                    foot.Children.Add(commands);
                    owner.RestoreOnline();
                }
                catch (Exception error)
                {
                    if (request.IsCancellationRequested) return;
                    foot.Children.Clear();
                    Failure(foot, item, error, () => Load(more));
                }
                finally { if (pending == operation) pending = null; }
            }
            Load();
        }
    }
}
