using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private async Task RemoteDialog(OnlineBook book)
        {
            var folders = await shelf.Browse<RemoteFolders>(new { op = "remoteFolders", book.Key, book.Id }, token);
            if (!folders.CanModify) { Report("此来源的网络收藏只读。"); return; }
            var targets = folders.Folders.Where(f => f.Id != folders.AllId).ToArray();
            if (targets.Length == 0) { Report("请先在「收藏 → 网络收藏」新建文件夹。"); return; }
            var choices = new ComboBox
            {
                Header = "网络收藏文件夹", HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = targets.Select(f => f.Title + (f.Selected ? "（已收藏）" : "")).ToArray(),
                SelectedIndex = 0
            };
            var form = new StackPanel { Spacing = 12, Children = { Text(book.Title), choices } };
            var dialog = Dialog("网络收藏", form, "");
            void Refresh()
            {
                dialog.IsPrimaryButtonEnabled = choices.SelectedIndex >= 0;
                if (dialog.IsPrimaryButtonEnabled)
                    dialog.PrimaryButtonText = targets[choices.SelectedIndex].Selected ? "取消网络收藏" : "加入网络收藏";
            }
            choices.SelectionChanged += (_, _) => Refresh();
            Refresh();
            if (!await Show(dialog)) return;
            var folder = targets[choices.SelectedIndex];
            await shelf.Browse<RemoteChange>(new { op = "remoteFavorite", book.Key, book.Id,
                folder = folder.Id, enabled = !folder.Selected, book.FavoriteId }, token);
            Report(folder.Selected ? "已取消网络收藏。" : "已加入「" + folder.Title + "」。", true);
        }

        private async void RemoteFavorites(StackPanel body, ShelfState sources, CancellationToken active)
        {
            var items = sources.Items.Where(i => i.Enabled).ToArray();
            if (items.Length == 0)
            {
                body.Children.Add(Text("请先添加并启用支持网络收藏的漫画源。"));
                body.Children.Add(owner.ActionButton("管理漫画源", Destinations[Section.Sources].Icon,
                    () => owner.Select(Section.Sources), "sources.manage"));
                return;
            }
            int selected = Math.Max(0, Array.FindIndex(items, i => i.Key == owner.remoteKey));
            var source = items[selected];
            string key = owner.remoteKey = source.Key;
            body.Children.Add(owner.Choice("saved.remote.source", "漫画源", items.Select(i => i.Name).ToArray(), selected, i =>
            {
                if (active.IsCancellationRequested || i == selected) return;
                owner.remoteKey = items[i].Key;
                owner.remoteFolder = null;
                owner.Show(owner.here);
            }));
            var status = new StackPanel { Spacing = 8 };
            body.Children.Add(status);
            try
            {
                status.Children.Add(new ProgressBar { IsIndeterminate = true });
                var info = await shelf.Browse<BrowseInfo>(new { op = "browseInfo", key, kind = "detail" }, active);
                status.Children.Clear();
                if (!info.Remote)
                {
                    status.Children.Add(Text("此来源不提供网络收藏，请切换漫画源。"));
                    return;
                }
                var remote = await shelf.Browse<RemoteFolders>(new { op = "remoteFolders", key }, active);
                var folders = remote.Folders;
                int index = Math.Max(0, Array.FindIndex(folders, f => f.Id == owner.remoteFolder));
                var toolbar = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                toolbar.Children.Add(owner.ButtonFor("刷新", "刷新网络收藏", () => owner.Show(owner.here), "saved.remote.refresh"));
                if (folders.Length > 0)
                    toolbar.Children.Add(Command("同步到本地收藏", "saved.remote.sync", () => SyncFolder(source, folders[index])));
                if (remote.CanCreate)
                    toolbar.Children.Add(Command("新建网络文件夹", "saved.remote.new", async () =>
                    {
                        var field = new TextBox { Header = "文件夹名称", MaxLength = 64 };
                        if (!await Confirm(source.Name + " · 新建文件夹", field, "新建")) return;
                        if (field.Text.Trim() == "") { Report("请输入文件夹名称。"); return; }
                        await shelf.Browse<RemoteChange>(new { op = "remoteCreate", key, name = field.Text.Trim() }, active);
                        await Redraw();
                    }));
                if (remote.CanDelete && folders.Length > 0 && folders[index].Id != remote.AllId)
                    toolbar.Children.Add(Command("删除网络文件夹", "saved.remote.delete", async () =>
                    {
                        var folder = folders[index];
                        if (!await Confirm("删除网络文件夹？", Text($"将从{source.Name}的账号中删除「{folder.Title}」。"), "删除")) return;
                        await shelf.Browse<RemoteChange>(new { op = "remoteDelete", key, folder = folder.Id }, active);
                        owner.remoteFolder = null;
                        await Redraw();
                    }));
                Arrange(toolbar, 172, 4);
                body.Children.Add(toolbar);
                if (folders.Length == 0) { body.Children.Add(Text("尚无网络收藏文件夹。")); return; }
                owner.remoteFolder = folders[index].Id;
                body.Children.Add(owner.Choice("saved.remote.folder", "网络收藏文件夹",
                    folders.Select(f => f.Title).ToArray(), index, i =>
                    {
                        if (active.IsCancellationRequested || i == index) return;
                        owner.remoteFolder = folders[i].Id;
                        owner.Show(owner.here);
                    }));
                var feed = new OnlineFeed(key) { Channel = folders[index].Id };
                var list = new StackPanel { Spacing = 12 };
                body.Children.Add(list);
                async Task Next()
                {
                    var results = await shelf.Browse<OnlinePage>(new { op = "remoteList", key, folder = feed.Channel,
                        page = feed.Page + 1, cursor = feed.Cursor }, active);
                    feed.Append(results);
                    list.Children.Clear();
                    var grid = new Grid { ColumnSpacing = 12, RowSpacing = 12 };
                    foreach (var book in feed.Books)
                    {
                        var id = $"saved.remote.item.{grid.Children.Count}";
                        var card = new StackPanel { Spacing = 8 };
                        var open = BookCard(book, source.Name + " · " + folders[index].Title, id,
                            () => OpenSaved(book, id, false));
                        open.IsEnabled = book.Details;
                        card.Children.Add(open);
                        if (remote.CanModify && folders[index].Id != remote.AllId)
                            card.Children.Add(Command("取消网络收藏", id + ".remove", async () =>
                            {
                                if (!await Confirm("取消网络收藏？", Text($"从「{folders[index].Title}」移除《{book.Title}》。"), "移除")) return;
                                await shelf.Browse<RemoteChange>(new { op = "remoteFavorite", key, book.Id, book.FavoriteId,
                                    folder = feed.Channel, enabled = false }, active);
                                await Redraw();
                            }));
                        grid.Children.Add(card);
                    }
                    if (grid.Children.Count == 0) list.Children.Add(Text("此文件夹暂时没有收藏。"));
                    else { Arrange(grid, 288, 3); list.Children.Add(grid); }
                    if (feed.More) list.Children.Add(Command("加载更多", "saved.remote.next", Next));
                    owner.RestoreOnline();
                }
                await Next();
            }
            catch (Exception e)
            {
                if (active.IsCancellationRequested) return;
                status.Children.Clear();
                Failure(status, source, e, () => owner.Show(owner.here));
            }
        }
    }
}
