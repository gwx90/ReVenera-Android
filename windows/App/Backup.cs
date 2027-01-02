using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using System.Text;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private bool working;
    private PasswordBox? currentPassword;
    private WebDavReview? currentReview;
    private StackPanel? taskArea;

    private async void DataAction(Func<CancellationToken, Task> operation)
    {
        if (covered || working || picking) return;
        working = true;
        var area = taskArea;
        using var current = CancellationTokenSource.CreateLinkedTokenSource(change.Token);
        try
        {
            if (area != null)
            {
                var cancel = new Button { Content = L("取消", "Cancel") };
                cancel.Click += (_, _) => current.Cancel();
                area.Children.Add(new ProgressBar { IsIndeterminate = true });
                area.Children.Add(cancel);
                area.StartBringIntoView();
            }
            await operation(current.Token);
        }
        catch (OperationCanceledException) { }
        catch (Exception error)
        {
            if (current.IsCancellationRequested) return;
            Warn(error switch
            {
                SourceFailure { Code: "conflict" } => L("本机书库或远端文件已变化，未覆盖。请重新读取并确认。",
                    "The library or remote file changed. Nothing was replaced. Load and confirm again."),
                SourceFailure { Code: "different_file" } => L("未找到原始漫画页，请核对书库副本。",
                    "The original page is missing. Check your library copy."),
                SourceFailure { Code: "legacy_history" } => L("仍有旧版 Windows 进度未匹配，未导出。请打开对应作品详情，或取消选择历史与进度。",
                    "Some older Windows positions still need matching. Open the comics’ details or exclude history before exporting."),
                SourceFailure { Code: "limit" } => L("备份超出限制。单个文件最大 16 MiB，可尝试取消图片收藏。",
                    "Backup limit exceeded. Files can be up to 16 MiB. Try excluding saved pictures."),
                SourceFailure { Code: "invalid_arguments" or "unsupported" } =>
                    L("请检查文件格式与版本，或核对 WebDAV 地址。", "Check the backup format and version or verify the WebDAV URL."),
                SourceFailure { Code: "network" or "timeout" or "offline" } =>
                    L("无法连接。请检查离线模式、网络、服务器地址和账号。", "Check offline mode, network, address and credentials."),
                SourceFailure { Code: "storage" } => L("无法保存书库，请检查空间与权限后重试。", "Check storage and permissions, then try again."),
                SourceFailure => L("操作失败。请检查文件、账号或服务器的 WebDAV 支持。", "Check the file, credentials and server's WebDAV support."),
                InvalidDataException invalid => invalid.Message,
                _ => L("操作失败。请检查文件权限、格式与可用空间。", "Check file permissions, format and available storage.")
            });
        }
        finally { area?.Children.Clear(); working = false; }
    }

    private async Task<string?> PickBackup(CancellationToken token)
    {
        picking = true;
        try
        {
            var picker = new FileOpenPicker { FileTypeFilter = { ".json" } };
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var file = await picker.PickSingleFileAsync();
            if (file == null || covered) return null;
            await using var stream = await file.OpenStreamForReadAsync();
            if (stream.Length is <= 0 or > Backup.Maximum) throw new SourceFailure("limit");
            var bytes = new byte[stream.Length];
            await stream.ReadExactlyAsync(bytes, token);
            return Backup.Decode(bytes);
        }
        finally { picking = false; }
    }

    private async Task<RestorePlan?> ConfirmBackup(string content, CancellationToken token, bool remote = false)
    {
        var shelf = await OpenShelf();
        var plan = await library.Inspect(shelf, content, token);
        var summary = plan.Data.Summary;
        var fields = new StackPanel { Spacing = 12 };
        fields.Children.Add(Text(L($"本地阅读记录 {summary.Local} 条，在线章节 {summary.Online} 条。",
            $"{summary.Local} local reading positions and {summary.Online} online chapters.")));
        if (summary.Online > 0)
            fields.Children.Add(Text(L("在线进度按分卷和章节合并。相同章节使用备份页码，其他章节保留。只有摘要的记录需打开作品详情后匹配目录。",
                "Progress is merged by volume and chapter. Matching chapters take the backup page. Others stay unchanged. Open the comic’s details to match entries that only have identifiers.")));
        fields.Children.Add(Text(L($"收藏夹 {summary.Folders} 个，收藏 {summary.Favorites} 条，图片 {summary.Pictures} 张，下载计划 {summary.Downloads} 条。",
            $"{summary.Folders} folders, {summary.Favorites} favorites, {summary.Pictures} pictures and {summary.Downloads} download plans.")));
        if (plan.Data.AndroidOnly > 0)
            fields.Children.Add(Text(L($"有 {plan.Data.AndroidOnly} 本书的 Android 旧版已读标记或章序号无法移植，请保留原备份。",
                $"Legacy Android read markers or chapter numbers cannot be transferred for {plan.Data.AndroidOnly} books. Keep the original backup.")));
        if (plan.Data.Skipped > 0) fields.Children.Add(Text(L($"跳过 {plan.Data.Skipped} 项未选中或重复的内容。",
            $"Excluded or duplicate items skipped: {plan.Data.Skipped}.")));
        if (plan.Missing > 0) fields.Children.Add(Text(L($"其中 {plan.Missing} 本缺少对应副本，保留记录等待导入原件。",
            $"{plan.Missing} missing books. Reading positions are retained until you import them.")));
        bool partial = remote && (plan.Missing > 0 || plan.OmitsData);
        if (partial) fields.Children.Add(Text(L("远端数据未完整合并。本次合并后可新建备份，无法替换远端文件。",
            "Some remote data will be skipped. You can create a new file but cannot replace this one.")));
        fields.Children.Add(Text(L("同一本书的进度和所选设置将按备份更新。收藏会合并，现有文件保留，新下载任务保持暂停。请只导入可信备份。",
            "Matching progress and selected settings will be updated. Favorites will merge. Existing files stay intact and new downloads start paused. Use trusted backups only.")));
        if (!await Ask(L("恢复前确认", "Review before restoring"), fields, L("合并并恢复", "Merge and restore"), token) || covered) return null;
        nav.IsEnabled = false;
        try { await library.Restore(shelf, plan, token); }
        finally { nav.IsEnabled = true; }
        ApplyTheme();
        trail.Clear();
        // Discard routes into the old library without replacing the active
        // form. The approved version belongs only to this set of controls.
        trail.Push((new(Section.Settings), 0, "settings.backup"));
        nav.IsBackEnabled = true;
        Inform(partial ? L("已合并选中的内容。请补齐本地副本，勾选远端已有的数据类型，再读取并合并后上传。",
            "Selected data merged. Include all existing remote categories, import any missing books and merge again to replace this file.") :
            L("已恢复书库。可从首页或阅读历史继续阅读。", "Library restored. Resume from Home or History."));
        return covered || token.IsCancellationRequested ? null : plan;
    }

    private async Task<string> ExportBackup(CancellationToken token)
    {
        await lastRead;
        var shelf = await OpenShelf();
        if (!library.State.Exclude.Contains("favorites")) await shelf.SyncLocal(library, token);
        return await library.Export(shelf, library.State.Exclude, token);
    }

    private void BackupPage()
    {
        var review = currentReview = new WebDavReview();
        page.Children.Add(Text(L("使用 ReVenera 书库 JSON，最大 16 MiB。书名和图片等个人内容以明文保存。请妥善保管。漫画原件、已下载的正文、账号、脚本、权限和设备设置不会随文件迁移。",
            "ReVenera library JSON, up to 16 MiB. Titles and saved images are stored in plain text. Protect these files. Books, downloaded chapters, accounts, scripts, permissions and device settings stay on this device.")));
        var selection = new Grid { ColumnSpacing = 12, RowSpacing = 4 };
        var options = new Dictionary<string, string>
        {
            ["history"] = L("历史与进度", "Reading history"), ["favorites"] = L("收藏夹", "Favorites"),
            ["pictures"] = L("图片收藏", "Saved pictures"), ["downloads"] = L("下载计划", "Download plans"),
            ["preferences"] = L("通用偏好", "General settings")
        };
        page.Children.Add(Heading(L("请选择导入、导出和同步的数据", "Include in import, export and sync"), true));
        foreach (var (key, label) in options)
        {
            var box = Identify(new CheckBox { Content = label, IsChecked = !library.State.Exclude.Contains(key) },
                "backup.include." + key, label);
            controls["backup.include." + key] = box;
            box.Click += (_, _) =>
            {
                if (working) { box.IsChecked = !library.State.Exclude.Contains(key); return; }
                var exclude = library.State.Exclude.ToHashSet();
                if (box.IsChecked == true) exclude.Remove(key); else exclude.Add(key);
                if (exclude.Count == options.Count) { box.IsChecked = true; Warn(L("请至少保留一项。", "Choose at least one item.")); return; }
                review.Reset();
                Saved(() => library.SetExclude([.. exclude]));
                box.IsChecked = !library.State.Exclude.Contains(key);
            };
            selection.Children.Add(box);
        }
        Arrange(selection, 156, 3);
        if (library.ReadOnly) foreach (var control in selection.Children.OfType<Control>()) control.IsEnabled = false;
        page.Children.Add(selection);
        var files = new Grid { ColumnSpacing = 12, RowSpacing = 8 };
        files.Children.Add(ActionButton(L("导出备份…", "Export backup…"), "\uE74E", () => DataAction(async token =>
        {
            var data = await ExportBackup(token);
            if (await SaveCopy(Encoding.UTF8.GetBytes(data), "ReVenera", ".json", "JSON", token))
                Inform(L("已保存备份。", "Backup saved."));
        }), "backup.export", primary: true));
        files.Children.Add(ActionButton(L("导入备份…", "Import backup…"), "\uE8E5", () => DataAction(async token =>
        {
            review.Reset();
            var data = await PickBackup(token);
            if (data != null) await ConfirmBackup(data, token);
        }), "backup.import"));
        Arrange(files, 192, 2);
        page.Children.Add(files);
        taskArea = new StackPanel { Spacing = 8 };
        page.Children.Add(taskArea);
        page.Children.Add(Heading("WebDAV", true));
        page.Children.Add(Text(L("输入完整 HTTPS 文件地址。凭据只用于当前表单。替换已有文件前，请确认合并远端书库并补齐缺少的本地副本。服务器需提供强 ETag。",
            "Enter the full HTTPS file URL. Credentials stay in this form. Merge the remote library with all local copies present before replacing it. The server must supply a strong ETag.")));
        var url = Identify(new TextBox { Header = L("备份文件网址", "Backup URL"),
            PlaceholderText = "https://…/ReVenera.json", MaxLength = 2048 }, "backup.url", "WebDAV URL");
        var user = Identify(new TextBox { Header = L("账号", "Username"), MaxLength = 256 }, "backup.user", L("账号", "Username"));
        var password = currentPassword = Identify(new PasswordBox { Header = L("密码", "Password"), MaxLength = 1024 },
            "backup.password", L("密码", "Password"));
        controls["backup.url"] = url;
        controls["backup.user"] = user;
        controls["backup.password"] = password;
        var login = new Grid { ColumnSpacing = 12, RowSpacing = 8, Children = { user, password } };
        Arrange(login, 216, 2);
        page.Children.Add(url);
        page.Children.Add(login);
        url.TextChanged += (_, _) => review.Reset();
        user.TextChanged += (_, _) => review.Reset();
        password.PasswordChanged += (_, _) => review.Reset();
        async Task Sync(bool push, CancellationToken token)
        {
            if (library.State.Network.Offline) throw new SourceFailure("offline");
            string address = url.Text.Trim(), username = user.Text, expected = review.Tag;
            review.Reset();
            if (!Uri.TryCreate(address, UriKind.Absolute, out var uri) || uri.Scheme != Uri.UriSchemeHttps ||
                uri.UserInfo != "" || uri.Query != "" || uri.Fragment != "" || uri.AbsolutePath.EndsWith('/'))
                throw new SourceFailure("invalid_arguments");
            int generation = review.Generation;
            var shelf = await OpenShelf();
            // Opening the encrypted source store can yield. Never pair a
            // changed password with an endpoint from an earlier edit.
            token.ThrowIfCancellationRequested();
            if (generation != review.Generation || covered) return;
            if (!push)
            {
                // Retain the original shape for replacement checks. Inspect
                // and Restore apply the selected categories locally.
                var remote = await shelf.Run<Backup>(new { op = "syncPull", url = address, username,
                    password = password.Password }, token, "@sync");
                if (generation != review.Generation || covered) return;
                await review.Merge(remote, data => ConfirmBackup(data, token, remote: true));
                return;
            }
            var title = expected == "" ? L("新建远程备份？", "Create a remote backup?") : L("替换已合并的版本？", "Replace the merged version?");
            if (!await Ask(title, Text(address), L("上传", "Upload"), token) || covered) return;
            var content = await ExportBackup(token);
            if (generation != review.Generation || covered) return;
            await shelf.Run<Backup>(new { op = "syncPush", url = address, username,
                password = password.Password, content, etag = expected, exclude = library.State.Exclude }, token, "@sync");
            Inform(L("已上传备份。", "Backup uploaded."));
        }
        var network = new Grid { ColumnSpacing = 12, RowSpacing = 8 };
        network.Children.Add(ActionButton(L("读取并预览", "Download and review"), "\uE896", () => DataAction(t => Sync(false, t)), "backup.pull"));
        network.Children.Add(ActionButton(L("上传备份", "Upload backup"), "\uE898", () => DataAction(t => Sync(true, t)), "backup.push"));
        Arrange(network, 196, 2);
        if (library.State.Network.Offline) foreach (var control in network.Children.OfType<Control>()) control.IsEnabled = false;
        page.Children.Add(network);
        if (library.State.Network.Offline) page.Children.Add(Text(L("离线模式已开启，请先在网络设置里恢复联网。", "Disable offline mode to use WebDAV.")));
    }
}
