using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private SourcePane? onlinePane;
    private (double Offset, string? Focus)? restoreOnline;
    private bool OnlineSearch => here is { Section: Section.Search, Browse: not null, Online: null, Book: null };

    private readonly record struct SourceStamp(int Revision, string ScriptDigest, bool Logged, bool Granted, string Language, string? SessionId);

    private sealed class BrowseView
    {
        internal const string All = SearchScope.All;
        internal string Source = "";
        internal string[]? Included;
        internal string Draft = "";
        internal string Keyword = "";
        internal TagDestination? Tag;
        internal string? TagScript;
        internal readonly Dictionary<string, (SourceStamp Revision, OnlineFeed Feed)> Feeds = [];
    }

    private sealed class Work(OnlineBook book, bool offline = false)
    {
        internal OnlineBook Book => book;
        internal bool Offline => offline;
        internal OnlineDetails? Detail;
        internal SourceStamp Revision;
        internal bool Reversed;
    }

    private void OpenSearch(string keyword, string source, string? focus)
    {
        SaveSearch(keyword);
        Navigate(new(Section.Search, Browse: new() { Keyword = keyword, Draft = keyword, Source = source }), focus);
    }

    private void SaveSearch(string keyword)
    {
        if (library.ReadOnly) return;
        try { library.RememberSearch(keyword); }
        catch (Exception) { Warn(L("无法保存搜索历史，请检查可用空间。", "Cannot save search history. Check free space.")); }
    }

    private void RestoreOnline()
    {
        if (restoreOnline is not { } previous) return;
        if (previous.Focus != null && !controls.ContainsKey(previous.Focus)) return;
        restoreOnline = null;
        Restore(previous.Offset, previous.Focus);
    }

    private sealed partial class SourcePane
    {
        private ShelfState? sourceState;
        private BrowseView View => owner.here.Browse!;
        private readonly string suggestionsLane = Guid.NewGuid().ToString("N");
        private CancellationTokenSource? typing;
        private readonly Dictionary<string, string> suggestionTerms = [];
        private readonly Dictionary<string, SourceItem> customSuggestions = [];
        private StackPanel? matches;
        private int matchRevision;
        private SourceItem[] matchSources = [];
        private SourceItem? dictionarySource;
        private SourceStamp Revision(SourceItem item) =>
            new(owner.sourceRevision.GetValueOrDefault(item.Key), item.ScriptDigest, item.Logged, item.Granted, locale, item.SessionId);

        private OnlineFeed Feed(SourceItem item)
        {
            var version = Revision(item);
            if (!View.Feeds.TryGetValue(item.Key, out var entry) || entry.Revision != version)
            {
                var tag = View.Source == item.Key && item.ScriptDigest == View.TagScript ? View.Tag : null;
                View.Feeds[item.Key] = entry = (version, new(item.Key, item.ScriptDigest, item.SessionId)
                {
                    Kind = tag?.Kind ?? "",
                    Channel = tag?.Channel ?? "",
                    Options = tag?.Options ?? [],
                    Language = owner.OnlineSearch ? owner.library.State.FilterLanguage : ""
                });
            }
            return entry.Feed;
        }

        internal void Submit(string text)
        {
            if (token.IsCancellationRequested || !owner.OnlineSearch) return;
            string query = text.Trim();
            typing?.Cancel();
            View.Tag = null;
            View.Draft = View.Keyword = query;
            owner.SaveSearch(query);
            foreach (var (_, feed) in View.Feeds.Values) feed.Reset();
            owner.Show(owner.here);
        }

        // A keyboard selection can leave the display label in the box even
        // when the user finishes with the separate Search button.
        internal void SubmitText(string value)
        {
            if (suggestionTerms.ContainsKey(value)) SubmitSuggestion(value);
            else Submit(value);
        }

        internal async void SubmitSuggestion(string label)
        {
            if (token.IsCancellationRequested || !owner.OnlineSearch) return;
            var keyword = suggestionTerms.GetValueOrDefault(label, label);
            if (!customSuggestions.TryGetValue(keyword, out var source)) { Submit(keyword); return; }
            typing?.Cancel();
            using var current = CancellationTokenSource.CreateLinkedTokenSource(token);
            typing = current;
            try
            {
                var result = await shelf.Browse<TagInput>(new
                {
                    op = "tagInput", source.Key, source.ScriptDigest, source.SessionId, keyword, lane = suggestionsLane
                }, current.Token);
                keyword = result.Keyword;
            }
            catch (OperationCanceledException) { return; }
            catch (SourceFailure failure) when (failure.Code == "stale") { return; }
            catch (Exception) { } // A failed callback leaves the original term usable.
            finally { if (typing == current) typing = null; }
            if (!current.IsCancellationRequested) Submit(keyword);
        }

        internal async void Suggest(string draft)
        {
            if (token.IsCancellationRequested || !owner.OnlineSearch) return;
            typing?.Cancel();
            View.Draft = draft;
            if (draft.Length == 0 && View.Keyword.Length != 0) { Submit(""); return; }
            string keyword = draft.Trim();
            suggestionTerms.Clear();
            customSuggestions.Clear();
            matchRevision++;
            matches?.Children.Clear();
            bool link = SearchScope.IsLink(keyword);
            bool aggregate = View.Source is SearchScope.All or SearchScope.Custom;
            bool localOnly = aggregate || owner.library.State.PrivateReading;
            var item = localOnly ? dictionarySource : sourceState?.Items.FirstOrDefault(i => i.Key == View.Source && i.Enabled);
            var info = item?.Search == true ? Feed(item).Info : null;
            string Label(string word, Dictionary<string, string>? labels)
            {
                if (labels?.TryGetValue(word, out var label) != true) return word;
                string display = $"{label} · {word}";
                suggestionTerms[display] = word;
                return display;
            }
            var history = owner.library.State.PrivateReading ? [] : owner.library.State.Searches;
            var local = link ? [] : history
                .Concat((localOnly ? [] : info?.Tags ?? []).Select(tag => Label(tag, info?.TagLabels)))
                .Where(s => s.Contains(keyword, StringComparison.CurrentCultureIgnoreCase)).Distinct().Take(10).ToArray();
            owner.search.ItemsSource = local;
            if (keyword.Length == 0) return;
            using var current = CancellationTokenSource.CreateLinkedTokenSource(token);
            typing = current;
            try
            {
                await Task.Delay(240, current.Token);
                if (matches is { } panel) await DirectMatches(panel, keyword, false, current.Token);
                current.Token.ThrowIfCancellationRequested();
                if (link || item == null || !localOnly && info?.Suggest != true) return;
                var hints = await shelf.Browse<Suggestions>(new
                {
                    op = "suggest", key = item.Key, item.ScriptDigest, item.SessionId, keyword,
                    lane = suggestionsLane, localOnly, interactive = !aggregate
                }, current.Token);
                if (!current.IsCancellationRequested && View.Draft == draft)
                {
                    foreach (var tag in hints.CustomTags ?? []) customSuggestions[tag] = item;
                    owner.search.ItemsSource = hints.Tags.Select(tag => Label(tag, hints.TagLabels))
                        .Concat(local).Distinct().Take(12).ToArray();
                }
            }
            catch (Exception) { } // Offline suggestions must not block explicit searches.
            finally { if (typing == current) typing = null; }
        }

        private void ApplyScope(SearchScope scope)
        {
            if (token.IsCancellationRequested) return;
            try { owner.library.SetSearchScope(scope); }
            catch (Exception)
            {
                owner.Show(owner.here);
                owner.Warn(L("无法保存搜索范围，已保留原来的选择。", "Cannot save this search scope. Previous selection kept."));
                return;
            }
            View.Tag = null;
            View.Source = scope.Target;
            View.Included = scope.Keys;
            View.Feeds.Clear();
            owner.Show(owner.here);
            owner.restoreOnline = (0, "sources.selector");
            owner.RestoreOnline();
            if (owner.library.ReadOnly) owner.Warn(L("书库只读，搜索范围仅在本次运行中有效。", "Read-only library. Search scope applies to this session."));
        }

        private async Task PickSources(SourceItem[] items)
        {
            // Keep the original selection and pending requests intact until
            // the user confirms. In particular, cancellation never means all.
            var selected = View.Included!;
            var choices = new StackPanel { Spacing = 8 };
            var list = new ScrollViewer { MaxHeight = 320, Content = choices };
            var dialog = Dialog(L("选择搜索来源", "Choose search sources"), list, L("应用", "Apply"));
            var boxes = items.Select(item => Identify(new CheckBox
            {
                Content = Text($"{item.Name} · {item.Key}"), Tag = item.Key,
                IsChecked = selected.Contains(item.Key) || selected.Length == 0 && item.Key == View.Source
            }, "online.scope." + item.Key, item.Name + " · " + item.Key)).ToArray();
            void Validate() => dialog.IsPrimaryButtonEnabled = boxes.Any(box => box.IsChecked == true);
            foreach (var box in boxes)
            {
                box.Checked += (_, _) => Validate();
                box.Unchecked += (_, _) => Validate();
                choices.Children.Add(box);
            }
            Validate();
            if (await Show(dialog))
                ApplyScope(new(SearchScope.Custom, boxes.Where(box => box.IsChecked == true)
                    .Select(box => (string)box.Tag).ToArray()));
        }

        private void Browse(StackPanel body, ShelfState state, CancellationToken active)
        {
            sourceState = state;
            bool search = owner.OnlineSearch;
            if (View.Tag is { } target)
            {
                // A detail can belong to a secondary search source. This tag
                // page must not select or query the default Discover source.
                var item = state.Items.FirstOrDefault(i => i.Key == View.Source);
                if (item == null || !item.Enabled || item.ScriptDigest != View.TagScript)
                {
                    body.Children.Add(Text(SourceMessage(new SourceFailure("stale"))));
                    return;
                }
                if (!search)
                {
                    body.Children.Add(Heading(item.Name + " · " + target.Keyword, true));
                    FeedSection(body, item, active);
                    owner.RestoreOnline();
                    return;
                }
            }
            SourceItem[] items = search ? state.Items.Where(i => i.Enabled && i.CanFind).ToArray() : state.Items;
            var top = new Grid { RowSpacing = 8, ColumnSpacing = 12 };
            body.Children.Add(top);
            var saved = owner.library.State.SearchScope;
            View.Included ??= saved.Keys;
            if (search && View.Source.Length == 0) View.Source = saved.Target;
            if (items.Length != 0)
            {
                // A missing saved choice stays empty. Only first-time searches
                // default to the active source, and only with readable settings.
                if (!search || View.Source.Length == 0 && !owner.library.ReadOnly)
                    View.Source = items.FirstOrDefault(i => i.Key == state.Selected)?.Key ?? items[0].Key;
                var targets = items.Select(i => (Key: i.Key, Label: $"{i.Name} · {AccountLabel(i)}")).ToList();
                if (search)
                {
                    targets.Add((SearchScope.All, L($"全部可搜索来源（{items.Length}）", $"All searchable sources ({items.Length})")));
                    if (View.Included.Length > 0 || View.Source == SearchScope.Custom)
                        targets.Add((SearchScope.Custom, L($"自选来源（{items.Count(i => View.Included.Contains(i.Key))} 个可用）", $"Selected sources ({items.Count(i => View.Included.Contains(i.Key))} available)")));
                }
                int selected = targets.FindIndex(t => t.Key == View.Source);
                top.Children.Add(owner.Choice("sources.selector", L("漫画源", "Source"), targets.Select(t => t.Label).ToArray(), selected, index =>
                {
                    if (active.IsCancellationRequested || index == selected) return;
                    if (!search) Run(() => Choose(items[index]), "sources.selector");
                    else ApplyScope(new(targets[index].Key, View.Included));
                }));
                if (search)
                {
                    var pick = owner.ActionButton(L("自选来源", "Choose sources"), "\uE762", () => Run(() => PickSources(items),
                        "online.scope"), "online.scope");
                    pick.VerticalAlignment = VerticalAlignment.Bottom;
                    top.Children.Add(pick);
                }
            }
            var manage = owner.ActionButton(L("管理漫画源", "Manage sources"), Destinations[Section.Sources].Icon,
                () => owner.Navigate(new(Section.Sources), "sources.manage"), "sources.manage");
            manage.VerticalAlignment = VerticalAlignment.Bottom;
            top.Children.Add(manage);
            if (!search && items.Any(i => i.Enabled && i.CanFind))
            {
                var find = owner.ActionButton(L("在线搜索", "Search online"), Destinations[Section.Search].Icon,
                    () => owner.OpenSearch("", "", "sources.search"), "sources.search");
                find.VerticalAlignment = VerticalAlignment.Bottom;
                top.Children.Add(find);
            }
            Arrange(top, 212, 3);
            if (search)
            {
                body.Children.Add(owner.ActionButton(L("搜索", "Search"), "\uE721", () => SubmitText(owner.search.Text), "online.submit", true));
                matches = new StackPanel { Spacing = 8 };
                body.Children.Add(matches);
                if (View.Keyword.Length == 0)
                {
                    SearchHistory(body);
                    if (owner.restoreOnline == null && View.Draft.Length == 0)
                        owner.search.Focus(FocusState.Programmatic);
                }
                else if (!SearchScope.IsLink(View.Keyword))
                    body.Children.Add(Heading(L("搜索结果 · ", "Search results · ") + View.Keyword, true));
            }
            var selectedItems = search ? new SearchScope(View.Source, View.Included).Resolve(items)
                : items.Where(i => i.Key == View.Source).ToArray();
            if (search && View.Source == SearchScope.Custom && selectedItems.Length < View.Included.Length)
                body.Children.Add(Text(L("部分自选来源不可用。只搜索仍可用的已选来源，可点「自选来源」调整。", "Searching available sources only. Use Choose sources to update your selection.")));
            if (selectedItems.Length == 0)
                body.Children.Add(Text(search ? L("请选择支持搜索的已启用来源。", "Choose an enabled source that supports search.") : SourceMessage(new SourceFailure("no_source"))));
            if (search && selectedItems.Length > 0)
            {
                matchSources = selectedItems.Where(i => i.Direct).ToArray();
                dictionarySource = selectedItems.FirstOrDefault(i => i.Search && i.TagSuggestions);
                bool directOnly = SearchScope.IsLink(View.Keyword) || !selectedItems.Any(i => i.Search);
                if (View.Draft.Trim().Length != 0)
                    _ = DirectMatches(matches!, View.Draft.Trim(), directOnly && View.Keyword == View.Draft.Trim(), active);
                else if (directOnly)
                    body.Children.Add(Text(L("此来源支持输入作品编号或链接。", "Enter a comic ID or link for this source.")));
                if (directOnly) return;
            }
            foreach (var item in selectedItems)
            {
                if (search && !item.Search) continue;
                if (selectedItems.Length > 1) body.Children.Add(Heading(item.Name, true));
                if (!item.Enabled)
                {
                    Failure(body, item, new SourceFailure("disabled"), null);
                    continue;
                }
                FeedSection(body, item, active);
            }
            owner.RestoreOnline();
        }

        private async Task DirectMatches(StackPanel panel, string keyword, bool directOnly, CancellationToken active)
        {
            int revision = ++matchRevision;
            SourceFailure? issue = null;
            foreach (var source in matchSources)
            {
                try
                {
                    var match = await shelf.Browse<DirectMatch>(new
                    {
                        op = "direct", source.Key, source.ScriptDigest, source.SessionId, keyword, lane = suggestionsLane + "-direct"
                    }, active);
                    if (active.IsCancellationRequested || token.IsCancellationRequested || revision != matchRevision ||
                        matches != panel || View.Draft.Trim() != keyword) return;
                    if (match is not { Details: true, Id.Length: > 0 }) continue;
                    var book = new OnlineBook(source.Key, match.Id, match.Id, "", "", [], true);
                    string id = "online.direct." + source.Key;
                    panel.Children.Add(owner.ActionButton(L("打开漫画 · ", "Open comic · ") + source.Name, "\uE8F1",
                        () => owner.Navigate(new(Section.Search, Online: new(book)), id), id));
                    owner.RestoreOnline();
                }
                catch (OperationCanceledException) { return; }
                catch (Exception error) { issue = error as SourceFailure ?? new SourceFailure("source_error"); }
            }
            if (directOnly && !active.IsCancellationRequested && !token.IsCancellationRequested && revision == matchRevision && matches == panel &&
                View.Draft.Trim() == keyword && panel.Children.Count == 0)
                panel.Children.Add(Text(issue == null ? L("所选来源无法识别这个编号或链接。", "No selected source recognizes this ID or link.")
                    : SourceMessage(issue)));
        }

        private void SearchHistory(StackPanel panel)
        {
            if (owner.library.State.Searches.Length == 0) return;
            panel.Children.Add(Heading(L("搜索历史", "Search history"), true));
            var history = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
            int index = 0;
            foreach (var word in owner.library.State.Searches)
            {
                var row = new Grid { ColumnSpacing = 4 };
                row.ColumnDefinitions.Add(new ColumnDefinition());
                var open = owner.ButtonFor(Text(word), L("搜索 ", "Search ") + word, () => Submit(word), "online.history." + index);
                open.HorizontalAlignment = HorizontalAlignment.Stretch;
                row.Children.Add(open);
                if (!owner.library.ReadOnly)
                {
                    row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                    string label = L("删除搜索记录 ", "Remove search ") + word;
                    var remove = owner.ButtonFor(Icon("\uE711"), label, () =>
                    {
                        try { owner.library.RemoveSearch(word); owner.Show(owner.here); }
                        catch (Exception) { owner.Warn(L("无法删除搜索记录。", "Cannot remove this search.")); }
                    }, "online.history.remove." + index);
                    ToolTipService.SetToolTip(remove, label);
                    Grid.SetColumn(remove, 1);
                    row.Children.Add(remove);
                }
                history.Children.Add(row);
                index++;
            }
            Arrange(history, 168, 5);
            panel.Children.Add(history);
            if (!owner.library.ReadOnly)
                panel.Children.Add(owner.ButtonFor(L("清空搜索历史", "Clear search history"), L("清空搜索历史", "Clear search history"), () =>
                {
                    try { owner.library.ClearSearches(); owner.Show(owner.here); }
                    catch (Exception) { owner.Warn(L("无法清空搜索历史。", "Cannot clear search history.")); }
                }, "online.history.clear"));
        }

        private void Failure(StackPanel area, SourceItem item, Exception error, Action? retry)
        {
            if (token.IsCancellationRequested) return;
            string key = item.Key;
            var failure = error as SourceFailure ?? new SourceFailure("source_error");
            bool preview = failure.Code == "no_ranking" && item.Search;
            var message = Text(preview ? L("此来源没有排行榜，可以预览一部作品。", "This source has no rankings. You can preview a comic.") : SourceMessage(failure));
            AutomationProperties.SetLiveSetting(message, AutomationLiveSetting.Polite);
            area.Children.Add(message);
            if (failure.Code == "denied" && item.Ranking.Length > 0 && !item.Granted)
                area.Children.Add(Command(L("允许排行榜读取此来源", "Allow rankings to read this source"), "sources.allow",
                    () => Change(new { op = "grant", key, item.ScriptDigest, value = true }, key), true));
            else if (failure.Code == "disabled")
                area.Children.Add(Command(L("启用并切换", "Enable and switch"), "sources.enable", () => Choose(item)));
            else if (preview)
                area.Children.Add(Command(item.Builtin == "xkcd" ? L("查看最新一期", "View latest") : L("预览一部作品", "Preview a comic"),
                    "sources.preview", () => Probe(item)));
            if (failure.Code is "login_required" or "login_expired" || (preview && !item.Logged))
            {
                var actions = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                Accounts(actions, item);
                if (actions.Children.Count > 0) { Arrange(actions, 152, 4); area.Children.Add(actions); }
            }
            else if (retry != null && failure.Code is not ("no_source" or "disabled" or "no_ranking" or "denied"))
                area.Children.Add(owner.ActionButton(L("重试", "Retry"), "\uE72C", retry, "online.retry." + key));
        }
    }
}
