using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.AppLifecycle;
using Microsoft.Windows.AppNotifications;
using Microsoft.Windows.AppNotifications.Builder;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private readonly DispatcherTimer updateTimer = new() { Interval = TimeSpan.FromHours(1) };
    private readonly SemaphoreSlim checking = new(1);
    private bool registered;

    private void SetUpdateTimer()
    {
        updateTimer.Stop();
        updateTimer.Tick -= CheckOnTimer;
        if (!library.State.AutomaticChecks || library.State.Network.Offline) return;
        updateTimer.Tick += CheckOnTimer;
        updateTimer.Start();
    }

    private async void CheckOnTimer(object? sender, object args)
    {
        try
        {
            await CheckFollows();
            if (InCollection && here.Section == Section.Updates && !picking) Show(here);
        }
        catch (Exception) { } // Keep the last good snapshot and the manual retry action.
    }

    private async Task<CollectionState> CheckFollows()
    {
        await checking.WaitAsync(lifetime.Token);
        try { return await RefreshFollows(); }
        finally { checking.Release(); }
    }

    private async Task<CollectionState> RefreshFollows()
    {
        await lastRead;
        var shelf = await OpenShelf();
        var old = await shelf.Collection(new { op = "library" }, lifetime.Token);
        var folder = old.Folders.Contains(library.State.FollowFolder) ? library.State.FollowFolder : "";
        var state = await shelf.Collection(new { op = "checkUpdates", folder }, lifetime.Token);
        if (library.State.UpdateAlerts && registered)
        {
            var previous = old.Favorites.Where(f => f.Updated).Select(f => (f.Book.Key, f.Book.Id, f.Latest)).ToHashSet();
            foreach (var entry in state.Favorites.Where(f => f.Following && f.Updated && !f.Book.Local)
                .DistinctBy(f => (f.Book.Key, f.Book.Id)))
            {
                if (previous.Contains((entry.Book.Key, entry.Book.Id, entry.Latest))) continue;
                try
                {
                    var alert = new AppNotificationBuilder()
                        .AddArgument("update", Library.NotificationId(entry.Book))
                        .AddText(Private ? "ReVenera" : entry.Book.Title + " 有新章节")
                        .AddText(Private ? L("有新章节可供阅读。", "New chapters available.") : entry.Latest).BuildNotification();
                    AppNotificationManager.Default.Show(alert);
                }
                catch (Exception) { break; } // Notification policy never blocks manual checks.
            }
        }
        return state;
    }

    private void EnableAlerts()
    {
        if (registered) return;
        try
        {
            AppNotificationManager.Default.NotificationInvoked += AlertInvoked;
            AppNotificationManager.Default.Register();
            registered = true;
            if (AppInstance.GetCurrent().GetActivatedEventArgs().Data is AppNotificationActivatedEventArgs activation)
                AlertInvoked(AppNotificationManager.Default, activation);
        }
        catch (Exception)
        {
            DisableAlerts();
            Warn("Windows 通知暂不可用，仍可在追更中检查更新。");
        }
    }

    private void DisableAlerts()
    {
        try
        {
            AppNotificationManager.Default.NotificationInvoked -= AlertInvoked;
            if (registered) AppNotificationManager.Default.Unregister();
        }
        catch (Exception) { }
        registered = false;
    }

    private void AlertInvoked(AppNotificationManager sender, AppNotificationActivatedEventArgs args)
    {
        if (!args.Arguments.TryGetValue("update", out var identity)) return;
        DispatcherQueue.TryEnqueue(() => FollowNotification(identity));
    }

    private async void FollowNotification(string identity)
    {
        if (lifetime.IsCancellationRequested || !library.State.UpdateAlerts || picking || working) return;
        if (covered) { pendingNotification = identity; return; }
        try
        {
            var state = await (await OpenShelf()).Collection(new { op = "library" }, lifetime.Token);
            if (state.AlertTarget(identity) is not { } book || picking || working) return;
            if (covered) { pendingNotification = identity; return; }
            if (here != new Location(Section.Updates)) Select(Section.Updates);
            Navigate(new(Section.Updates, Online: new(book)));
            Activate();
        }
        catch (Exception) { } // An expired notification cannot redirect the active book.
    }

    private sealed partial class SourcePane
    {
        private void Updates(StackPanel body, ShelfState sources, CollectionState state)
        {
            var automatic = Identify(new ToggleSwitch
            {
                Header = "运行期间每小时检查", IsOn = owner.library.State.AutomaticChecks,
                IsEnabled = !owner.library.ReadOnly, OnContent = "已开启", OffContent = "已关闭"
            }, "saved.auto", "运行期间每小时检查更新");
            var alerts = Identify(new ToggleSwitch
            {
                Header = "Windows 新章节通知", IsOn = owner.library.State.UpdateAlerts,
                IsEnabled = !owner.library.ReadOnly, OnContent = "已开启", OffContent = "已关闭"
            }, "saved.alerts", "Windows 新章节通知");
            void ChangePolicy(object sender, RoutedEventArgs e)
            {
                try
                {
                    owner.library.ConfigureUpdates(automatic.IsOn, alerts.IsOn);
                    owner.SetUpdateTimer();
                    if (alerts.IsOn) owner.EnableAlerts();
                    else if (owner.registered) owner.DisableAlerts();
                }
                catch (Exception) { owner.Show(owner.here); owner.Warn("无法保存追更设置。"); }
            }
            automatic.Toggled += ChangePolicy;
            alerts.Toggled += ChangePolicy;
            var prefs = new Grid { RowSpacing = 8, ColumnSpacing = 12, Children = { automatic, alerts } };
            Arrange(prefs, 216, 2);
            body.Children.Add(prefs);
            body.Children.Add(Text("仅检查已开启追更的在线收藏。关闭系统通知也可以手动检查。", "CaptionTextBlockStyle"));
            var folders = state.Folders;
            var selected = folders.Contains(owner.library.State.FollowFolder) ? owner.library.State.FollowFolder : "";
            int Unread(CollectionState current) => current.Filter(selected, "", 3).Where(f => f.Updated && f.Following)
                .DistinctBy(f => (f.Book.Key, f.Book.Id)).Count();
            var check = Command("检查更新", "saved.check", async () =>
            {
                var result = await owner.CheckFollows();
                await Redraw();
                var count = Unread(result);
                string failed = result.Failures == 0 ? "" : $"有 {result.Failures} 部检查失败，请检查来源后重试。";
                Report($"有 {count} 部漫画待阅读。" + failed, result.Failures == 0);
            }, true);
            var actions = new Grid { RowSpacing = 8, ColumnSpacing = 8, Children = { check } };
            int unread = Unread(state);
            if (unread > 0) actions.Children.Add(Command("全部标为已读", "saved.mark", async () =>
            {
                if (await Confirm("标为已读？", Text($"将所选范围的 {unread} 部漫画标为已读，保留阅读位置。"), "标为已读"))
                    await Apply(new { op = "markRead", folder = selected });
            }));
            Arrange(actions, 164, 2);
            var filter = new Grid { RowSpacing = 8, ColumnSpacing = 12 };
            filter.Children.Add(owner.Choice("saved.update.folder", "收藏文件夹", ["全部收藏", .. folders],
                Array.IndexOf(folders, selected) + 1, i =>
                {
                    try { owner.library.SetFollowFolder(i == 0 ? "" : folders[i - 1]); }
                    catch (Exception) { owner.Warn("无法保存追更文件夹。"); return; }
                    owner.Show(owner.here);
                }));
            filter.Children.Add(owner.Choice("saved.update.show", "显示", [$"有更新（{unread}）", "全部追更"], owner.onlyUnread ? 0 : 1,
                i => { owner.onlyUnread = i == 0; owner.Show(owner.here); }));
            Arrange(filter, 192, 2);
            body.Children.Add(filter);
            body.Children.Add(actions);
            var list = new Grid { RowSpacing = 12, ColumnSpacing = 12 };
            foreach (var item in state.Filter(selected, "", 3)
                .Where(f => !f.Book.Local && f.Following && (f.Updated || !owner.onlyUnread))
                .DistinctBy(f => (f.Book.Key, f.Book.Id)))
            {
                var book = item.Book;
                string id = $"saved.update.{list.Children.Count}";
                var caption = SourceName(sources, book) + (item.Updated ? " · 有更新" : "") +
                    (item.Latest.Length > 0 ? " · " + item.Latest : "");
                var card = new StackPanel { Spacing = 8 };
                card.Children.Add(BookCard(book, caption, id, () => OpenSaved(book, id, false)));
                var buttons = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                if (item.Updated) buttons.Children.Add(Command("标为已读", id + ".read", () =>
                    Apply(new { op = "markRead", book.Key, book.Id, folder = selected })));
                buttons.Children.Add(Command("停止追更", id + ".stop", () =>
                    Apply(new { op = "follow", book.Key, book.Id, enabled = false })));
                Arrange(buttons, 128, 2);
                card.Children.Add(buttons);
                list.Children.Add(card);
            }
            if (list.Children.Count == 0)
                body.Children.Add(Text(owner.onlyUnread ? "没有待阅读的更新。" : "在收藏的「管理」中开启追更。"));
            else { Arrange(list, 296, 3); body.Children.Add(list); }
        }
    }
}
