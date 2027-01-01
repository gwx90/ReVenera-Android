using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private static readonly string[] ReadingOrders = ["keep", "first", "last"];

        private async Task EditFolder(string folder)
        {
            var field = new TextBox { Text = folder, Header = "文件夹名称", MaxLength = 64 };
            if (!await Confirm(folder == "" ? "新建收藏文件夹" : "重命名收藏文件夹", field, "保存")) return;
            string name = field.Text.Trim();
            if (name == "") { Report("请输入文件夹名称。"); return; }
            if (name != folder)
            {
                if (folder == "") await shelf.Collection(new { op = "folder", folder = name }, token);
                else await shelf.Collection(new { op = "folder", folder, name }, token);
                owner.selectedFolder = name;
                await Redraw();
            }
        }

        private async Task Unfavorite(SavedBook item)
        {
            var book = item.Book;
            if (!await Confirm("取消收藏？", Text($"从「{item.Folder}」移除《{book.Title}》，保留漫画与下载。"), "移除")) return;
            var next = await shelf.Collection(new { op = "unfavorite", book.Key, book.Id, item.Folder }, token);
            if (book.Local && !next.Favorites.Any(f => f.Book.Same(book)) && owner.library.Favorites.Contains(book.Id))
                owner.library.Toggle(book.Id);
            await Redraw();
        }

        private void Favorites(StackPanel body, ShelfState sources, CollectionState state)
        {
            var switcher = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
            switcher.Children.Add(owner.ButtonFor("本地收藏", "本地收藏", () =>
            {
                owner.remoteKey = null;
                owner.Show(owner.here);
            }, "saved.local", owner.remoteKey == null ? "AccentButtonStyle" : null));
            switcher.Children.Add(owner.ButtonFor("网络收藏", "网络收藏", () =>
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
                .Where(f => !f.Book.Local || owner.library.Books.Contains(f.Book.Id))
                .Select(f => f.Book.Local ? f with { Book = owner.library.LocalBook(f.Book.Id) } : f).ToArray() };
            var current = owner.selectedFolder;
            var list = new StackPanel { Spacing = 12 };
            var form = new Grid { ColumnSpacing = 12, RowSpacing = 8 };
            form.Children.Add(owner.Choice("saved.folder", "文件夹", ["全部收藏", .. state.Folders],
                Array.IndexOf(state.Folders, current) + 1, i =>
            {
                owner.selectedFolder = i == 0 ? "" : state.Folders[i - 1];
                owner.Show(owner.here);
            }));
            form.Children.Add(owner.Choice("saved.sort", "排序", ["手动排序", "书名", "来源", "有更新优先"],
                owner.favoriteSort, i => { owner.favoriteSort = i; List(); }));
            form.Children.Add(owner.Choice("saved.order", "阅读后", ["保持不动", "移至开头", "移至末尾"],
                Array.IndexOf(ReadingOrders, state.Order), i =>
                    Run(() => Apply(new { op = "order", order = ReadingOrders[i] }), "saved.order")));
            Arrange(form, 196, 3);
            body.Children.Add(form);
            var actions = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
            actions.Children.Add(Command("新建文件夹", "saved.folder.new", () => EditFolder("")));
            if (current != "" && current != CollectionState.DefaultFolder)
            {
                actions.Children.Add(Command("重命名", "saved.folder.rename", () => EditFolder(current)));
                actions.Children.Add(Command("删除文件夹", "saved.folder.delete", async () =>
                {
                    if (await Confirm("删除「" + current + "」？", Text("其中的漫画会移入默认收藏。"), "删除文件夹"))
                        await Apply(new { op = "removeFolder", folder = current });
                }));
            }
            Arrange(actions, 152, 3);
            body.Children.Add(actions);
            var find = Identify(new TextBox { Text = owner.favoritesQuery, PlaceholderText = "在收藏中搜索书名、作者或标签" },
                "saved.find", "在收藏中搜索");
            owner.controls["saved.find"] = find;
            find.TextChanged += (_, _) => { owner.favoritesQuery = find.Text; List(); };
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
                        ? "还没有收藏。打开作品详情，选择「收藏到文件夹」。" : "没有符合条件的收藏。"));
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
                        (item.Updated ? " · 有更新" : "") + (downloaded ? " · 已下载" : "");
                    var card = new StackPanel { Spacing = 8 };
                    card.Children.Add(BookCard(book, caption, id, () => OpenSaved(book, id, false)));
                    var commands = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                    commands.Children.Add(owner.ButtonFor("阅读", "阅读 " + book.Title, () =>
                        OpenSaved(book, id, true, downloaded && !sources.Items.Any(i => i.Key == book.Key && i.Enabled)), id + ".read"));
                    if (downloaded)
                        commands.Children.Add(owner.ButtonFor("离线阅读", "离线阅读 " + book.Title, () =>
                            OpenSaved(book, id, true, true), id + ".offline"));
                    var more = owner.ActionButton("管理", "\uE712", () => { }, id + ".more");
                    var menu = new MenuFlyout();
                    void Option(string label, Action action)
                    {
                        var option = new MenuFlyoutItem { Text = label };
                        option.Click += (_, _) => action();
                        menu.Items.Add(option);
                    }
                    Option("移动或复制…", () => owner.ChooseFolder(book, [], item.Folder));
                    if (!book.Local)
                    {
                        Option(item.Following ? "停止追更" : "开启追更", () => Run(() =>
                            Apply(new { op = "follow", book.Key, book.Id, enabled = !item.Following }), id));
                        Option("下载章节…", () => Run(async () => await ChooseChapters(await shelf.Browse<OnlineDetails>(
                            new { op = "detail", book.Key, book.Id }, token)), id));
                    }
                    if (owner.favoriteSort == 0 && current.Length > 0 && string.IsNullOrWhiteSpace(owner.favoritesQuery))
                    {
                        void Move(int target) => Run(() => Apply(new { op = "reorder", book.Key, book.Id,
                            item.Folder, index = target }), "saved.item." + target);
                        if (index > 0) Option("上移", () => Move(index - 1));
                        if (index + 1 < books.Length) Option("下移", () => Move(index + 1));
                    }
                    Option("取消收藏…", () => Run(() => Unfavorite(item)));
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
            var find = Identify(new TextBox { Text = owner.picturesQuery, PlaceholderText = "搜索书名、作者或标签" },
                "saved.pictures.find", "搜索图片收藏");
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
                    if (!owner.library.Books.Contains(p.Book)) continue;
                    var book = owner.library.LocalBook(p.Book);
                    if (!CollectionState.Matches(book, owner.picturesQuery)) continue;
                    string id = $"saved.picture.{grid.Children.Count}";
                    var card = new StackPanel { Spacing = 8 };
                    var caption = string.Join(" · ", new[] { "本地漫画", p.Label, $"第 {p.Page + 1} 页" }.Where(v => v != ""));
                    card.Children.Add(BookCard(book, caption, id, () => owner.Navigate(new(Section.Pictures, Book: p.Book,
                        Reading: true, GoToPage: p.Page, PageKey: p.Key), id), owner.LocalPageArt(p, active)));
                    card.Children.Add(Command("取消收藏", id + ".remove", async () =>
                    {
                        if (!await Confirm("移除这张图片收藏？", Text(caption), "移除")) return;
                        owner.library.RemovePicture(p);
                        await Redraw();
                    }));
                    grid.Children.Add(card);
                }
                foreach (var p in state.Pictures.Where(p => CollectionState.Matches(p.Book, owner.picturesQuery)))
                {
                    string id = $"saved.picture.{grid.Children.Count}";
                    var card = new StackPanel { Spacing = 8 };
                    var caption = $"{SourceName(sources, p.Book)} · {p.Chapter.Label} · 第 {p.Page + 1} 页";
                    card.Children.Add(BookCard(p.Book, caption, id, () => OpenSaved(p.Book, id, true,
                        state.Downloaded(p.Book, p.Chapter), p.Chapter, p.Page), Artwork(p.Book.Key, p.Cover, 100, active)));
                    var actions = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                    var preview = CommandImage("查看图片", p.Cover, p.Book.Key, id + ".preview", active);
                    preview.Content = "查看图片";
                    actions.Children.Add(preview);
                    actions.Children.Add(Command("取消收藏", id + ".remove", async () =>
                    {
                        if (await Confirm("移除这张图片收藏？", Text(caption), "移除"))
                            await Apply(new { op = "removePicture", p.Book.Key, p.Book.Id, p.Chapter, p.Page });
                    }));
                    Arrange(actions, 108, 2);
                    card.Children.Add(actions);
                    grid.Children.Add(card);
                }
                if (grid.Children.Count == 0) panel.Children.Add(Text(owner.picturesQuery.Length == 0 ?
                    "阅读时选择工具栏中的「收藏图片」，在这里打开图片即可回到原页。" : "没有符合条件的图片。"));
                else { Arrange(grid, 300, 3); panel.Children.Add(grid); }
            }
            find.TextChanged += (_, _) => { owner.picturesQuery = find.Text; List(); };
            body.Children.Add(find);
            body.Children.Add(panel);
            List();
        }
    }

    private Image LocalPageArt(LocalPicture picture, CancellationToken token)
    {
        var image = new Image { Width = 100, Height = 132 };
        image.Loaded += async (_, _) =>
        {
            try
            {
                var path = library.FileFor(picture.Book);
                image.Source = Library.IsPdf(picture.Book)
                    ? (await PdfSource.Render(path, picture.Page, 480, token)).Image
                    : await ComicSource.Render(path, picture.Key, token, thumbnail: true);
            }
            catch (Exception) { } // A thumbnail failure must not remove the bookmark.
        };
        return image;
    }
}
