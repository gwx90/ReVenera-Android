using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Windows.Graphics;
using Windows.System;

namespace ReVenera;

internal sealed partial class ReaderWindow : Window
{
    private static readonly Dictionary<Section, (string Title, string Icon)> Destinations = new()
    {
        [Section.Home] = ("首页", "\uE80F"), [Section.Favorites] = ("收藏", "\uE734"),
        [Section.Explore] = ("发现", "\uE774"), [Section.Categories] = ("分类", "\uECA5"),
        [Section.Search] = ("在线搜索", "\uE721"),
        [Section.Local] = ("本地漫画", "\uE8F1"), [Section.History] = ("阅读历史", "\uE81C"),
        [Section.Updates] = ("追更", "\uEA8F"), [Section.Pictures] = ("图片收藏", "\uE91B"),
        [Section.Downloads] = ("下载", "\uE896"),
        [Section.Sources] = ("管理漫画源", "\uE909"), [Section.Settings] = ("设置", "\uE713")
    };
    private readonly Library library;
    private readonly NavigationView nav = new()
    {
        IsBackButtonVisible = NavigationViewBackButtonVisible.Visible, IsSettingsVisible = true, PaneDisplayMode = NavigationViewPaneDisplayMode.Auto,
        PaneTitle = "ReVenera", OpenPaneLength = 224, ExpandedModeThresholdWidth = 912, CompactModeThresholdWidth = 640,
        IsTitleBarAutoPaddingEnabled = false
    };
    private readonly AutoSuggestBox search = new()
    {
        PlaceholderText = L("搜索漫画或来源", "Search comics or sources"), QueryIcon = new SymbolIcon(Symbol.Find),
        HorizontalAlignment = HorizontalAlignment.Stretch
    };
    private readonly InfoBar notice = new() { Severity = InfoBarSeverity.Warning };
    private readonly StackPanel page = new() { Spacing = 16, MaxWidth = 1120 };
    private readonly ScrollViewer scroll = new() { HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
    private readonly Grid surface = new();
    private sealed record Location(Section Section, string Query = "", string? Book = null, bool Reading = false,
                                   bool Origin = false, BrowseView? Browse = null, Work? Online = null,
                                   OnlineChapter? Chapter = null, bool FromEnd = false,
                                   uint? GoToPage = null, string PageKey = "", string? Visit = null, string SettingsPage = "");
    private Location here = new(Section.Home);
    private readonly Stack<(Location Place, double Offset, string? Focus)> trail = new();
    private readonly Dictionary<string, Control> controls = [];
    private CancellationTokenSource change = new();
    private bool restorePane;
    private bool picking;
    private bool loaded;

    internal ReaderWindow(Library library)
    {
        this.library = library;
        SetLocale();
        ApplyTheme();
        Title = "ReVenera";
        foreach (var (key, (title, icon)) in Destinations)
        {
            if (key == Section.Settings) continue;
            if (key is Section.Local or Section.Sources) nav.MenuItems.Add(new NavigationViewItemSeparator());
            var item = new NavigationViewItem { Content = NavName(key), Tag = key.ToString(), Icon = Icon(icon) };
            Identify(item, "nav." + key, NavName(key));
            nav.MenuItems.Add(item);
        }

        nav.ItemInvoked += (_, e) =>
        {
            if (e.IsSettingsInvoked) Select(Section.Settings);
            else if (Enum.TryParse<Section>(e.InvokedItemContainer?.Tag as string, out var section)) Select(section);
        };
        nav.BackRequested += (_, _) => Back();
        Identify(search, "search", L("搜索漫画或来源", "Search comics or sources"));
        search.QuerySubmitted += (_, e) =>
        {
            if (!OnlineSearch) Find(e.QueryText);
            else if (e.ChosenSuggestion is string hint) onlinePane?.SubmitSuggestion(hint);
            else onlinePane?.SubmitText(e.QueryText);
        };
        search.TextChanged += (_, e) =>
        {
            if (e.Reason != AutoSuggestionBoxTextChangeReason.UserInput) return;
            if (OnlineSearch) onlinePane?.Suggest(search.Text);
            else Find(search.Text);
        };
        var actions = new Grid { ColumnSpacing = 12, Padding = new Thickness(16, 12, 16, 12) };
        actions.ColumnDefinitions.Add(new ColumnDefinition());
        actions.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var open = ActionButton(L("打开漫画", "Open comic"), "\uE8E5", Pick, "open", primary: true);
        ToolTipService.SetToolTip(open, L("导入漫画副本，支持多选 (Ctrl+O)", "Import copies of one or more comics (Ctrl+O)"));
        Grid.SetColumn(open, 1);
        actions.Children.Add(search);
        actions.Children.Add(open);
        surface.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        surface.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        surface.RowDefinitions.Add(new RowDefinition());
        surface.Children.Add(actions);
        Grid.SetRow(notice, 1);
        surface.Children.Add(notice);
        Grid.SetRow(scroll, 2);
        scroll.Content = page;
        surface.Children.Add(scroll);
        void PositionActions()
        {
            // Minimal NavigationView draws back and pane buttons over the content.
            var leading = nav.DisplayMode == NavigationViewDisplayMode.Minimal ? 104 : 16;
            actions.Padding = new Thickness(leading, 12, 16, 12);
            open.Content = surface.ActualWidth < 480 ? Icon("\uE8E5") : Row(Icon("\uE8E5"), Text(L("打开漫画", "Open comic")));
        }
        refreshActions = () =>
        {
            PositionActions();
            Identify(open, "open", L("打开漫画", "Open comic"));
            ToolTipService.SetToolTip(open, L("导入漫画副本，支持多选 (Ctrl+O)", "Import copies of one or more comics (Ctrl+O)"));
            unlock.Content = L("使用 Windows Hello 解锁", "Unlock with Windows Hello");
            Identify(unlock, "privacy.unlock", (string)unlock.Content);
        };
        nav.DisplayModeChanged += (_, _) => PositionActions();
        surface.SizeChanged += (_, e) =>
        {
            PositionActions();
            int margin = e.NewSize.Width < 600 ? 16 : 24;
            page.Padding = new Thickness(margin, 12, margin, 32);
        };
        nav.Content = surface;
        nav.KeyboardAcceleratorPlacementMode = KeyboardAcceleratorPlacementMode.Hidden;
        Content = PrivateRoot();
        var useMica = Microsoft.UI.Composition.SystemBackdrops.MicaController.IsSupported();
        if (useMica) SystemBackdrop = new MicaBackdrop();
        else nav.Style = (Style)Application.Current.Resources["SolidNavigation"];
#if DEBUG
        // Keep the production backdrop lifecycle. XAML snapshots need their own themed fill.
        if (Review.Enabled) nav.Style = (Style)Application.Current.Resources["SolidNavigation"];
#endif
        Shortcut(VirtualKey.O, VirtualKeyModifiers.Control, Pick);
        Shortcut(VirtualKey.F, VirtualKeyModifiers.Control, () =>
        {
            var find = InCollection ? controls.GetValueOrDefault("saved.find") ??
                controls.GetValueOrDefault("saved.pictures.find") : null;
            (find ?? search).Focus(FocusState.Keyboard);
        });
        Shortcut(VirtualKey.Left, VirtualKeyModifiers.Menu, Back);
        Shortcut(VirtualKey.Escape, VirtualKeyModifiers.None, Back);
        AppWindow.Closing += (_, args) =>
        {
            if (!library.Restoring) return;
            args.Cancel = true;
            Warn(L("正在恢复书库，请稍后再关闭窗口。", "Restoring your library. Wait for this to finish before closing."));
        };
        Closed += (_, _) =>
        {
            change.Cancel();
            StopCollection();
            CloseSources();
            PdfSource.Close();
            var p = AppWindow.Position;
            var size = AppWindow.Size;
            if (started && size.Width > 0 && size.Height > 0 && !library.ReadOnly)
                try { library.Close(new(p.X, p.Y, size.Width, size.Height), here.Section); }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
        };
        var saved = library.State.Bounds;
        var screen = saved == null ? DisplayArea.Primary :
            DisplayArea.GetFromPoint(new PointInt32(saved.Left, saved.Top), DisplayAreaFallback.Nearest);
        var area = screen.WorkArea;
        var bounds = (saved ?? new WindowBounds(area.X + 64, area.Y + 48, 1120, 840))
            .In(new(area.X, area.Y, area.Width, area.Height));
        AppWindow.MoveAndResize(new RectInt32(bounds.Left, bounds.Top, bounds.Width, bounds.Height));
        nav.Loaded += (_, _) =>
        {
            if (loaded) return;
            if (nav.SettingsItem is NavigationViewItem settings)
            {
                settings.Content = NavName(Section.Settings);
                Identify(settings, "nav.Settings", NavName(Section.Settings));
            }
            PositionActions();
            loaded = true;
            StartIfReady();
        };
    }

    private static string NavName(Section section) => L(Destinations[section].Title, section switch
    {
        Section.Home => "Home", Section.Explore => "Discover", Section.Categories => "Categories",
        Section.Favorites => "Favorites", Section.History => "History", Section.Updates => "Updates",
        Section.Pictures => "Saved pictures", Section.Sources => "Sources", Section.Local => "Library",
        Section.Downloads => "Downloads", Section.Search => "Search online", _ => "Settings"
    });

    private readonly Action refreshActions;

    private void UpdateNavigation()
    {
        refreshActions();
        foreach (var option in nav.MenuItems.Append(nav.SettingsItem).OfType<NavigationViewItem>())
        {
            var section = Enum.TryParse<Section>(option.Tag as string, out var id) ? id : Section.Settings;
            option.Content = NavName(section);
            Identify(option, "nav." + section, NavName(section));
        }
    }

    private void StartIfReady()
    {
        if (!loaded || covered || started) return;
        started = true;
        StartCollection();
        Show(new(library.Start));
        if (library.ReadOnly) Warn(L("设置文件无法读取，已保留原文件。仍可打开漫画，暂时无法保存收藏和进度。", "Settings unavailable. Original file kept. You can open comics. Favorites and progress cannot be saved."));
#if DEBUG
        if (Review.Enabled) RunReview();
#endif
    }

    private void Shortcut(VirtualKey key, VirtualKeyModifiers modifiers, Action action)
    {
        var accelerator = new KeyboardAccelerator { Key = key, Modifiers = modifiers };
        accelerator.Invoked += (_, e) =>
        {
            if (picking || covered || working) return;
            e.Handled = true;
            action();
        };
        nav.KeyboardAccelerators.Add(accelerator);
    }

    private void Find(string text)
    {
        if (text == here.Query && !here.Reading && here.Book == null) return;
        if (text.Length == 0)
        {
            if (here.Query.Length > 0)
            {
                while (trail.TryPeek(out var from) && from.Place.Query.Length != 0) trail.Pop();
                Back();
            }
            return;
        }
        if (here.Query.Length == 0) Remember();
        Show(new(here.Section, text));
    }

    private void Select(Section section)
    {
        if (nav.DisplayMode != NavigationViewDisplayMode.Expanded) nav.IsPaneOpen = false;
        if (here.Browse?.Tag != null || (here with { Browse = null }) != new Location(section)) Navigate(new(section));
    }

    private void Remember(string? focus = null) => trail.Push((here, scroll.VerticalOffset, focus));

    private void Navigate(Location destination, string? focus = null)
    {
        Remember(focus);
        Show(destination);
    }

    private void Back()
    {
        if (!trail.TryPop(out var previous)) return;
        Show(previous.Place);
        if ((here.Online != null || here.Browse != null || InCollection) && here.Book == null && !here.Origin)
        {
            restoreOnline = (previous.Offset, previous.Focus);
            if (previous.Focus != null && controls.ContainsKey(previous.Focus)) RestoreOnline();
        }
        else Restore(previous.Offset, previous.Focus);
    }

    private void Restore(double offset, string? focus)
    {
        var token = change.Token;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (token.IsCancellationRequested) return;
            scroll.UpdateLayout();
            scroll.ChangeView(null, offset, null, true);
            if (focus != null && controls.TryGetValue(focus, out var control))
                control.Focus(FocusState.Keyboard);
        });
    }

    private void Show(Location destination)
    {
        if (destination.Book != null && !library.Books.Contains(destination.Book))
            destination = destination with { Book = null, Reading = false };
        if (currentPassword != null) currentPassword.Password = "";
        currentPassword = null;
        currentReview?.Reset();
        currentReview = null;
        taskArea = null;
        change.Cancel();
        change.Dispose();
        change = new();
        if (destination.Reading && !here.Reading)
        {
            restorePane = nav.IsPaneOpen;
            nav.IsPaneOpen = false;
        }
        else if (!destination.Reading && here.Reading && restorePane && nav.DisplayMode == NavigationViewDisplayMode.Expanded)
            nav.IsPaneOpen = true;
        restoreOnline = null;
        onlinePane = null;
        queueChanged = null;
        if (destination is { Book: null, Online: null, Origin: false, Query.Length: 0, Browse: null } &&
            destination.Section is Section.Explore or Section.Categories or Section.Search)
            destination = destination with { Browse = new() };
        here = destination;
        search.ItemsSource = null;
        search.IsSuggestionListOpen = false;
        search.PlaceholderText = OnlineSearch ? L("作品名、标签、编号或链接", "Title, tag, ID, or link") : L("搜索本地漫画或来源", "Search local comics or sources");
        AutomationProperties.SetName(search, search.PlaceholderText);
        string input = OnlineSearch ? here.Browse!.Draft : here.Query;
        if (search.Text != input) search.Text = input;
        nav.SelectedItem = here.Section == Section.Settings ? nav.SettingsItem :
            nav.MenuItems.OfType<NavigationViewItem>().First(n => n.Tag as string == here.Section.ToString());
        nav.IsBackEnabled = trail.Count > 0;
        notice.IsOpen = library.ReadOnly;
        page.Children.Clear();
        controls.Clear();
        scroll.ChangeView(null, 0, null, true);
        if (here.Book is { } name)
        {
            if (here.Reading) Reader(name);
            else Details(name);
            return;
        }
        if (here.Online != null)
        {
            ShowSources(discover: true);
            return;
        }
        var heading = here.Query.Length > 0 ? L("搜索结果", "Search results") : here.Origin ? L("本地漫画", "Local comics") : NavName(here.Section);
        page.Children.Add(Heading(here.SettingsPage switch
        {
            "preferences" => L("应用与阅读设置", "App and reading settings"),
            "backup" => L("备份与同步", "Backup and sync"),
            _ => heading
        }));
        if (here.Query.Length > 0)
        {
            page.Children.Add(ActionButton(L("在线搜索此关键词", "Search online for this term"), Destinations[Section.Search].Icon,
                () => OpenSearch(here.Query, "", "search.online"), "search.online"));
            Books(library.Search(here.Query), L("没有找到相关漫画，请换个关键词。", "No comics found. Try a different search."));
            return;
        }
        switch (here.Section)
        {
            case Section.Home: Home(); break;
            case Section.Favorites:
            case Section.Updates:
            case Section.Pictures:
            case Section.Downloads:
                ShowSources(discover: true);
                break;
            case Section.History: History(); break;
            case Section.Categories when !here.Origin:
                page.Children.Add(Card(L("本地漫画", "Local comics"), Destinations[Section.Local].Icon, () => Navigate(here with { Origin = true }), "category"));
                ShowSources(discover: true);
                break;
            case Section.Search:
                ShowSources(discover: true);
                break;
            case Section.Local:
                page.Children.Add(Row(FolderButton(), ActionButton(L("下载", "Downloads"), Destinations[Section.Downloads].Icon,
                    () => Navigate(new(Section.Downloads), "local.downloads"), "local.downloads")));
                Books(library.Books, L("还没有漫画。导入本地文件即可离线阅读。", "Import local files to read offline."));
                break;
            case Section.Explore:
                ShowSources(discover: true);
                page.Children.Add(Heading(L("本地书架", "On this device"), true));
                goto case Section.Categories;
            case Section.Categories: Books(library.Books, L("还没有漫画。导入 PDF 或漫画压缩包即可离线阅读。", "Import a PDF or comic archive to read offline.")); break;
            case Section.Sources: ShowSources(discover: false); break;
            case Section.Settings:
                if (here.SettingsPage == "preferences") PreferencesPage();
                else if (here.SettingsPage == "backup") BackupPage();
                else Settings();
                break;
        }
    }

    private void ApplyTheme() => nav.RequestedTheme = library.State.Theme switch
    {
        ColorMode.Light => ElementTheme.Light, ColorMode.Dark => ElementTheme.Dark, _ => ElementTheme.Default
    };

    private void Warn(string message)
    {
        notice.Severity = InfoBarSeverity.Warning;
        notice.Message = message;
        notice.IsOpen = true;
    }

}
