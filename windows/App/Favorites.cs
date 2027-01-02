using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private static readonly string[] ReadingOrders = ["keep", "first", "last"];

        private async Task FavoritePreferences(CollectionState state)
        {
            var folder = new ComboBox { Header = L("默认文件夹", "Default folder"), ItemsSource = state.Folders,
                SelectedItem = state.DefaultFor(owner.library), HorizontalAlignment = HorizontalAlignment.Stretch };
            var position = new ComboBox { Header = L("新增收藏的位置", "Add new favorites to"), ItemsSource = new[] { L("开头", "Top"), L("末尾", "Bottom") },
                SelectedIndex = state.Insert == "first" ? 0 : 1, HorizontalAlignment = HorizontalAlignment.Stretch };
            var tap = new ComboBox { Header = L("点按收藏", "Select a favorite to"), ItemsSource = new[] { L("打开详情", "Open details"), L("直接阅读", "Read now") },
                SelectedIndex = owner.library.State.ReadFavoriteDirectly ? 1 : 0, HorizontalAlignment = HorizontalAlignment.Stretch };
            var form = new StackPanel { Spacing = 12, Children = { folder, position, tap } };
            if (!await Confirm(L("收藏偏好", "Favorites settings"), form, L("保存", "Save"))) return;
            owner.library.ConfigureFavorites((string)folder.SelectedItem, tap.SelectedIndex == 1);
            await Apply(new { op = "insert", value = position.SelectedIndex == 0 ? "first" : "last" });
        }

        private async Task EditFolder(string folder)
        {
            var field = new TextBox { Text = folder, Header = L("文件夹名称", "Folder name"), MaxLength = 64 };
            if (!await Confirm(folder == "" ? L("新建收藏文件夹", "New favorites folder") : L("重命名收藏文件夹", "Rename favorites folder"), field, L("保存", "Save"))) return;
            string name = field.Text.Trim();
            if (name == "") { Report(L("请输入文件夹名称。", "Enter a folder name.")); return; }
            if (name != folder)
            {
                if (folder == "") await shelf.Collection(new { op = "folder", folder = name }, token);
                else await shelf.Collection(new { op = "folder", folder, name }, token);
                if (folder != "") owner.library.FolderChanged(folder, name);
                owner.selectedFolder = name;
                await Redraw();
            }
        }

        private async Task Unfavorite(SavedBook item)
        {
            var book = item.Book;
            if (!await Confirm(L("取消收藏？", "Remove from favorites?"), Text(L($"从「{item.Folder}」移除《{book.Title}》，保留漫画与下载。", $"Remove {book.Title} from {item.Folder}? Your comic and downloads will stay on this device.")), L("移除", "Remove"))) return;
            var next = await shelf.Collection(new { op = "unfavorite", book.Key, book.Id, item.Folder }, token);
            if (book.Local && !next.Favorites.Any(f => f.Book.Same(book)) && owner.library.Favorites.Contains(book.Id))
                owner.library.Toggle(book.Id);
            await Redraw();
        }

        private void Favorites(StackPanel body, ShelfState sources, CollectionState state)
        {
            var switcher = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
            switcher.Children.Add(owner.ButtonFor(L("本地收藏", "Local favorites"), L("本地收藏", "Local favorites"), () =>
            {
                owner.remoteKey = null;
                owner.Show(owner.here);
            }, "saved.local", owner.remoteKey == null ? "AccentButtonStyle" : null));
            switcher.Children.Add(owner.ButtonFor(L("网络收藏", "Remote favorites"), L("网络收藏", "Remote favorites"), () =>
            {
                owner.remoteKey ??= sources.Selected;
                owner.Show(owner.here);
            }, "saved.remote", owner.remoteKey != null ? "AccentButtonStyle" : null));
            Arrange(switcher, 140, 2);
            body.Children.Add(switcher);
            if (owner.remoteKey != null)
            {
                RemoteFavorites(body, sources, browsing!.Token);
                return;
            }
            if (!state.Folders.Contains(owner.selectedFolder)) owner.selectedFolder = "";
            var named = state with { Favorites = state.Favorites
                .Select(f => f.Book.Local && owner.library.Books.Contains(f.Book.Id)
                    ? f with { Book = owner.library.LocalBook(f.Book.Id) } : f).ToArray() };
            var current = owner.selectedFolder;
            var list = new StackPanel { Spacing = 12 };
            var form = new Grid { ColumnSpacing = 12, RowSpacing = 8 };
            form.Children.Add(owner.Choice("saved.folder", L("文件夹", "Folder"), [L("全部收藏", "All favorites"), .. state.Folders],
                Array.IndexOf(state.Folders, current) + 1, i =>
            {
                owner.selectedFolder = i == 0 ? "" : state.Folders[i - 1];
                owner.Show(owner.here);
            }));
            form.Children.Add(owner.Choice("saved.sort", L("排序", "Sort by"), [L("手动排序", "Manual order"), L("书名", "Title"), L("来源", "Source"), L("有更新优先", "Updated first")],
                owner.favoriteSort, i => { owner.favoriteSort = i; List(); }));
            form.Children.Add(owner.Choice("saved.order", L("阅读后", "After reading"), [L("保持不动", "Keep position"), L("移至开头", "Move to top"), L("移至末尾", "Move to bottom")],
                Array.IndexOf(ReadingOrders, state.Order), i =>
                    Run(() => Apply(new { op = "order", order = ReadingOrders[i] }), "saved.order")));
            Arrange(form, 196, 3);
            body.Children.Add(form);
            var actions = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
            actions.Children.Add(Command(L("新建文件夹", "New folder"), "saved.folder.new", () => EditFolder("")));
            var tools = new List<(string, Func<Task>)>
            {
                (L("收藏偏好…", "Favorites settings…"), () => FavoritePreferences(state)),
                (L("导入收藏夹…", "Import folder…"), ImportFolder)
            };
            if (current.Length > 0)
            {
                actions.Children.Add(Command(L("批量移动或复制", "Move or copy multiple"), "saved.folder.transfer", () => Transfer(current, state.Folders,
                    named.Filter(current, owner.favoritesQuery, owner.favoriteSort).ToArray())));
                tools.Add((L("导出收藏夹…", "Export folder…"), () => ExportFolder(current)));
                if (current != CollectionState.DefaultFolder)
                {
                    tools.Add((L("重命名…", "Rename…"), () => EditFolder(current)));
                    tools.Add((L("删除文件夹…", "Delete folder…"), async () =>
                    {
                        if (!await Confirm(L($"删除「{current}」？", $"Delete {current}?"), Text(L("其中的漫画会移入默认收藏。", "Comics in this folder will move to the default folder.")), L("删除文件夹", "Delete folder"))) return;
                        await shelf.Collection(new { op = "removeFolder", folder = current }, token);
                        owner.library.FolderChanged(current, "");
                        owner.selectedFolder = "";
                        await Redraw();
                    }));
                }
            }
            actions.Children.Add(More(L("更多选项", "More options"), "saved.folder.tools", tools.ToArray()));
            Arrange(actions, 152, 3);
            body.Children.Add(actions);
            var find = Identify(new TextBox { Text = owner.favoritesQuery, PlaceholderText = L("在收藏中搜索书名、作者或标签", "Search favorites by title, author or tag") },
                "saved.find", L("在收藏中搜索", "Search favorites"));
            owner.controls["saved.find"] = find;
            find.TextChanged += (_, _) =>
            {
                if (token.IsCancellationRequested || owner.controls.GetValueOrDefault("saved.find") != find) return;
                owner.favoritesQuery = find.Text;
                List();
            };
            body.Children.Add(find);
            body.Children.Add(list);
            void List()
            {
                list.Children.Clear();
                foreach (var id in owner.controls.Keys.Where(k => k.StartsWith("saved.item.")).ToArray())
                    owner.controls.Remove(id);
                var books = named.Filter(current, owner.favoritesQuery, owner.favoriteSort).ToArray();
                if (books.Length == 0)
                {
                    list.Children.Add(Text(owner.favoritesQuery.Length == 0
                        ? L("还没有收藏。打开作品详情，选择「收藏到文件夹」。", "Open comic details and choose Add to folder to save a favorite.") : L("没有符合条件的收藏。", "No matching favorites.")));
                    return;
                }
                var cards = new Grid { RowSpacing = 16, ColumnSpacing = 16 };
                for (int n = 0; n < books.Length; n++)
                {
                    int index = n;
                    var item = books[n];
                    var book = item.Book;
                    string id = $"saved.item.{n}";
                    bool downloaded = state.Downloaded(book);
                    string caption = $"{SourceName(sources, book)} · {item.Folder}" +
                        (item.Updated ? L(" · 有更新", " · Updated") : "") + (downloaded ? L(" · 已下载", " · Downloaded") : "");
                    var card = new StackPanel { Spacing = 8 };
                    bool offline = downloaded && (owner.library.State.Network.Offline ||
                        !sources.Items.Any(i => i.Key == book.Key && i.Enabled));
                    bool direct = owner.library.State.ReadFavoriteDirectly;
                    bool missing = book.Local && !owner.library.Books.Contains(book.Id);
                    if (missing) caption += L(" · 未找到本地副本", " · Missing local copy");
                    card.Children.Add(BookCard(book, caption, id, () => OpenSaved(book, id, direct, offline),
                        missing ? Icon("\uE8B7") : null));
                    var commands = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                    string alternate = direct ? L("详情", "Details") : L("阅读", "Read");
                    if (missing) commands.Children.Add(owner.ButtonFor(L("导入原件", "Import original"), L("导入原件", "Import original"), owner.Pick, id + ".open"));
                    else commands.Children.Add(owner.ButtonFor(alternate, alternate + " " + book.Title, () =>
                        OpenSaved(book, id, !direct, offline), id + (direct ? ".detail" : ".read")));
                    if (downloaded)
                        commands.Children.Add(owner.ButtonFor(L("离线阅读", "Read offline"), L("离线阅读 ", "Read offline ") + book.Title, () =>
                            OpenSaved(book, id, true, true), id + ".offline"));
                    var more = owner.ActionButton(L("管理", "Manage"), "\uE712", () => { }, id + ".more");
                    var menu = new MenuFlyout();
                    void Option(string label, Action action)
                    {
                        var option = new MenuFlyoutItem { Text = label };
                        option.Click += (_, _) => action();
                        menu.Items.Add(option);
                    }
                    Option(L("移动或复制…", "Move or copy…"), () => owner.ChooseFolder(book, [], item.Folder));
                    if (!book.Local)
                    {
                        Option(item.Following ? L("停止追更", "Stop following") : L("开启追更", "Follow"), () => Run(() =>
                            Apply(new { op = "follow", book.Key, book.Id, enabled = !item.Following }), id));
                        Option(L("下载章节…", "Download chapters…"), () => Run(async () => await ChooseChapters(await shelf.Browse<OnlineDetails>(
                            new { op = "detail", book.Key, book.Id }, token)), id));
                    }
                    if (owner.favoriteSort == 0 && current.Length > 0 && string.IsNullOrWhiteSpace(owner.favoritesQuery))
                    {
                        void Move(int target) => Run(() => Apply(new { op = "reorder", book.Key, book.Id,
                            item.Folder, index = target }), "saved.item." + target);
                        if (index > 0) Option(L("上移", "Move up"), () => Move(index - 1));
                        if (index + 1 < books.Length) Option(L("下移", "Move down"), () => Move(index + 1));
                    }
                    Option(L("取消收藏…", "Remove from favorites…"), () => Run(() => Unfavorite(item)));
                    more.Flyout = menu;
                    commands.Children.Add(more);
                    Arrange(commands, 104, 3);
                    card.Children.Add(commands);
                    cards.Children.Add(card);
                }
                Arrange(cards, 320, 3);
                list.Children.Add(cards);
            }
            List();
        }

        private void Pictures(StackPanel body, ShelfState sources, CollectionState state, CancellationToken active)
        {
            var find = Identify(new TextBox { Text = owner.picturesQuery, PlaceholderText = L("搜索书名、作者或标签", "Search by title, author or tag") },
                "saved.pictures.find", L("搜索图片收藏", "Search saved pictures"));
            owner.controls["saved.pictures.find"] = find;
            var panel = new StackPanel();
            void List()
            {
                panel.Children.Clear();
                foreach (var id in owner.controls.Keys.Where(k => k.StartsWith("saved.picture.")).ToArray())
                    owner.controls.Remove(id);
                var grid = new Grid { ColumnSpacing = 16, RowSpacing = 16 };
                foreach (var p in owner.library.State.LocalPictures)
                {
                    bool missing = !owner.library.Books.Contains(p.Book);
                    var book = owner.library.LocalBook(p.Book);
                    if (!CollectionState.Matches(book, owner.picturesQuery)) continue;
                    string id = $"saved.picture.{grid.Children.Count}";
                    var card = new StackPanel { Spacing = 8 };
                    var number = Reading.Number(p.Page);
                    var caption = string.Join(" · ", new[] { L("本地漫画", "Local comics"), p.Label, L($"第 {number} 页", $"Page {number}") }.Where(v => v != ""));
                    if (missing)
                        card.Children.Add(BookCard(book, caption + L(" · 未找到本地副本", " · Missing local copy"), id, owner.Pick, Icon("\uE8B7")));
                    else card.Children.Add(BookCard(book, caption, id, () => owner.Navigate(new(Section.Pictures, Book: p.Book,
                        Reading: true, GoToPage: p.Page, PageKey: p.Key), id), LocalArtwork(p.Book, p, 100, active)));
                    var actions = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                    if (!missing)
                    {
                        actions.Children.Add(Command(L("查看图片", "View picture"), id + ".preview", async () =>
                        {
                            var path = owner.library.FileFor(p.Book);
                            var bitmap = Library.IsPdf(path) ? (await PdfSource.Render(path, p.Page, 2048, active)).Image
                                : await ComicSource.Render(path, p.Key, active);
                            await Preview(caption, bitmap);
                        }));
                        actions.Children.Add(PictureFiles(id, () => owner.LocalPictureBytes(p, active)));
                    }
                    actions.Children.Add(Command(L("取消收藏", "Remove from favorites"), id + ".remove", async () =>
                    {
                        if (!await Confirm(L("移除这张图片收藏？", "Remove this picture?"), Text(caption), L("移除", "Remove"))) return;
                        owner.library.RemovePicture(p);
                        await Redraw();
                    }));
                    Arrange(actions, 124, 3);
                    card.Children.Add(actions);
                    grid.Children.Add(card);
                }
                foreach (var p in state.Pictures.Where(p => CollectionState.Matches(p.Book, owner.picturesQuery)))
                {
                    string id = $"saved.picture.{grid.Children.Count}";
                    var card = new StackPanel { Spacing = 8 };
                    var number = Reading.Number(p.Page);
                    var caption = $"{SourceName(sources, p.Book)} · {p.Chapter.Label} · " + L($"第 {number} 页", $"Page {number}");
                    card.Children.Add(BookCard(p.Book, caption, id, () => OpenSaved(p.Book, id, true,
                        state.Downloaded(p.Book, p.Chapter), p.Chapter, p.Page), Artwork(p.Book.Key, p.Cover, 100, active)));
                    var actions = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                    actions.Children.Add(CommandImage(L("查看图片", "View picture"), p.Cover, p.Book.Key, id + ".preview", active, caption: true));
                    actions.Children.Add(PictureFiles(id, async () => (await shelf.Browse<OnlineImage>(
                        new { op = "image", p.Book.Key, url = p.Cover }, active)).Bytes));
                    actions.Children.Add(Command(L("取消收藏", "Remove from favorites"), id + ".remove", async () =>
                    {
                        if (await Confirm(L("移除这张图片收藏？", "Remove this picture?"), Text(caption), L("移除", "Remove")))
                            await Apply(new { op = "removePicture", p.Book.Key, p.Book.Id, p.Chapter, p.Page });
                    }));
                    Arrange(actions, 124, 3);
                    card.Children.Add(actions);
                    grid.Children.Add(card);
                }
                if (grid.Children.Count == 0) panel.Children.Add(Text(owner.picturesQuery.Length == 0 ?
                    L("阅读时选择工具栏中的「收藏图片」，在这里打开图片即可回到原页。", "Choose Save picture in the reader. Open a saved picture here to return to the page.") : L("没有符合条件的图片。", "No matching pictures.")));
                else { Arrange(grid, 300, 3); panel.Children.Add(grid); }
            }
            find.TextChanged += (_, _) =>
            {
                if (active.IsCancellationRequested) return;
                owner.picturesQuery = find.Text;
                List();
            };
            body.Children.Add(find);
            body.Children.Add(panel);
            List();
        }
    }
}
