using Microsoft.UI.Xaml.Controls;
using Microsoft.Web.WebView2.Core;
using System.Text.Json;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private async Task WebLogin(SourceItem item, Uri site)
        {
            var browser = Identify(new WebView2 { Height = Math.Clamp(owner.nav.ActualHeight - 320, 184, 440) },
                "sources.webview", L("在隔离的浏览器中登录 ", "Use isolated browser to sign in to ") + item.Name);
            var address = Text(site.GetLeftPart(UriPartial.Authority), "BodyStrongTextBlockStyle");
            var panel = new StackPanel { Spacing = 8, Children = { address, browser,
                Text(L($"完成登录会把当前地址、标题、匹配的 Cookie 和站点本地存储交给 {item.Name}。", $"Completing sign-in shares the current URL, title, matching cookies and local storage with {item.Name}.")) } };
            var dialog = Dialog(L("网页登录", "Web sign-in"), panel, L("完成登录", "Complete sign-in"));
            dialog.IsPrimaryButtonEnabled = false;
            var directory = Directory.CreateTempSubdirectory("ReVenera-Web-");
            object? request = null;
            bool failed = false, closed = false;
            long navigation = 0;
            // HTTPS redirects can visit identity providers. Only the initial
            // origin may contribute credentials, after explicit confirmation.
            bool OnSite(string url) => Secure(url, out var current) &&
                current.GetLeftPart(UriPartial.Authority) == site.GetLeftPart(UriPartial.Authority);

            dialog.Opened += async (_, _) =>
            {
                try
                {
                    var environment = await CoreWebView2Environment.CreateWithOptionsAsync(null, directory.FullName, null);
                    if (closed || token.IsCancellationRequested) return;
                    var options = environment.CreateCoreWebView2ControllerOptions();
                    options.IsInPrivateModeEnabled = true;
                    await browser.EnsureCoreWebView2Async(environment, options);
                    if (closed || token.IsCancellationRequested) return;
                    var web = browser.CoreWebView2;
                    web.Settings.AreHostObjectsAllowed = false;
                    web.Settings.IsWebMessageEnabled = false;
                    web.Settings.AreDevToolsEnabled = false;
                    web.Settings.AreDefaultContextMenusEnabled = false;
                    web.Settings.IsPasswordAutosaveEnabled = false;
                    web.Settings.IsGeneralAutofillEnabled = false;
                    web.NewWindowRequested += (_, args) => args.Handled = true;
                    web.PermissionRequested += (_, args) => args.State = CoreWebView2PermissionState.Deny;
                    web.DownloadStarting += (_, args) => args.Cancel = true;
                    web.LaunchingExternalUriScheme += (_, args) => args.Cancel = true;
                    web.NavigationStarting += (_, args) =>
                    {
                        navigation++;
                        dialog.IsPrimaryButtonEnabled = false;
                        if (!Secure(args.Uri, out var current)) args.Cancel = true;
                        else address.Text = current.GetLeftPart(UriPartial.Authority);
                    };
                    web.NavigationCompleted += (_, args) =>
                    {
                        if (closed) return;
                        dialog.IsPrimaryButtonEnabled = args.IsSuccess && OnSite(web.Source);
                        if (!args.IsSuccess) address.Text = L("加载失败，请关闭后重试。", "Loading failed. Close and try again.");
                    };
                    web.Navigate(site.AbsoluteUri);
                }
                catch (Exception)
                {
                    if (closed) return;
                    failed = true;
                    dialog.Hide();
                }
            };
            dialog.PrimaryButtonClick += async (_, args) =>
            {
                var defer = args.GetDeferral();
                try
                {
                    var web = browser.CoreWebView2;
                    long current = navigation;
                    string url = web.Source;
                    if (!OnSite(url)) throw new SourceFailure("invalid_origin");
                    string title = web.DocumentTitle;
                    var cookies = await web.CookieManager.GetCookiesAsync(url);
                    var json = await web.ExecuteScriptAsync("Object.fromEntries(Object.entries(localStorage))");
                    if (navigation != current || web.Source != url) throw new SourceFailure("invalid_origin");
                    request = new { op = "web", key = item.Key, item.ScriptDigest, item.SessionId, url, title,
                        cookies = string.Join("; ", cookies.Select(c => c.Name + "=" + c.Value)),
                        storage = JsonSerializer.Deserialize<Dictionary<string, string>>(json) };
                }
                catch (Exception) { failed = true; }
                finally { defer.Complete(); }
            };
            try
            {
                if (!await Show(dialog) && !failed) return;
            }
            finally
            {
                closed = true;
                browser.Close();
                _ = RemoveProfile(directory);
            }
            if (failed || request == null) throw new SourceFailure("web");
            await CompleteLogin(request, item);
        }

        private static async Task RemoveProfile(DirectoryInfo directory)
        {
            // WebView2 can briefly hold files open after Close().
            for (int i = 0; i < 8; i++)
            {
                await Task.Delay(500);
                try { directory.Delete(recursive: true); return; }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
            }
        }
    }
}
