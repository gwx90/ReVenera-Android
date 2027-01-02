using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using System.Globalization;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private static readonly string[] AppLanguages = ["system", "zh-CN", "zh-TW", "en-US"];
    private static string locale = "zh-CN";

    private void SetLocale()
    {
        locale = library.State.Language;
        if (locale == "system")
        {
            var language = CultureInfo.CurrentUICulture.Name;
            locale = language is "zh-TW" or "zh-HK" or "zh-MO" || language.StartsWith("zh-Hant") ? "zh-TW" :
                language.StartsWith("zh", StringComparison.OrdinalIgnoreCase) ? "zh-CN" : "en-US";
        }
        nav.Language = locale;
        if (sourceSession is { IsCompletedSuccessfully: true }) sourceSession.Result.UiLanguage = locale;
    }

    internal static string L(string zh, string en)
    {
        if (locale == "en-US") return en;
        if (locale != "zh-TW") return zh;
        try { return Microsoft.VisualBasic.Strings.StrConv(zh, Microsoft.VisualBasic.VbStrConv.TraditionalChinese, 0x0404) ?? zh; }
        catch (ArgumentException) { return zh; }
    }

    private static string AccountLabel(SourceItem item) => L(item.AccountStatus,
        !item.Enabled ? "Disabled" : item.Logged ? "Signed in" : item.HasAccount ? "Signed out" : "No sign-in needed");

    private static string SourceMessage(Exception error) => error is not SourceFailure source ? error.Message :
        L(error.Message, source.Code switch
        {
            "no_source" => "Add or choose a source first.",
            "disabled" => "Enable this source to continue.",
            "login_required" => "Sign in to this source to retry.",
            "login_expired" => "Session expired. Sign in to retry.",
            "login_failed" => "Cannot sign in. Check your account.",
            "denied" => "Allow rankings to read this source.",
            "no_ranking" => "This ranking is unavailable. Choose another source.",
            "missing_channel" => "This discovery feed is unavailable. Choose another in Home settings.",
            "offline" => "Cannot connect. Check offline mode, network and server address.",
            "timeout" => "Connection timed out. Try again.",
            "busy" => "Source busy. Try again.",
            "cancelled" => "Cancelled.",
            "unsupported" => "Unsupported source feature.",
            "storage" => "Check storage and permissions to access source data.",
            "limit" => "Size or item limit exceeded.",
            "conflict" => "Choose another name. An existing folder has no link to this remote folder.",
            "duplicate" => "Name already in use. Choose another name.",
            "missing_folder" => "Folder missing. Refresh and try again.",
            "missing_page" => "Page missing or damaged. Download it again.",
            "not_downloaded" => "Chapter download incomplete.",
            "no_space" => "Free up storage and try again.",
            "older_version" => "This script is older than the installed version.",
            "wrong_source" => "Update stopped. This script belongs to another source.",
            "stale" => "Source changed. Please review it again.",
            "invalid_origin" => "Site access denied. Check the HTTPS address.",
            "invalid_arguments" => "Check your input and try again.",
            "invalid_source" => "Check the script or catalog.",
            "web" => "Check the website and WebView2 runtime or use another sign-in method.",
            _ => "Source returned an invalid response. Try again or check for updates."
        });

    private void Saved(Action update)
    {
        try { update(); }
        catch (Exception) { Warn(L("无法保存设置，请检查存储空间和权限。", "Unable to save changes. Check storage and permissions.")); }
    }

    private static ToggleSwitch Switch(string label, bool value) => new()
    {
        Header = label, IsOn = value, OnContent = L("已开启", "On"), OffContent = L("已关闭", "Off")
    };

    private void PreferencesPage()
    {
        var state = library.State;
        var start = Library.StartSections;
        var startup = Choice("prefs.start", L("启动页", "Start page"),
            [L("上次打开的页面", "Last page"), .. start.Select(s => NavName(s))],
            state.Launch == null ? 0 : Array.IndexOf(start, state.Launch.Value) + 1,
            i => Saved(() => library.SetLaunch(i == 0 ? null : start[i - 1])));
        var lang = Choice("prefs.language", L("应用语言", "App language"),
            [L("跟随系统", "System"), "简体中文", "繁體中文", "English"], Array.IndexOf(AppLanguages, state.Language), i =>
            {
                if (library.State.Language == AppLanguages[i]) return;
                Saved(() =>
                {
                    library.SetLanguage(AppLanguages[i]);
                    SetLocale();
                    UpdateNavigation();
                    Show(here);
                });
            });
        var theme = Choice("prefs.theme", L("应用主题", "App theme"),
            [L("跟随系统", "System"), L("浅色", "Light"), L("深色", "Dark")], (int)state.Theme,
            i => Saved(() => { library.SetTheme((ColorMode)i); ApplyTheme(); }));
        var top = new Grid { RowSpacing = 8, ColumnSpacing = 12, Children = { startup, lang, theme } };
        Arrange(top, 184, 3);
        if (library.ReadOnly) foreach (var control in top.Children.OfType<Control>()) control.IsEnabled = false;
        page.Children.Add(top);
        page.Children.Add(Heading(L("阅读", "Reading"), true));
        page.Children.Add(Text(L("每项依次使用本书、本机和全局设置。阅读时点齿轮可单独调整一本书。",
            "Each book inherits from this device, then from global settings. Use the gear in the reader to change one book.")));
        var layers = new Grid { RowSpacing = 8, ColumnSpacing = 12 };
        layers.Children.Add(Card(L("全局阅读偏好", "Reading defaults"), "\uE8F1", () => EditReading(true), "prefs.global"));
        layers.Children.Add(Card(L("本机阅读偏好", "On this device"), "\uE7F8", () => EditReading(false), "prefs.device"));
        Arrange(layers, 252, 2);
        if (library.ReadOnly) foreach (var control in layers.Children.OfType<Control>()) control.IsEnabled = false;
        page.Children.Add(layers);
        page.Children.Add(Heading(L("隐私与安全", "Privacy and security"), true));
        var privateReading = Identify(Switch(L("私密阅读", "Private reading"), state.PrivateReading),
            "prefs.privateReading", L("私密阅读", "Private reading"));
        controls["prefs.privateReading"] = privateReading;
        privateReading.IsEnabled = !library.ReadOnly;
        privateReading.Toggled += (_, _) =>
        {
            Saved(() => library.SetPrivateReading(privateReading.IsOn));
            privateReading.IsOn = library.State.PrivateReading;
        };
        page.Children.Add(privateReading);
        page.Children.Add(Text(L("不记录搜索词、阅读进度和阅读次数，也不会调整收藏顺序。已有记录会保留。",
            "New searches aren’t saved. Reading won’t update positions, read counts or favorite order. Existing history is kept."), "CaptionTextBlockStyle"));
        var mask = Identify(Switch(L("切换窗口时隐藏内容", "Hide when inactive"), Private), "prefs.mask", L("后台遮罩", "Hide when inactive"));
        mask.IsEnabled = !useHello && !library.ReadOnly;
        controls["prefs.mask"] = mask;
        mask.Toggled += (_, _) => Saved(() => { library.SetMask(mask.IsOn); ProtectCaptures(); });
        page.Children.Add(mask);
        page.Children.Add(Text(L("启用后会隐藏通知中的书名，并请求 Windows 排除屏幕捕获。应用锁要求 Windows 11 已设置 Windows Hello，启动或切换窗口后需重新验证。文件本身不会加密。",
            "Hides titles in notifications and requests screen capture protection. App lock requires Windows Hello on Windows 11 and verifies on launch and after switching windows. Files remain unencrypted."), "CaptionTextBlockStyle"));
        page.Children.Add(ActionButton(useHello ? L("关闭应用锁", "Turn off app lock") : L("启用 Windows Hello 应用锁", "Lock with Windows Hello"),
            "\uE72E", ToggleHello, "prefs.hello"));
        page.Children.Add(Heading(L("网络与下载", "Network and downloads"), true));
        var offline = Identify(Switch(L("离线模式", "Offline mode"), state.Network.Offline), "prefs.offline", L("离线模式", "Offline mode"));
        controls["prefs.offline"] = offline;
        int[] seconds = [5, 10, 20, 30];
        var timeout = Choice("prefs.timeout", L("请求超时", "Request timeout"),
            seconds.Select(x => x + L(" 秒", " s")).ToArray(), Array.IndexOf(seconds, state.Network.Timeout), _ => { });
        var workers = Choice("prefs.parallel", L("同时下载章节数", "Concurrent chapters"),
            ["1", "2", "3", "4"], state.DownloadThreads - 1, _ => { });
        var network = new Grid { ColumnSpacing = 12, RowSpacing = 8, Children = { offline, timeout, workers } };
        Arrange(network, 184, 3);
        if (library.ReadOnly) foreach (var control in network.Children.OfType<Control>()) control.IsEnabled = false;
        page.Children.Add(network);
        page.Children.Add(Text(L("离线时可阅读本地漫画和已完成的下载。恢复联网后队列继续，手动暂停的任务保持暂停。",
            "Read local books and complete downloads offline. Queued downloads resume online. Paused chapters stay paused."), "CaptionTextBlockStyle"));
        page.Children.Add(ActionButton(L("应用网络设置", "Apply network settings"), "\uE774",
            () => DataAction(async token =>
            {
                var shelf = await OpenShelf();
                var old = library.State.Network;
                var next = new NetworkSettings(offline.IsOn, seconds[timeout.SelectedIndex]);
                var count = workers.SelectedIndex + 1;
                await shelf.Network(next);
                try { library.SetNetwork(next, count); }
                catch { await shelf.Network(old); throw; }
                SetUpdateTimer();
                if (!next.Offline) RunDownloads();
                Inform(L("已应用网络设置。", "Network settings updated."));
            }), "prefs.apply"));
        page.Children.Add(Heading(L("发现与搜索", "Discovery and search"), true));
        var reverse = Switch(L("默认章节倒序", "Reverse chapter lists by default"), state.ReverseChapters);
        var words = new TextBox { Header = L("屏蔽书名、作者、简介或标签（每行一项）", "Block titles, authors, descriptions or tags (one per line)"),
            MaxLength = 4096, AcceptsReturn = true, MinHeight = 88, MaxHeight = 176, Text = string.Join("\n", state.Blocked) };
        var comments = new TextBox { Header = L("屏蔽评论关键词（每行一项）", "Hide comments containing these words (one per line)"),
            MaxLength = 4096, AcceptsReturn = true, MinHeight = 88, MaxHeight = 176, Text = string.Join("\n", state.HiddenComments) };
        string[] filters = ["", "zh", "en", "ja"];
        var language = Choice("prefs.filter", L("支持筛选的来源默认语言", "Default search language where supported"),
            [L("跟随来源", "Source default"), L("中文", "Chinese"), L("英语", "English"), L("日语", "Japanese")],
            Array.IndexOf(filters, state.FilterLanguage), _ => { });
        page.Children.Add(language);
        page.Children.Add(reverse);
        page.Children.Add(words);
        page.Children.Add(comments);
        page.Children.Add(ActionButton(L("保存筛选", "Save filters"), "\uE74E", () => Saved(() =>
        {
            library.SetFilters(filters[language.SelectedIndex], reverse.IsOn, words.Text, comments.Text);
            Inform(L("筛选已保存。", "Filters saved."));
        }), "prefs.filters"));
    }

    private async void EditReading(bool global, string? book = null)
    {
        if (picking || covered || library.ReadOnly) return;
        var token = change.Token;
        var before = global ? library.State.Global : book == null ? library.State.Device :
            library.State.PerBook.GetValueOrDefault(book, new());
        string inherit = L("继承上一级", "Inherit");
        var form = new StackPanel { Spacing = 8 };
        ComboBox Picker(string header, string[] labels, int? selected)
        {
            var box = new ComboBox { Header = header, HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = global ? labels : new[] { inherit }.Concat(labels).ToArray(),
                SelectedIndex = global ? selected.GetValueOrDefault() : selected.HasValue ? selected.Value + 1 : 0 };
            form.Children.Add(box);
            return box;
        }
        var mode = Picker(L("阅读模式", "Reading mode"), [L("单页", "Single"), L("双页", "Spread"), L("连续", "Continuous")], (int?)before.Mode);
        var direction = Picker(L("阅读方向", "Direction"), [L("从左向右", "Left to right"), L("从右向左", "Right to left"),
            L("从上向下", "Top to bottom")], (int?)before.Direction);
        ComboBox Toggle(string header, bool? setting) => Picker(header,
            [L("关闭", "Off"), L("开启", "On")], setting == null ? null : setting.Value ? 1 : 0);
        var numbers = Toggle(L("显示页数", "Show page count"), before.Numbers);
        var zoom = Toggle(L("双击缩放", "Double tap to zoom"), before.DoubleTap);
        int[] intervals = [3, 5, 8, 10, 15, 30, 60];
        var seconds = Picker(L("自动翻页间隔", "Auto turn interval"), intervals.Select(n => n + L(" 秒", " s")).ToArray(),
            before.Seconds == null ? null : Array.IndexOf(intervals, before.Seconds.Value));
        string title = book != null ? L("本书阅读偏好", "This book") :
            global ? L("全局阅读偏好", "Reading defaults") : L("本机阅读偏好", "On this device");
        var dialog = new ContentDialog { XamlRoot = nav.XamlRoot, RequestedTheme = nav.RequestedTheme,
            Title = title, Content = new ScrollViewer { MaxHeight = 400, Content = form },
            PrimaryButtonText = L("保存", "Save"), SecondaryButtonText = global ? L("恢复默认", "Reset") : L("全部继承", "Inherit all"),
            CloseButtonText = L("取消", "Cancel"), DefaultButton = ContentDialogButton.Close };
        int? Index(ComboBox box) => global ? box.SelectedIndex : box.SelectedIndex > 0 ? box.SelectedIndex - 1 : null;
        bool? Enabled(ComboBox box) => Index(box) switch { 0 => false, 1 => true, _ => null };
        picking = true;
        try
        {
            var action = await Present(dialog);
            if (token.IsCancellationRequested || covered || action == ContentDialogResult.None) return;
            var next = action == ContentDialogResult.Secondary ? new ReaderLayer() : new ReaderLayer(
                (ReaderMode?)Index(mode), (ReaderDirection?)Index(direction), Enabled(numbers), Enabled(zoom),
                Index(seconds) is int index ? intervals[index] : null);
            if (global) library.SetGlobal(next);
            else library.SetLayer(book, next);
            picking = false;
            if (book != null) Show(here with { GoToPage = null, FromEnd = false });
            else Inform(L("阅读偏好已更新。", "Reading preferences updated."));
        }
        catch (Exception) { Warn(L("无法保存阅读设置。", "Cannot save reading preferences.")); }
        finally { picking = false; }
    }
}
