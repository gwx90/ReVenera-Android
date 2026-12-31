using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Windows.Graphics;
using Windows.System;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace ReVenera;

internal sealed partial class ReaderWindow : Window
{
    private static readonly Dictionary<Section, (string Title, string Icon)> Destinations = new()
    {
        [Section.Home] = ("首页", "\uE80F"), [Section.Favorites] = ("收藏", "\uE734"),
        [Section.Explore] = ("发现", "\uE774"), [Section.Categories] = ("分类", "\uECA5"),
        [Section.Local] = ("本地漫画", "\uE8F1"), [Section.History] = ("阅读历史", "\uE81C"),
        [Section.Updates] = ("追更", "\uEA8F"), [Section.Pictures] = ("图片收藏", "\uE91B"),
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
        PlaceholderText = "搜索漫画或来源", QueryIcon = new SymbolIcon(Symbol.Find),
        HorizontalAlignment = HorizontalAlignment.Stretch
    };
    private readonly InfoBar notice = new() { Severity = InfoBarSeverity.Warning };
    private readonly StackPanel page = new() { Spacing = 16, MaxWidth = 1120 };
    private readonly ScrollViewer scroll = new() { HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
    private readonly Grid surface = new();
    private sealed record Location(Section Section, string Query = "", string? Book = null, bool Reading = false,
                                   bool Origin = false);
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
        Title = "ReVenera";
        foreach (var (key, (title, icon)) in Destinations)
        {
            if (key == Section.Settings) continue;
            if (key is Section.Local or Section.Sources) nav.MenuItems.Add(new NavigationViewItemSeparator());
            var item = new NavigationViewItem { Content = title, Tag = key.ToString(), Icon = Icon(icon) };
            Identify(item, "nav." + key, title);
            nav.MenuItems.Add(item);
        }

        nav.ItemInvoked += (_, e) =>
        {
            if (e.IsSettingsInvoked) Select(Section.Settings);
            else if (Enum.TryParse<Section>(e.InvokedItemContainer?.Tag as string, out var section)) Select(section);
        };
        nav.BackRequested += (_, _) => Back();
        Identify(search, "search", "搜索漫画或来源");
        search.QuerySubmitted += (_, e) => Find(e.QueryText);
        search.TextChanged += (_, e) =>
        {
            if (e.Reason == AutoSuggestionBoxTextChangeReason.UserInput) Find(search.Text);
        };
        var actions = new Grid { ColumnSpacing = 12, Padding = new Thickness(16, 12, 16, 12) };
        actions.ColumnDefinitions.Add(new ColumnDefinition());
        actions.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var open = ActionButton("打开漫画", "\uE8E5", Pick, "open", primary: true);
        ToolTipService.SetToolTip(open, "导入 PDF 副本 (Ctrl+O)");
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
            open.Content = surface.ActualWidth < 480 ? Icon("\uE8E5") : Row(Icon("\uE8E5"), Text("打开漫画"));
        }
        nav.DisplayModeChanged += (_, _) => PositionActions();
        surface.SizeChanged += (_, e) =>
        {
            PositionActions();
            int margin = e.NewSize.Width < 600 ? 16 : 24;
            page.Padding = new Thickness(margin, 12, margin, 32);
        };
        nav.Content = surface;
        nav.KeyboardAcceleratorPlacementMode = KeyboardAcceleratorPlacementMode.Hidden;
        Content = nav;
        var useMica = Microsoft.UI.Composition.SystemBackdrops.MicaController.IsSupported();
        if (useMica) SystemBackdrop = new MicaBackdrop();
        else nav.Style = (Style)Application.Current.Resources["SolidNavigation"];
#if DEBUG
        // Keep the production backdrop lifecycle. XAML snapshots need their own themed fill.
        if (Review.Enabled) nav.Style = (Style)Application.Current.Resources["SolidNavigation"];
#endif
        Shortcut(VirtualKey.O, VirtualKeyModifiers.Control, Pick);
        Shortcut(VirtualKey.F, VirtualKeyModifiers.Control, () => search.Focus(FocusState.Keyboard));
        Shortcut(VirtualKey.Left, VirtualKeyModifiers.Menu, Back);
        Shortcut(VirtualKey.Escape, VirtualKeyModifiers.None, Back);
        Closed += (_, _) =>
        {
            change.Cancel();
            PdfSource.Close();
            var p = AppWindow.Position;
            var size = AppWindow.Size;
            if (size.Width > 0 && size.Height > 0 && !library.ReadOnly)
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
                settings.Content = "设置";
                Identify(settings, "nav.Settings", "设置");
            }
            PositionActions();
            loaded = true;
            Show(new(library.State.Selected));
            if (library.ReadOnly) Warn("设置文件无法读取，已保留原文件。仍可打开漫画，暂时无法保存收藏和进度。");
#if DEBUG
            if (Review.Enabled) RunReview();
#endif
        };
    }

    private void Shortcut(VirtualKey key, VirtualKeyModifiers modifiers, Action action)
    {
        var accelerator = new KeyboardAccelerator { Key = key, Modifiers = modifiers };
        accelerator.Invoked += (_, e) =>
        {
            if (picking) return;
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
        if (here != new Location(section)) Navigate(new(section));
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
        var token = change.Token;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (token.IsCancellationRequested) return;
            scroll.UpdateLayout();
            scroll.ChangeView(null, previous.Offset, null, true);
            if (previous.Focus != null && controls.TryGetValue(previous.Focus, out var control))
                control.Focus(FocusState.Keyboard);
        });
    }

    private void Show(Location destination)
    {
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
        here = destination;
        if (search.Text != here.Query) search.Text = here.Query;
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
        var heading = here.Query.Length > 0 ? "搜索结果" : here.Origin ? "本地漫画" : Destinations[here.Section].Title;
        page.Children.Add(Heading(heading));
        if (here.Query.Length > 0) { Books(library.Search(here.Query), "没有找到相关漫画，请换个关键词。"); return; }
        switch (here.Section)
        {
            case Section.Home: Home(); break;
            case Section.Favorites: Books(library.Favorites, "在详情中加入收藏，或右键点按漫画。"); break;
            case Section.History: Books(library.History, "开始阅读后，可以从这里继续。"); break;
            case Section.Categories when !here.Origin:
                page.Children.Add(Card("本地漫画", Destinations[Section.Local].Icon, () => Navigate(here with { Origin = true }), "category"));
                break;
            case Section.Categories:
            case Section.Local:
            case Section.Explore: Books(library.Books, "还没有漫画。导入 PDF 即可离线阅读。"); break;
            case Section.Updates: Empty("本地 PDF 没有连载更新。", Section.Sources); break;
            case Section.Pictures: Empty("暂未支持从阅读器收藏单页。", Section.Local); break;
            case Section.Sources: Empty("尚未接入网络漫画源，可以先导入本地 PDF。", Section.Local); break;
            case Section.Settings: Settings(); break;
        }
    }

    private void Warn(string message)
    {
        notice.Message = message;
        notice.IsOpen = true;
    }

    private async void Pick()
    {
        if (picking) return;
        picking = true;
        try
        {
            var picker = new FileOpenPicker { FileTypeFilter = { ".pdf" } };
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var file = await picker.PickSingleFileAsync();
            if (file == null) return;
            await Import(file.Path);
        }
        catch (OperationCanceledException) { }
        catch (Exception e) { Warn(e is InvalidDataException or IOException ? e.Message : "无法读取文件，请确认访问权限或重新选择。"); }
        finally { picking = false; }
    }

    private async Task Import(string path)
    {
        var token = change.Token;
        string book = await library.ImportAsync(path, PdfSource.Valid, token);
        token.ThrowIfCancellationRequested();
        Navigate(new(Section.Local, Book: book));
        Navigate(here with { Reading = true }, "read");
    }
}
