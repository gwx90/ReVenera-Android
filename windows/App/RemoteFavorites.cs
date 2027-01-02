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
            if (!folders.CanModify) { Report(L("此来源的网络收藏只读。", "Remote favorites are read-only for this source.")); return; }
            var targets = folders.Folders.Where(f => f.Id != folders.AllId).ToArray();
            if (targets.Length == 0) { Report(L("请先在「收藏 → 网络收藏」新建文件夹。", "Create a folder in Favorites → Remote favorites.")); return; }
            var choices = new ComboBox
            {
                Header = L("网络收藏文件夹", "Remote folder"), HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = targets.Select(f => f.Title + (f.Selected ? L("（已收藏）", " (saved)") : "")).ToArray(),
                SelectedIndex = 0
            };
            var form = new StackPanel { Spacing = 12, Children = { Text(book.Title), choices } };
            var dialog = Dialog(L("网络收藏", "Remote favorites"), form, "");
            void Refresh()
            {
                dialog.IsPrimaryButtonEnabled = choices.SelectedIndex >= 0;
                if (dialog.IsPrimaryButtonEnabled)
                    dialog.PrimaryButtonText = targets[choices.SelectedIndex].Selected ? L("取消网络收藏", "Remove from remote favorites") : L("加入网络收藏", "Add to remote favorites");
            }
            choices.SelectionChanged += (_, _) => Refresh();
            Refresh();
            if (!await Show(dialog)) return;
            var folder = targets[choices.SelectedIndex];
            await shelf.Browse<RemoteChange>(new { op = "remoteFavorite", book.Key, book.Id,
                folder = folder.Id, enabled = !folder.Selected, book.FavoriteId }, token);
            Report(folder.Selected ? L("已取消网络收藏。", "Removed from remote favorites.") : L($"已加入「{folder.Title}」。", $"Added to {folder.Title}."), true);
        }

        private async void RemoteFavorites(StackPanel body, ShelfState sources, CancellationToken active)
        {
            var items = sources.Items.Where(i => i.Enabled).ToArray();
            if (items.Length == 0)
            {
                body.Children.Add(Text(L("请先添加并启用支持网络收藏的漫画源。", "Add and enable a source that supports remote favorites.")));
                body.Children.Add(owner.ActionButton(L("管理漫画源", "Manage sources"), Destinations[Section.Sources].Icon,
                    () => owner.Select(Section.Sources), "sources.manage"));
                return;
            }
            int selected = Math.Max(0, Array.FindIndex(items, i => i.Key == owner.remoteKey));
            var source = items[selected];
            string key = owner.remoteKey = source.Key;
            body.Children.Add(owner.Choice("saved.remote.source", L("漫画源", "Source"), items.Select(i => i.Name).ToArray(), selected, i =>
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
                    status.Children.Add(Text(L("此来源不提供网络收藏，请切换漫画源。", "Choose another source for remote favorites.")));
                    return;
                }
                var remote = await shelf.Browse<RemoteFolders>(new { op = "remoteFolders", key }, active);
                var folders = remote.Folders;
                int index = Math.Max(0, Array.FindIndex(folders, f => f.Id == owner.remoteFolder));
                var toolbar = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                toolbar.Children.Add(owner.ButtonFor(L("刷新", "Refresh"), L("刷新网络收藏", "Refresh remote favorites"), () => owner.Show(owner.here), "saved.remote.refresh"));
                if (folders.Length > 0)
                    toolbar.Children.Add(Command(L("同步到本地收藏", "Sync to local favorites"), "saved.remote.sync", () => SyncFolder(source, folders[index])));
                if (remote.CanCreate)
                    toolbar.Children.Add(Command(L("新建网络文件夹", "New remote folder"), "saved.remote.new", async () =>
                    {
                        var field = new TextBox { Header = L("文件夹名称", "Folder name"), MaxLength = 64 };
                        if (!await Confirm(source.Name + L(" · 新建文件夹", " · New folder"), field, L("新建", "Create"))) return;
                        if (field.Text.Trim() == "") { Report(L("请输入文件夹名称。", "Enter a folder name.")); return; }
                        await shelf.Browse<RemoteChange>(new { op = "remoteCreate", key, name = field.Text.Trim() }, active);
                        await Redraw();
                    }));
                if (remote.CanDelete && folders.Length > 0 && folders[index].Id != remote.AllId)
                    toolbar.Children.Add(Command(L("删除网络文件夹", "Delete remote folder"), "saved.remote.delete", async () =>
                    {
                        var folder = folders[index];
                        if (!await Confirm(L("删除网络文件夹？", "Delete remote folder?"), Text(L($"将从{source.Name}的账号中删除「{folder.Title}」。", $"Delete {folder.Title} from your account on {source.Name}.")), L("删除", "Delete"))) return;
                        await shelf.Browse<RemoteChange>(new { op = "remoteDelete", key, folder = folder.Id }, active);
                        owner.remoteFolder = null;
                        await Redraw();
                    }));
                Arrange(toolbar, 172, 4);
                body.Children.Add(toolbar);
                if (folders.Length == 0) { body.Children.Add(Text(L("尚无网络收藏文件夹。", "No remote folders yet."))); return; }
                owner.remoteFolder = folders[index].Id;
                body.Children.Add(owner.Choice("saved.remote.folder", L("网络收藏文件夹", "Remote folder"),
                    folders.Select(f => f.Title).ToArray(), index, i =>
                    {
                        if (active.IsCancellationRequested || i == index) return;
                        owner.remoteFolder = folders[i].Id;
                        owner.Show(owner.here);
                    }));
                var feed = new OnlineFeed(key, source.ScriptDigest) { Channel = folders[index].Id };
                var list = new StackPanel { Spacing = 12 };
                body.Children.Add(list);
                async Task Next()
                {
                    var results = await shelf.Browse<OnlinePage>(new { op = "remoteList", key, source.ScriptDigest, folder = feed.Channel,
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
                            card.Children.Add(Command(L("取消网络收藏", "Remove from remote favorites"), id + ".remove", async () =>
                            {
                                if (!await Confirm(L("取消网络收藏？", "Remove from remote favorites?"), Text(L($"从「{folders[index].Title}」移除《{book.Title}》。", $"Remove {book.Title} from {folders[index].Title}.")), L("移除", "Remove"))) return;
                                await shelf.Browse<RemoteChange>(new { op = "remoteFavorite", key, book.Id, book.FavoriteId,
                                    folder = feed.Channel, enabled = false }, active);
                                await Redraw();
                            }));
                        grid.Children.Add(card);
                    }
                    if (grid.Children.Count == 0) list.Children.Add(Text(L("此文件夹暂时没有收藏。", "This folder is empty.")));
                    else { Arrange(grid, 288, 3); list.Children.Add(grid); }
                    if (feed.More) list.Children.Add(Command(L("加载更多", "Load more"), "saved.remote.next", Next));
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
