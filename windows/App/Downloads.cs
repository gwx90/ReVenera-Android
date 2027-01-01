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
            var jobs = state.Downloads.Where(d => d.Book.Same(detail.Book))
                .Select(d => (d.Chapter.Id, d.Chapter.Group)).ToHashSet();
            var chapters = detail.Chapters.Select((chapter, position) => (chapter, position))
                .Where(item => !jobs.Contains((item.chapter.Id, item.chapter.Group))).ToArray();
            if (chapters.Length == 0)
            {
                Report(detail.Chapters.Length == 0 ? L("这部作品没有可下载的章节。", "No chapters available for download.") : L("全部章节都已加入下载队列。", "All chapters are already queued."));
                return;
            }
            var list = Identify(new ListView
            {
                SelectionMode = ListViewSelectionMode.Multiple,
                MaxHeight = Math.Clamp(owner.nav.ActualHeight - 312, 152, 400),
                ItemsSource = chapters.Select(c => c.chapter.Label).ToArray()
            }, "download.chapters", L("选择要下载的章节", "Choose chapters to download"));
            var select = new Button { Content = L("全选", "Select all") };
            select.Click += (_, _) =>
            {
                if (list.SelectedItems.Count == chapters.Length) list.SelectedItems.Clear();
                else list.SelectAll();
            };
            var form = new StackPanel { Spacing = 8, Children = { Text(detail.Book.Title), select, list } };
            var dialog = Dialog(L("下载章节", "Download chapters"), form, L("开始下载", "Start download"));
            dialog.IsPrimaryButtonEnabled = false;
            list.SelectionChanged += (_, _) =>
            {
                dialog.IsPrimaryButtonEnabled = list.SelectedItems.Count > 0;
                select.Content = list.SelectedItems.Count == chapters.Length ? L("取消全选", "Clear selection") : L("全选", "Select all");
            };
            if (chapters.Length == 1) list.SelectedIndex = 0;
            if (!await Show(dialog)) return;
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
            body.Children.Add(Text(L("切换页面或最小化窗口时会继续下载。重新启动后自动接着下载，已暂停的任务保留暂停状态。", "Downloads continue in the background and resume on launch. Paused chapters stay paused."),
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
            async Task ChangeJob(DownloadJob task, string op)
            {
                if (op == "cancelDownload")
                {
                    bool complete = task.Status == "complete";
                    var verb = complete ? L("删除下载", "Delete download") : L("取消下载", "Cancel download");
                    if (!await Confirm(verb + "？", Text($"《{task.Book.Title}》{task.Chapter.Label}\n" +
                        (complete ? L("将移除本机的该章文件，保留阅读位置和收藏。", "Remove this chapter from this device. Your place and favorites will be kept.") : L("将移除尚未完成的章节文件。", "Incomplete chapter files will be removed."))), verb)) return;
                }
                var result = await shelf.Collection(new { op, task.Job }, owner.lifetime.Token);
                if (op is "resume" or "prioritize") owner.RunDownloads();
                if (!active.IsCancellationRequested) Render(result);
            }

            // Keep buttons and keyboard focus stable as pages arrive.
            long revision = -1;
            (string, string)[] ids = [];
            var rows = new Dictionary<string, Action<DownloadJob>>();
            void Render(CollectionState result)
            {
                if (active.IsCancellationRequested || result.Revision <= revision) return;
                revision = result.Revision;
                var jobs = result.Downloads;
                var complete = jobs.Count(j => j.Status == "complete");
                var downloads = Space(jobs.Sum(j => j.Bytes));
                var cache = Space(result.CacheBytes);
                summary.Text = L($"已完成 {complete} / {jobs.Length} 章 · 下载 {downloads} · 缓存 {cache}",
                    $"Completed {complete} / {jobs.Length} chapters · Downloads {downloads} · Cache {cache}");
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
                if (jobs.Length == 0) tasks.Children.Add(Text(L("在作品详情中选择「下载章节」即可离线阅读。", "Choose Download chapters in comic details to read offline.")));
                for (int i = 0; i < jobs.Length; i++)
                {
                    var task = jobs[i];
                    string id = $"saved.job.{i}";
                    var panel = new StackPanel { Spacing = 8 };
                    panel.Children.Add(Text(task.Book.Title, "BodyStrongTextBlockStyle"));
                    panel.Children.Add(Text(SourceName(sources, task.Book) + " · " + task.Chapter.Label, "CaptionTextBlockStyle"));
                    var statusText = Text("");
                    var bar = Identify(new ProgressBar(), id + ".progress", task.Book.Title + " " + task.Chapter.Label + L(" 下载进度", " download progress"));
                    panel.Children.Add(bar);
                    panel.Children.Add(statusText);
                    rows[task.Job] = d =>
                    {
                        bar.IsIndeterminate = d.Status == "queued" && d.Total == 0;
                        bar.Maximum = Math.Max(1, d.Total);
                        bar.Value = d.Done;
                        string label = d.Status switch
                        {
                            "complete" => L("已完成", "Complete"),
                            "failed" => L("下载失败", "Failed"),
                            "paused" => L("已暂停", "Paused"),
                            _ => d.Job == jobs.FirstOrDefault(j => j.Status == "queued")?.Job ? L("正在下载", "Downloading") : L("等待下载", "Queued")
                        };
                        statusText.Text = $"{label} · {d.Done} / {(d.Total == 0 ? "…" : d.Total)} {L("页", "pages")} · {Space(d.Bytes)}";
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
                        if (jobs.Take(i).Any(d => d.Status == "queued"))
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
