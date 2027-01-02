using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private static FontIcon Icon(string glyph) => new() { Glyph = glyph, FontSize = 16 };

    internal static T Identify<T>(T view, string id, string title) where T : FrameworkElement
    {
        AutomationProperties.SetAutomationId(view, id);
        AutomationProperties.SetName(view, title);
        return view;
    }

    private static TextBlock Text(string value, string style = "BodyTextBlockStyle") => new()
    {
        Text = value, TextWrapping = TextWrapping.Wrap,
        Style = (Style)Application.Current.Resources[style]
    };

    private static TextBlock Heading(string title, bool sub = false)
    {
        var heading = Text(title, sub ? "SubtitleTextBlockStyle" : "TitleTextBlockStyle");
        AutomationProperties.SetHeadingLevel(heading, sub ? AutomationHeadingLevel.Level2 : AutomationHeadingLevel.Level1);
        return heading;
    }

    private static StackPanel Row(params UIElement[] elements)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8,
                                   VerticalAlignment = VerticalAlignment.Center };
        foreach (var element in elements) row.Children.Add(element);
        return row;
    }

    private Button ButtonFor(object content, string label, Action invoke, string id, string? style = null)
    {
        var button = Identify(new Button { Content = content }, id, label);
        if (style != null) button.Style = (Style)Application.Current.Resources[style];
        button.Click += (_, _) => invoke();
        controls[id] = button;
        return button;
    }

    private Button ActionButton(string label, string icon, Action invoke, string id, bool primary = false) =>
        ButtonFor(Row(Icon(icon), Text(label)), label, invoke, id, primary ? "AccentButtonStyle" : null);

    private Button Card(string label, string icon, Action invoke, string id) =>
        ButtonFor(Row(Icon(icon), Text(label, "BodyStrongTextBlockStyle")), label, invoke, id, "ShelfCard");

    private void Empty(string message, Section destination)
    {
        page.Children.Add(Text(message));
        var item = Destinations[destination];
        page.Children.Add(ActionButton(NavName(destination), item.Icon, () => Select(destination), "empty"));
    }

    private void Home()
    {
        page.Children.Add(ActionButton(L("自定义首页", "Customize Home"), "\uE713", () => Select(Section.Settings), "customize"));
        if (library.Books.Length == 0 && !library.State.Feeds.Any(feed =>
                feed.Online != null && library.Permits(feed, "read")))
        {
            var welcome = new StackPanel
            {
                Spacing = 12, HorizontalAlignment = HorizontalAlignment.Center,
                Padding = new Thickness(12, 28, 12, 40)
            };
            welcome.Children.Add(new FontIcon { Glyph = "\uE8F1", FontSize = 60 });
            var title = Heading(L("从一本漫画开始", "Start with a comic"), true);
            title.HorizontalAlignment = HorizontalAlignment.Center;
            welcome.Children.Add(title);
            welcome.Children.Add(Text(L("导入 PDF、CBZ、ZIP、CB7 或 7Z，随时离线阅读。", "Import PDF, CBZ, ZIP, CB7 or 7Z files to read offline.")));
            var button = ActionButton(L("选择漫画", "Choose a comic"), "\uE710", Pick, "choose", true);
            button.HorizontalAlignment = HorizontalAlignment.Center;
            welcome.Children.Add(button);
            var folder = FolderButton();
            folder.HorizontalAlignment = HorizontalAlignment.Center;
            welcome.Children.Add(folder);
            page.Children.Add(welcome);
        }
        var modules = library.VisibleModules();
        if (modules.Length == 0) page.Children.Add(Text(L("已隐藏所有首页模块。", "All Home modules are hidden.")));
        foreach (var slot in modules)
        {
            if (slot == "local.shortcuts")
            {
                page.Children.Add(Heading(L("快捷入口", "Shortcuts"), true));
                var shortcuts = new Grid { ColumnSpacing = 12, RowSpacing = 12 };
                foreach (var section in new[] { Section.Local, Section.History, Section.Updates, Section.Pictures })
                {
                    shortcuts.Children.Add(Card(NavName(section), Destinations[section].Icon, () => Select(section), "shortcut." + section));
                }
                Arrange(shortcuts, 168, 4);
                page.Children.Add(shortcuts);
            }
            else if (slot != "local.recent")
                Feed(library.State.Feeds.Single(feed => feed.Id == slot));
            else if (library.History.FirstOrDefault() is string book)
            {
                page.Children.Add(Heading(L("继续阅读", "Continue reading"), true));
                page.Children.Add(BookButton(book, resume: true));
            }
        }
        if (library.Books.Length > 0)
        {
            page.Children.Add(Heading(L("本地书架", "On this device"), true));
            Books(library.Books.Take(8), "");
        }
    }

    private static void Arrange(Grid grid, double width, int limit)
    {
        void Update(int columns)
        {
            if (columns == grid.ColumnDefinitions.Count) return;
            grid.ColumnDefinitions.Clear();
            grid.RowDefinitions.Clear();
            for (int i = 0; i < columns; i++) grid.ColumnDefinitions.Add(new ColumnDefinition());
            for (int i = 0; i < grid.Children.Count; i++)
            {
                if (i % columns == 0) grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
                var element = (FrameworkElement)grid.Children[i];
                Grid.SetRow(element, i / columns);
                Grid.SetColumn(element, i % columns);
            }
        }
        Update(1);
        grid.SizeChanged += (_, e) =>
        {
            int columns = Math.Clamp((int)(e.NewSize.Width / width), 1, limit);
            Update(columns == 3 && limit == 4 ? 2 : columns);
        };
    }

    private void Books(IEnumerable<string> books, string empty)
    {
        var grid = new Grid { ColumnSpacing = 12, RowSpacing = 12 };
        foreach (var book in books) grid.Children.Add(BookButton(book));
        if (grid.Children.Count == 0)
        {
            page.Children.Add(Text(empty));
            if (here.Query.Length == 0) page.Children.Add(ActionButton(L("导入漫画", "Import comics"), "\uE710", Pick, "choose"));
            return;
        }
        Arrange(grid, 272, 3);
        page.Children.Add(grid);
    }

    private Button BookButton(string book, bool resume = false, string prefix = "", int rank = 0, bool carousel = false, HomeFeed? feed = null)
    {
        string name = library.Title(book);
        string id = resume ? "resume" : prefix + "book." + book;
        var saved = library.Favorites.Contains(book);
        string caption = library.Position(book, L);
        if (rank > 0)
        {
            name = $"{rank:D2}  {name}";
            caption = L($"阅读 {library.State.OpenCounts.GetValueOrDefault(book)} 次 · {caption}", $"{library.State.OpenCounts.GetValueOrDefault(book)} reads · {caption}");
        }
        var text = new StackPanel { Spacing = 8, VerticalAlignment = VerticalAlignment.Center };
        var title = Text(name, resume ? "SubtitleTextBlockStyle" : "BodyStrongTextBlockStyle");
        var detail = Text(caption);
        if (carousel)
        {
            title.MaxLines = detail.MaxLines = 2;
            title.TextTrimming = detail.TextTrimming = TextTrimming.CharacterEllipsis;
        }
        text.Children.Add(title);
        text.Children.Add(detail);
        if (resume) text.Children.Add(Row(Icon("\uE8F1"), Text(L("继续阅读", "Continue reading"))));
        if (saved) text.Children.Add(Row(Icon("\uE735"), Text(L("已收藏", "Added to favorites"), "CaptionTextBlockStyle")));
        var body = new Grid { ColumnSpacing = 16 };
        body.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        body.ColumnDefinitions.Add(new ColumnDefinition());
        body.Children.Add(Cover(book, resume || carousel ? 108 : 72));
        Grid.SetColumn(text, 1);
        body.Children.Add(text);
        var token = change.Token;
        bool Allowed() => !token.IsCancellationRequested && (feed == null || library.CanOpen(feed, book));
        void Open(bool read)
        {
            if (Allowed()) Navigate(here with { Book = book, Reading = read }, id);
        }
        var button = ButtonFor(body, $"{(resume ? L("继续阅读", "Continue reading") : L("打开", "Open"))} {name}，{caption}" + (saved ? L("，已收藏", ", favorite") : ""),
                               () => Open(resume), id, "ShelfCard");
        var menu = new MenuFlyout();
        var read = new MenuFlyoutItem { Text = L("阅读", "Read"), Icon = Icon("\uE8F1") };
        read.Click += (_, _) => Open(true);
        var favorite = new MenuFlyoutItem { Text = saved ? L("取消收藏", "Remove from favorites") : L("加入收藏", "Add to favorites"), Icon = Icon("\uE734") };
        favorite.Click += (_, _) => { if (Allowed()) Toggle(book); };
        menu.Items.Add(read);
        menu.Items.Add(favorite);
        var save = new MenuFlyoutItem { Text = L("收藏到文件夹…", "Add to folder…"), Icon = Icon("\uE8B7") };
        save.Click += (_, _) => { if (Allowed()) ChooseFolder(library.LocalBook(book), []); };
        menu.Items.Add(save);
        var rename = new MenuFlyoutItem { Text = L("编辑书名", "Edit title"), Icon = Icon("\uE70F") };
        rename.Click += (_, _) => { if (Allowed()) Rename(book); };
        menu.Items.Add(rename);
        menu.Items.Add(new MenuFlyoutSeparator());
        if (library.State.Pages.ContainsKey(book))
        {
            var clear = new MenuFlyoutItem { Text = L("清除阅读记录", "Clear reading history"), Icon = Icon("\uE81C") };
            clear.Click += (_, _) => { if (Allowed()) Confirm(book); };
            menu.Items.Add(clear);
        }
        var remove = new MenuFlyoutItem { Text = L("从书库移除", "Remove from library"), Icon = Icon("\uE74D") };
        remove.Click += (_, _) => { if (Allowed()) Confirm(book, remove: true); };
        menu.Items.Add(remove);
        button.ContextFlyout = menu;
        return button;
    }

    private void Toggle(string book)
    {
        try { library.Toggle(book); SyncStars(); Show(here); }
        catch (Exception e) { Warn(e.Message); }
    }

    private void Details(string book)
    {
        page.Children.Add(Heading(library.Title(book)));
        page.Children.Add(Cover(book, 204));
        page.Children.Add(Text(L("本地漫画 · ", "Local comic · ") + Path.GetExtension(book)[1..].ToUpperInvariant()));
        var saved = library.Favorites.Contains(book);
        page.Children.Add(ActionButton(saved ? L("取消收藏", "Remove from favorites") : L("加入收藏", "Add to favorites"), saved ? "\uE735" : "\uE734",
                                        () => Toggle(book), "star"));
        page.Children.Add(ActionButton(L("收藏到文件夹…", "Add to folder…"), "\uE8B7", () => ChooseFolder(library.LocalBook(book), []), "star.folder"));
        bool started = library.State.Pages.ContainsKey(book);
        if (started) page.Children.Add(Text(library.Position(book, L)));
        string title = started ? L("继续阅读", "Continue reading") : L("开始阅读", "Start reading");
        page.Children.Add(ActionButton(title, "\uE8F1", () => Navigate(here with { Reading = true }, "read"), "read", true));
        page.Children.Add(ActionButton(L("编辑书名", "Edit title"), "\uE70F", () => Rename(book), "rename"));
        if (started)
            page.Children.Add(ActionButton(L("清除阅读记录", "Clear reading history"), "\uE81C", () => Confirm(book), "clear"));
        page.Children.Add(ActionButton(L("从书库移除", "Remove from library"), "\uE74D", () => Confirm(book, remove: true), "remove"));
    }

    private Grid Cover(string book, int width)
    {
        var image = new Image { Width = width, Height = width * 4 / 3, Stretch = Stretch.UniformToFill,
                                HorizontalAlignment = HorizontalAlignment.Left };
        var placeholder = new FontIcon { Glyph = "\uE8F1", FontSize = 32 };
        var frame = new Grid { Children = { placeholder, image }, HorizontalAlignment = HorizontalAlignment.Left };
        var token = change.Token;
        image.Loaded += async (_, _) =>
        {
            try
            {
                var path = library.FileFor(book);
                var bitmap = Library.IsPdf(path) ? (await PdfSource.Render(path, 0, 480, token)).Image
                                                 : await ComicSource.Render(path, null, token);
                if (token.IsCancellationRequested) return;
                image.Source = bitmap;
                placeholder.Visibility = Visibility.Collapsed;
            }
            catch (Exception) { /* A damaged thumbnail must not block opening another book. */ }
        };
        return frame;
    }
}
