using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using System.Text;
using Windows.Storage.Pickers;
using Windows.System;
using WinRT.Interop;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private ContentDialog Dialog(string title, UIElement body, string primary) => new()
        {
            XamlRoot = owner.nav.XamlRoot, RequestedTheme = owner.nav.RequestedTheme,
            Title = title, Content = body, PrimaryButtonText = primary, CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Close
        };

        private async Task<bool> Confirm(string title, UIElement body, string primary) =>
            await Show(Dialog(title, body, primary));

        private async Task<bool> Show(ContentDialog dialog)
        {
            token.ThrowIfCancellationRequested();
            if (owner.picking) return false;
            owner.picking = true;
            try
            {
                var result = await owner.Present(dialog);
                token.ThrowIfCancellationRequested();
                return result == ContentDialogResult.Primary;
            }
            finally { owner.picking = false; }
        }

        private static bool Secure(string url, out Uri uri)
        {
            return Uri.TryCreate(url, UriKind.Absolute, out uri!) &&
                uri.Scheme == Uri.UriSchemeHttps && uri.UserInfo.Length == 0 &&
                !url.Any(c => c == '\\' || char.IsControl(c));
        }

        private async Task Komga()
        {
            var server = new TextBox { Header = "服务器地址，可含子路径", PlaceholderText = "https://komga.example.org" };
            if (await Confirm("连接 Komga", server, "下一步"))
                await Install(new { op = "prepare", builtin = "komga", server = server.Text.Trim() }, script: false);
        }

        private async Task FromUrl()
        {
            var field = new TextBox { Header = "脚本地址", PlaceholderText = "https://example.org/source.js" };
            if (await Confirm("从网址添加漫画源", field, "预览"))
                await Install(new { op = "prepare", url = field.Text.Trim() });
        }

        private async Task FromFile()
        {
            owner.picking = true;
            try
            {
                var picker = new FileOpenPicker();
                picker.FileTypeFilter.Add(".js");
                InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(owner));
                var file = await picker.PickSingleFileAsync();
                if (file == null || token.IsCancellationRequested) return;
                using var stream = await file.OpenStreamForReadAsync();
                if (stream.Length is < 1 or > 4194304) throw new SourceFailure("limit");
                byte[] bytes = new byte[stream.Length];
                await stream.ReadExactlyAsync(bytes, token);
                string script;
                try { script = new UTF8Encoding(false, true).GetString(bytes).TrimStart('\uFEFF'); }
                catch (DecoderFallbackException) { throw new SourceFailure("invalid_source"); }
                owner.picking = false;
                await Install(new { op = "prepare", script });
            }
            finally { owner.picking = false; }
        }

        private async Task Catalog()
        {
            var choices = new ComboBox { Header = "漫画源目录", ItemsSource = new[] { "官方", "社区", "自定义" },
                SelectedIndex = 0, HorizontalAlignment = HorizontalAlignment.Stretch };
            var custom = new TextBox { Header = "目录地址", PlaceholderText = "https://example.org/index.json",
                Visibility = Visibility.Collapsed };
            choices.SelectionChanged += (_, _) =>
                custom.Visibility = choices.SelectedIndex == 2 ? Visibility.Visible : Visibility.Collapsed;
            var form = new StackPanel { Spacing = 12, Children = { choices, custom } };
            if (!await Confirm("从目录添加", form, "查看目录")) return;
            string url = choices.SelectedIndex switch { 0 => "official", 1 => "community", _ => custom.Text.Trim() };
            var entries = await shelf.Run<CatalogEntry[]>(new { op = "catalog", url }, token);
            var state = await shelf.Run<ShelfState>(new { op = "state" }, token);
            if (entries.Length == 0) { Report("这个目录中没有漫画源。"); return; }
            var installed = state.Items.ToDictionary(s => s.Key, s => s.Version);
            var list = Identify(new ListView { MaxHeight = 360, SelectionMode = ListViewSelectionMode.Single,
                ItemsSource = entries.Select(item => $"{item.Name}  ·  {item.Version}  ·  {item.Key}" +
                    (installed.TryGetValue(item.Key, out var version) ? $"（已安装 {version}）" : "")).ToArray() },
                "sources.catalog.entries", "选择要安装或更新的漫画源");
            var dialog = Dialog("选择漫画源", list, "预览");
            dialog.IsPrimaryButtonEnabled = false;
            list.SelectionChanged += (_, _) => dialog.IsPrimaryButtonEnabled = list.SelectedIndex >= 0;
            if (!await Show(dialog)) return;
            var entry = entries[list.SelectedIndex];
            await Install(new { op = "prepare", key = entry.Key, url = entry.Url, minimum = entry.Version });
        }

        private async Task Install(object request, bool script = true)
        {
            var preview = await shelf.Run<InstallPreview>(request, token);
            token.ThrowIfCancellationRequested();
            var panel = new StackPanel { Spacing = 12 };
            panel.Children.Add(Text($"{preview.Name}  ·  {preview.Version}\n{preview.Key}", "BodyStrongTextBlockStyle"));
            if (script) panel.Children.Add(Text("只安装你信任的脚本。它会运行代码，可读取你提交的账号信息并向获准站点发送请求。"));
            if (preview.Update) panel.Children.Add(Text("更新会清除旧的登录信息和排行榜授权。"));
            var origins = new TextBox { Header = "允许访问的 HTTPS 站点，每行一个", AcceptsReturn = true,
                TextWrapping = TextWrapping.Wrap, MaxHeight = 168, Text = string.Join("\n", preview.Origins) };
            if (script) panel.Children.Add(origins);
            else panel.Children.Add(Text(string.Join("\n", preview.Origins)));
            if (!await Confirm(preview.Update ? "更新漫画源" : "添加漫画源", panel,
                preview.Update ? "确认更新" : "确认添加")) return;
            owner.expandedSource = preview.Key;
            object commit = script
                ? new { op = "commit", ticket = preview.Ticket,
                    origins = origins.Text.Split(['\r', '\n'], StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries) }
                : new { op = "commit", ticket = preview.Ticket };
            await Change(commit, preview.Key);
        }

        private void Accounts(Grid actions, SourceItem item)
        {
            string key = item.Key;
            if (item.Login)
                actions.Children.Add(Command(item.Logged ? "重新登录" : "账号登录",
                    "sources.login." + key, () => SignIn(item), true));
            if (item.Cookies.Length != 0)
                actions.Children.Add(Command("Cookie 登录", "sources.cookies." + key, () => Cookies(item)));
            if (Secure(item.Website, out var site))
                actions.Children.Add(Command("网页登录", "sources.web." + key, () => WebLogin(item, site)));
            if (Secure(item.Register, out var registration))
                actions.Children.Add(Command("注册账号", "sources.register." + key, async () =>
                {
                    if (await Confirm("在浏览器中注册？", Text(registration.AbsoluteUri), "打开"))
                        await Launcher.LaunchUriAsync(registration);
                }));
        }

        private static TextBlock AccountHint(SourceItem item) =>
            Text($"仅向信任的来源提交登录信息。\n{item.Key}\n" + string.Join("\n", item.Origins));

        private async Task CompleteLogin(object request, SourceItem item)
        {
            await Change(request, item.Key);
            if (retryProbe == item.Key) await Probe(item);
        }

        private async Task SignIn(SourceItem item)
        {
            var user = new TextBox { Header = "账号", IsSpellCheckEnabled = false, IsTextPredictionEnabled = false };
            var password = new PasswordBox { Header = "密码" };
            var form = new StackPanel { Spacing = 12, Children = { AccountHint(item), user, password } };
            try
            {
                if (await Confirm("登录 " + item.Name, form, "登录"))
                    await CompleteLogin(new { op = "login", key = item.Key, username = user.Text.Trim(),
                        password = password.Password }, item);
            }
            finally { password.Password = ""; user.Text = ""; }
        }

        private async Task Cookies(SourceItem item)
        {
            var fields = item.Cookies.Select(label => new PasswordBox { Header = label }).ToArray();
            var form = new StackPanel { Spacing = 12, Children = { AccountHint(item) } };
            foreach (var field in fields) form.Children.Add(field);
            try
            {
                if (await Confirm("登录 " + item.Name, form, "提交 Cookie"))
                    await CompleteLogin(new { op = "cookies", key = item.Key,
                        values = fields.Select(field => field.Password).ToArray() }, item);
            }
            finally { foreach (var field in fields) field.Password = ""; }
        }
    }
}
