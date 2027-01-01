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
                Report(detail.Chapters.Length == 0 ? "这部作品没有可下载的章节。" : "全部章节都已加入下载队列。");
                return;
            }
            var list = Identify(new ListView
            {
                SelectionMode = ListViewSelectionMode.Multiple,
                MaxHeight = Math.Clamp(owner.nav.ActualHeight - 312, 152, 400),
                ItemsSource = chapters.Select(c => c.chapter.Label).ToArray()
            }, "download.chapters", "选择要下载的章节");
            var select = new Button { Content = "全选" };
            select.Click += (_, _) =>
            {
                if (list.SelectedItems.Count == chapters.Length) list.SelectedItems.Clear();
                else list.SelectAll();
            };
            var form = new StackPanel { Spacing = 8, Children = { Text(detail.Book.Title), select, list } };
            var dialog = Dialog("下载章节", form, "开始下载");
            dialog.IsPrimaryButtonEnabled = false;
            list.SelectionChanged += (_, _) =>
            {
                dialog.IsPrimaryButtonEnabled = list.SelectedItems.Count > 0;
                select.Content = list.SelectedItems.Count == chapters.Length ? "取消全选" : "全选";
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
            if (!token.IsCancellationRequested) Report($"已加入 {selected.Length} 章，请在「下载」中查看进度。", true);
        }

        private async Task Downloads(StackPanel body, ShelfState sources, CancellationToken active)
        {
            var summary = Text("");
            body.Children.Add(summary);
            body.Children.Add(Text("切换页面或最小化窗口时会继续下载。重新启动后自动接着下载，已暂停的任务保留暂停状态。",
                "CaptionTextBlockStyle"));
            var actions = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
            actions.Children.Add(Command("清理缓存", "saved.cache", async () =>
            {
                if (!await Confirm("清理缓存？", Text("保留漫画、已下载章节、收藏图片和未完成的下载。"), "清理")) return;
                await Apply(new { op = "clearCache" });
                Report("已清理缓存。", true);
            }));
            actions.Children.Add(Command("继续队列", "saved.continue", () =>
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
                    var verb = complete ? "删除下载" : "取消下载";
                    if (!await Confirm(verb + "？", Text($"《{task.Book.Title}》{task.Chapter.Label}\n" +
                        (complete ? "将移除本机的该章文件，保留阅读位置和收藏。" : "将移除尚未完成的章节文件。")), verb)) return;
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
                summary.Text = $"已完成 {jobs.Count(j => j.Status == "complete")} / {jobs.Length} 章" +
                    $" · 下载 {Space(jobs.Sum(j => j.Bytes))} · 缓存 {Space(result.CacheBytes)}";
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
                if (jobs.Length == 0) tasks.Children.Add(Text("在作品详情中选择「下载章节」即可离线阅读。"));
                for (int i = 0; i < jobs.Length; i++)
                {
                    var task = jobs[i];
                    string id = $"saved.job.{i}";
                    var panel = new StackPanel { Spacing = 8 };
                    panel.Children.Add(Text(task.Book.Title, "BodyStrongTextBlockStyle"));
                    panel.Children.Add(Text(SourceName(sources, task.Book) + " · " + task.Chapter.Label, "CaptionTextBlockStyle"));
                    var statusText = Text("");
                    var bar = Identify(new ProgressBar(), id + ".progress", task.Book.Title + " " + task.Chapter.Label + " 下载进度");
                    panel.Children.Add(bar);
                    panel.Children.Add(statusText);
                    rows[task.Job] = d =>
                    {
                        bar.IsIndeterminate = d.Status == "queued" && d.Total == 0;
                        bar.Maximum = Math.Max(1, d.Total);
                        bar.Value = d.Done;
                        string label = d.Status switch
                        {
                            "complete" => "已完成",
                            "failed" => "下载失败",
                            "paused" => "已暂停",
                            _ => d.Job == jobs.FirstOrDefault(j => j.Status == "queued")?.Job ? "正在下载" : "等待下载"
                        };
                        statusText.Text = $"{label} · {d.Done} / {(d.Total == 0 ? "…" : d.Total)} 页 · {Space(d.Bytes)}";
                        if (d.Status == "failed") statusText.Text += "\n" + new SourceFailure(d.Error).Message;
                    };
                    rows[task.Job](task);
                    bool done = task.Status == "complete";
                    var commands = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                    if (done)
                        commands.Children.Add(owner.ButtonFor("离线阅读", "离线阅读 " + task.Book.Title + task.Chapter.Label,
                            () => OpenSaved(task.Book, id + ".read", true, true, task.Chapter), id + ".read", "AccentButtonStyle"));
                    else if (task.Status == "queued")
                    {
                        commands.Children.Add(Command("暂停", id + ".pause", () => ChangeJob(task, "pause")));
                        if (jobs.Take(i).Any(d => d.Status == "queued"))
                            commands.Children.Add(Command("优先下载", id + ".first", () => ChangeJob(task, "prioritize")));
                    }
                    else commands.Children.Add(Command(task.Status == "failed" ? "重试" : "恢复", id + ".resume",
                        () => ChangeJob(task, "resume")));
                    commands.Children.Add(Command(done ? "删除下载" : "取消下载", id + ".remove",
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
