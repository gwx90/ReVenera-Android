using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private static string Space(long bytes) => bytes switch
        {
            < 1024 => $"{bytes} B",
            < 1024 * 1024 => $"{bytes / 1024.0:F1} KB",
            < 1024L * 1024 * 1024 => $"{bytes / 1048576.0:F1} MB",
            _ => $"{bytes / 1073741824.0:F2} GB"
        };

        private async Task ChooseChapters(OnlineDetails detail)
        {
            var state = await shelf.Collection(new { op = "library" }, token);
            var existing = state.Downloads.Where(d => d.Book.Same(detail.Book)).ToArray();
            if (existing.Any(d => d.Archive))
            {
                Report(L("已有整包下载，请在「下载」中查看进度。", "An archive is already queued. Check Downloads for progress."));
                return;
            }
            var jobs = existing.Select(d => (d.Chapter.Id, d.Chapter.Group)).ToHashSet();
            var chapters = detail.Chapters.Select((chapter, position) => (chapter, position))
                .Where(item => !jobs.Contains((item.chapter.Id, item.chapter.Group))).ToArray();
            OnlineArchives? archives = null;
            string? warning = null;
            if (detail.Archives && existing.Length == 0)
            {
                try
                {
                    archives = await shelf.Browse<OnlineArchives>(new { op = "archives", detail.Book.Key, detail.Book.Id }, token);
                }
                catch (SourceFailure error) when (chapters.Length > 0 && !token.IsCancellationRequested)
                {
                    warning = L("整包暂不可用，可按章节下载。", "Archives are unavailable. You can still download chapters.") +
                        " " + SourceMessage(error);
                }
            }
            var packages = archives?.Items ?? [];
            if (chapters.Length == 0 && packages.Length == 0)
            {
                Report(existing.Length == 0 ? L("这部作品暂无可下载的内容。", "No downloads available for this comic.") :
                    L("全部章节都已加入下载队列。", "All chapters are already queued."));
                return;
            }
            var options = packages.Select(a => L("整包 · ", "Archive · ") + a.Title).ToList();
            if (chapters.Length > 0) options.Insert(0, L("按章节下载", "By chapter"));
            var method = Identify(new ComboBox
            {
                Header = L("下载方式", "Download method"), HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = options, SelectedIndex = 0
            }, "download.method", L("下载方式", "Download method"));
            int PackageIndex() => method.SelectedIndex - (chapters.Length > 0 ? 1 : 0);
            var description = Text("", "CaptionTextBlockStyle");
            var list = Identify(new ListView
            {
                SelectionMode = ListViewSelectionMode.Multiple,
                MaxHeight = Math.Clamp(owner.nav.ActualHeight - (packages.Length == 0 ? 312 : 392), 112, 400),
                ItemsSource = chapters.Select(c => c.chapter.Label).ToArray()
            }, "download.chapters", L("选择要下载的章节", "Choose chapters to download"));
            var select = new Button { Content = L("全选", "Select all") };
            select.Click += (_, _) =>
            {
                if (list.SelectedItems.Count == chapters.Length) list.SelectedItems.Clear();
                else list.SelectAll();
            };
            var form = new StackPanel { Spacing = 8, Children = { Text(detail.Book.Title) } };
            if (packages.Length > 0) form.Children.Add(method);
            if (warning != null) form.Children.Add(Text(warning, "CaptionTextBlockStyle"));
            form.Children.Add(description);
            form.Children.Add(select);
            form.Children.Add(list);
            var dialog = Dialog(L("下载漫画", "Download comic"), form, L("开始下载", "Start download"));
            void Refresh()
            {
                var index = PackageIndex();
                bool byChapter = chapters.Length > 0 && index < 0;
                select.Visibility = list.Visibility = byChapter ? Visibility.Visible : Visibility.Collapsed;
                description.Text = index >= 0 ? packages[index].Description : "";
                description.Visibility = description.Text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
                dialog.IsPrimaryButtonEnabled = index >= 0 || byChapter && list.SelectedItems.Count > 0;
                select.Content = list.SelectedItems.Count == chapters.Length ? L("取消全选", "Clear selection") : L("全选", "Select all");
            }
            list.SelectionChanged += (_, _) => Refresh();
            method.SelectionChanged += (_, _) => Refresh();
            if (chapters.Length == 1) list.SelectedIndex = 0;
            Refresh();
            if (!await Show(dialog)) return;
            int package = PackageIndex();
            if (package >= 0 && archives != null)
            {
                await shelf.Collection(archives.Enqueue(detail.Book, package), owner.lifetime.Token);
                owner.RunDownloads();
                if (!token.IsCancellationRequested)
                    Report(L("已加入整包下载，请在「下载」中查看进度。", "Archive queued. View progress in Downloads."), true);
                return;
            }
            var selected = chapters.Where((_, i) => list.SelectedRanges.Any(range =>
                i >= range.FirstIndex && i <= range.LastIndex)).ToArray();
            if (selected.Length == 0) return;
            await shelf.Collection(new
            {
                op = "enqueue",
                detail.Book,
                chapters = selected.Select(item => item.chapter).ToArray(),
                positions = selected.Select(item => item.position).ToArray()
            }, owner.lifetime.Token);
            owner.RunDownloads();
            if (!token.IsCancellationRequested) Report(L($"已加入 {selected.Length} 章，请在「下载」中查看进度。", $"Queued {selected.Length} chapters. View progress in Downloads."), true);
        }

        private async Task Downloads(StackPanel body, ShelfState sources, CancellationToken active)
        {
            var summary = Text("");
            body.Children.Add(summary);
            body.Children.Add(Text(L("切换页面或最小化窗口时会继续下载。重新启动后自动接着下载，已暂停的任务保留暂停状态。", "Downloads continue in the background and resume on launch. Paused tasks stay paused."),
                "CaptionTextBlockStyle"));
            var actions = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
            actions.Children.Add(Command(L("清理缓存", "Clear cache"), "saved.cache", async () =>
            {
                if (!await Confirm(L("清理缓存？", "Clear cache?"), Text(L("保留漫画、已下载章节、收藏图片和未完成的下载。", "Books, chapters, saved pictures and partial downloads will be kept.")), L("清理", "Clear"))) return;
                await Apply(new { op = "clearCache" });
                Report(L("已清理缓存。", "Cache cleared."), true);
            }));
            actions.Children.Add(Command(L("继续队列", "Resume queue"), "saved.continue", () =>
            {
                owner.RunDownloads();
                return Task.CompletedTask;
            }));
            Arrange(actions, 148, 2);
            body.Children.Add(actions);
            var tasks = new StackPanel { Spacing = 16 };
            body.Children.Add(tasks);
            static string Title(DownloadJob job) => job.Archive ? L("整包", "Archive") : job.Chapter.Label;
            async Task ChangeJob(DownloadJob task, string op)
            {
                if (op == "cancelDownload")
                {
                    bool complete = task.Status == "complete";
                    var verb = complete ? L("删除下载", "Delete download") : L("取消下载", "Cancel download");
                    if (!await Confirm(verb + "？", Text($"《{task.Book.Title}》{Title(task)}\n" +
                        (complete ? L("将移除本机的该章文件，保留阅读位置和收藏。", "Remove this chapter from this device. Your place and favorites will be kept.") : L("将移除未完成的下载文件。", "Incomplete download files will be removed."))), verb)) return;
                }
                var result = await shelf.Collection(new { op, task.Job }, owner.lifetime.Token);
                if (op is "resume" or "prioritize") owner.RunDownloads();
                if (!active.IsCancellationRequested) Render(result);
            }

            // Keep buttons and keyboard focus stable as pages arrive.
            long revision = -1;
            (string, string)[] ids = [];
            var rows = new Dictionary<string, Action<DownloadJob>>();
            // A single archive step can stream for minutes. Refresh only
            // while this view is active, and never overlap two polls.
            bool hasArchive = false, polling = false;
            async Task WatchArchive()
            {
                polling = true;
                try
                {
                    while (hasArchive)
                    {
                        await Task.Delay(TimeSpan.FromSeconds(1), active);
                        if (hasArchive) Render(await shelf.Collection(new { op = "library" }, active));
                    }
                }
                catch (OperationCanceledException) when (active.IsCancellationRequested) { }
                catch (Exception error)
                {
                    if (!active.IsCancellationRequested) Report(SourceMessage(error));
                }
                finally { polling = false; }
            }
            void Render(CollectionState result)
            {
                if (active.IsCancellationRequested || result.Revision <= revision) return;
                revision = result.Revision;
                var jobs = result.Downloads;
                bool online = !owner.library.State.Network.Offline;
                hasArchive = online && jobs.Any(j => j.Archive && j.Status == "queued");
                if (hasArchive && !polling) _ = WatchArchive();
                var complete = jobs.Count(j => j.Status == "complete");
                var downloads = Space(jobs.Sum(j => j.Bytes));
                var cache = Space(result.CacheBytes);
                summary.Text = L($"已完成 {complete} / {jobs.Length} 项 · 下载 {downloads} · 缓存 {cache}",
                    $"Completed {complete} / {jobs.Length} items · Downloads {downloads} · Cache {cache}");
                var next = jobs.Select(d => (d.Job, d.Status)).ToArray();
                if (ids.SequenceEqual(next) && next.Length != 0)
                {
                    foreach (var task in jobs) rows[task.Job](task);
                    return;
                }
                ids = next;
                foreach (var id in owner.controls.Keys.Where(k => k.StartsWith("saved.job.")).ToArray())
                    owner.controls.Remove(id);
                rows.Clear();
                tasks.Children.Clear();
                if (jobs.Length == 0) tasks.Children.Add(Text(L("在作品详情中选择「下载」即可离线阅读。", "Choose Download in comic details to read offline.")));
                for (int i = 0; i < jobs.Length; i++)
                {
                    var task = jobs[i];
                    string id = $"saved.job.{i}";
                    var panel = new StackPanel { Spacing = 8 };
                    panel.Children.Add(Text(task.Book.Title, "BodyStrongTextBlockStyle"));
                    panel.Children.Add(Text(SourceName(sources, task.Book) + " · " + Title(task), "CaptionTextBlockStyle"));
                    var statusText = Text("");
                    var bar = Identify(new ProgressBar(), id + ".progress", task.Book.Title + " " + Title(task) + L(" 下载进度", " download progress"));
                    panel.Children.Add(bar);
                    panel.Children.Add(statusText);
                    rows[task.Job] = d =>
                    {
                        long total = d.Archive ? d.TotalBytes : d.Total;
                        long received = d.Archive ? d.Bytes : d.Done;
                        bar.IsIndeterminate = online && d.Status == "queued" && total == 0;
                        bar.Maximum = Math.Max(1, total);
                        bar.Value = Math.Min(received, total);
                        string label = d.Status switch
                        {
                            "complete" => L("已完成", "Complete"),
                            "failed" => L("下载失败", "Failed"),
                            "paused" => L("已暂停", "Paused"),
                            _ when !online => L("等待联网", "Waiting for connection"),
                            _ => d.Job == result.QueuedJobs.FirstOrDefault() ? L("正在下载", "Downloading") : L("等待下载", "Queued")
                        };
                        statusText.Text = d.Archive
                            ? $"{label} · {Space(d.Bytes)} / {(d.TotalBytes == 0 ? "…" : Space(d.TotalBytes))}"
                            : $"{label} · {d.Done} / {(d.Total == 0 ? "…" : d.Total)} {L("页", "pages")} · {Space(d.Bytes)}";
                        if (d.Status == "failed") statusText.Text += "\n" + SourceMessage(new SourceFailure(d.Error));
                    };
                    rows[task.Job](task);
                    bool done = task.Status == "complete";
                    var commands = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                    if (done)
                        commands.Children.Add(owner.ButtonFor(L("离线阅读", "Read offline"), L("离线阅读 ", "Read offline ") + task.Book.Title + task.Chapter.Label,
                            () => OpenSaved(task.Book, id + ".read", true, true, task.Chapter), id + ".read", "AccentButtonStyle"));
                    else if (task.Status == "queued")
                    {
                        commands.Children.Add(Command(L("暂停", "Pause"), id + ".pause", () => ChangeJob(task, "pause")));
                        if (task.Job != result.QueuedJobs.FirstOrDefault())
                            commands.Children.Add(Command(L("优先下载", "Download next"), id + ".first", () => ChangeJob(task, "prioritize")));
                    }
                    else commands.Children.Add(Command(task.Status == "failed" ? L("重试", "Retry") : L("恢复", "Resume"), id + ".resume",
                        () => ChangeJob(task, "resume")));
                    commands.Children.Add(Command(done ? L("删除下载", "Delete download") : L("取消下载", "Cancel download"), id + ".remove",
                        () => ChangeJob(task, "cancelDownload")));
                    Arrange(commands, 128, 3);
                    panel.Children.Add(commands);
                    tasks.Children.Add(panel);
                }
            }
            owner.queueChanged = Render;
            Render(await shelf.Collection(new { op = "library" }, active));
        }
    }
}
