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

    private static T Identify<T>(T view, string id, string title) where T : FrameworkElement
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
        page.Children.Add(ActionButton(item.Title, item.Icon, () => Select(destination), "empty"));
    }

    private void Home()
    {
        page.Children.Add(ActionButton("自定义首页", "\uE713", () => Select(Section.Settings), "customize"));
        if (library.Books.Length == 0)
        {
            var welcome = new StackPanel
            {
                Spacing = 12, HorizontalAlignment = HorizontalAlignment.Center,
                Padding = new Thickness(12, 28, 12, 40)
            };
            welcome.Children.Add(new FontIcon { Glyph = "\uE8F1", FontSize = 60 });
            var title = Heading("从一本漫画开始", true);
            title.HorizontalAlignment = HorizontalAlignment.Center;
            welcome.Children.Add(title);
            welcome.Children.Add(Text("导入本地 PDF，随时离线阅读。"));
            var button = ActionButton("选择 PDF", "\uE710", Pick, "choose", true);
            button.HorizontalAlignment = HorizontalAlignment.Center;
            welcome.Children.Add(button);
            page.Children.Add(welcome);
        }
        var modules = Layout.Visible(Library.Modules, library.State.Layout);
        if (modules.Length == 0) page.Children.Add(Text("已隐藏所有首页模块。"));
        foreach (var slot in modules)
        {
            if (slot == "local.shortcuts")
            {
                page.Children.Add(Heading("快捷入口", true));
                var shortcuts = new Grid { ColumnSpacing = 12, RowSpacing = 12 };
                foreach (var section in new[] { Section.Local, Section.History, Section.Updates, Section.Pictures })
                {
                    var (title, icon) = Destinations[section];
                    shortcuts.Children.Add(Card(title, icon, () => Select(section), "shortcut." + section));
                }
                Arrange(shortcuts, 168, 4);
                page.Children.Add(shortcuts);
            }
            else if (library.History.FirstOrDefault() is string book)
            {
                page.Children.Add(Heading("继续阅读", true));
                page.Children.Add(BookButton(book, resume: true));
            }
        }
        if (library.Books.Length > 0)
        {
            page.Children.Add(Heading("本地书架", true));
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
            if (here.Query.Length == 0) page.Children.Add(ActionButton("导入漫画", "\uE710", Pick, "choose"));
            return;
        }
        Arrange(grid, 272, 3);
        page.Children.Add(grid);
    }

    private Button BookButton(string book, bool resume = false)
    {
        string name = Path.GetFileNameWithoutExtension(book);
        string id = resume ? "resume" : "book." + book;
        var saved = library.Favorites.Contains(book);
        string caption = library.State.Pages.TryGetValue(book, out var index) ? $"第 {index + 1} 页" : "本地漫画";
        var text = new StackPanel { Spacing = 8, VerticalAlignment = VerticalAlignment.Center };
        text.Children.Add(Text(name, resume ? "SubtitleTextBlockStyle" : "BodyStrongTextBlockStyle"));
        text.Children.Add(Text(caption));
        if (resume) text.Children.Add(Row(Icon("\uE8F1"), Text("继续阅读")));
        if (saved) text.Children.Add(Row(Icon("\uE735"), Text("已收藏", "CaptionTextBlockStyle")));
        var body = new Grid { ColumnSpacing = 16 };
        body.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        body.ColumnDefinitions.Add(new ColumnDefinition());
        body.Children.Add(Cover(book, resume ? 108 : 72));
        Grid.SetColumn(text, 1);
        body.Children.Add(text);
        void Open(bool read) => Navigate(here with { Book = book, Reading = read }, id);
        var button = ButtonFor(body, $"{(resume ? "继续阅读" : "打开")} {name}，{caption}" + (saved ? "，已收藏" : ""),
                               () => Open(resume), id, "ShelfCard");
        var menu = new MenuFlyout();
        var read = new MenuFlyoutItem { Text = "阅读", Icon = Icon("\uE8F1") };
        read.Click += (_, _) => Open(true);
        var favorite = new MenuFlyoutItem { Text = saved ? "取消收藏" : "加入收藏", Icon = Icon("\uE734") };
        favorite.Click += (_, _) => Toggle(book);
        menu.Items.Add(read);
        menu.Items.Add(favorite);
        button.ContextFlyout = menu;
        return button;
    }

    private void Toggle(string book)
    {
        try { library.Toggle(book); Show(here); }
        catch (Exception e) { Warn(e.Message); }
    }

    private void Details(string book)
    {
        page.Children.Add(Heading(Path.GetFileNameWithoutExtension(book)));
        page.Children.Add(Cover(book, 204));
        page.Children.Add(Text("本地漫画 · PDF"));
        var saved = library.Favorites.Contains(book);
        page.Children.Add(ActionButton(saved ? "取消收藏" : "加入收藏", saved ? "\uE735" : "\uE734",
                                        () => Toggle(book), "star"));
        string title = library.State.Pages.TryGetValue(book, out var index) ? $"继续阅读 · 第 {index + 1} 页" : "开始阅读";
        page.Children.Add(ActionButton(title, "\uE8F1", () => Navigate(here with { Reading = true }, "read"), "read", true));
    }

    private Image Cover(string book, int width)
    {
        var image = new Image { Width = width, Height = width * 4 / 3, Stretch = Stretch.UniformToFill,
                                HorizontalAlignment = HorizontalAlignment.Left };
        var token = change.Token;
        image.Loaded += async (_, _) =>
        {
            try
            {
                var bitmap = await PdfSource.Render(library.FileFor(book), 0, 480, token);
                if (!token.IsCancellationRequested) image.Source = bitmap.Image;
            }
            catch (Exception) { /* A damaged thumbnail must not block opening another book. */ }
        };
        return image;
    }

    private void Settings()
    {
        page.Children.Add(Heading("首页模块", true));
        page.Children.Add(Text("选择要显示的模块，调整顺序后保存。隐藏全部模块仍可从侧栏打开书库。"));
        var initial = library.State.Layout;
        var order = initial?.OrderedIds.ToList() ?? Library.Modules.Select(slot => slot.Id).ToList();
        var hidden = initial?.HiddenIds.ToHashSet() ?? [];
        var group = new StackPanel { Spacing = 8 };
        void Refresh()
        {
            group.Children.Clear();
            foreach (var id in order)
            {
                var label = id == "local.shortcuts" ? "快捷入口" : "最近阅读";
                var visible = Identify(new CheckBox { Content = label, IsChecked = !hidden.Contains(id) }, id, label);
                visible.Click += (_, _) =>
                {
                    if (visible.IsChecked == true) hidden.Remove(id);
                    else hidden.Add(id);
                };
                var move = ActionButton(order.IndexOf(id) == 0 ? "下移" : "上移", "\uE8CB", () =>
                {
                    order.Reverse();
                    Refresh();
                }, "move." + id);
                AutomationProperties.SetName(move, (order.IndexOf(id) == 0 ? "下移" : "上移") + label);
                group.Children.Add(Row(visible, move));
            }
        }
        Refresh();
        page.Children.Add(group);
        var save = ActionButton("保存", "\uE74E", () =>
        {
            try { library.Configure(new(1, order.ToArray(), hidden.ToArray())); Select(Section.Home); }
            catch (Exception e) { Warn(e.Message); }
        }, "save", true);
        var reset = ActionButton("恢复默认", "\uE777", () =>
        {
            order = Library.Modules.Select(slot => slot.Id).ToList();
            hidden.Clear();
            Refresh();
        }, "reset");
        page.Children.Add(Row(save, reset));
        page.Children.Add(Heading("本地书库", true));
        page.Children.Add(Text($"已导入 {library.Books.Length} 本漫画。PDF 副本、收藏、历史和页码保存在本机。"));
        page.Children.Add(Text("Ctrl+O 打开漫画     Ctrl+F 搜索     Alt+← 或 Esc 返回"));
    }
}
