using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private bool InCollection => here is { Book: null, Online: null, Query: "",
        Section: Section.Favorites or Section.Updates or Section.Pictures or Section.Downloads };

    private readonly CancellationTokenSource lifetime = new();
    private bool draining, runRequested;
    private Action<CollectionState>? queueChanged;
    private string selectedFolder = "", favoritesQuery = "", picturesQuery = "";
    private int favoriteSort;
    private bool onlyUnread = true;
    private string? remoteKey, remoteFolder;

    private Task<SourceShelf> OpenShelf() => sourceSession is { IsFaulted: false }
        ? sourceSession : sourceSession = InitializeShelf();

    private async Task<SourceShelf> InitializeShelf()
    {
        var shelf = await Task.Run(() => SourceSession.Open(library.SourceRoot));
        shelf.UiLanguage = locale;
        try { await shelf.Network(library.State.Network); return shelf; }
        catch { shelf.Dispose(); throw; }
    }

    private void StartCollection()
    {
        SyncStars();
        RunDownloads();
        SetUpdateTimer();
        if (library.State.UpdateAlerts) EnableAlerts();
    }

    private void StopCollection()
    {
        lifetime.Cancel();
        updateTimer.Stop();
        DisableAlerts();
        StopSharing();
    }

    private async void SyncStars()
    {
        try { await (await OpenShelf()).SyncLocal(library, lifetime.Token); }
        catch (Exception e) { if (!lifetime.IsCancellationRequested) Warn(SourceMessage(e)); }
    }

    // A rapid Back followed by opening another title must observe visits in
    // display order, even if the first disk write is still in progress.
    private Task lastRead = Task.CompletedTask;
    private async Task MarkRead(Task previous, OnlineBook book, string visit)
    {
        try
        {
            await previous;
            var shelf = await OpenShelf();
            if (book.Local) await shelf.SyncLocal(library, lifetime.Token);
            await shelf.Collection(new { op = "read", book.Key, book.Id, visit }, lifetime.Token);
        }
        catch (Exception e) { if (!lifetime.IsCancellationRequested) Warn(SourceMessage(e)); }
    }

    // This consumer belongs to the window, not the selected navigation page.
    // A second enqueue during the last await must restart the drain.
    private async void RunDownloads()
    {
        runRequested = true;
        if (draining) return;
        draining = true;
        try
        {
            while (runRequested && !lifetime.IsCancellationRequested)
            {
                runRequested = false;
                var shelf = await OpenShelf();
                await shelf.Drain(lifetime.Token, state => queueChanged?.Invoke(state),
                    () => library.State.DownloadThreads, () => library.State.Network.Offline);
            }
        }
        catch (Exception error)
        {
            if (!lifetime.IsCancellationRequested)
                Warn(L("下载已中断，可在下载队列中重试。", "Download interrupted. Retry in Downloads.") + (error is SourceFailure ? SourceMessage(error) : ""));
        }
        finally { draining = false; }
    }

    private void Inform(string message)
    {
        notice.Severity = InfoBarSeverity.Success;
        notice.Message = message;
        notice.IsOpen = true;
    }

    private async Task<bool> Ask(string title, UIElement body, string primary, CancellationToken token,
                                 Action<ContentDialog>? configure = null)
    {
        if (picking || token.IsCancellationRequested) return false;
        var dialog = new ContentDialog
        {
            XamlRoot = nav.XamlRoot, RequestedTheme = nav.RequestedTheme, Title = title, Content = body,
            PrimaryButtonText = primary, CloseButtonText = L("取消", "Cancel"), DefaultButton = ContentDialogButton.Close
        };
        configure?.Invoke(dialog);
        picking = true;
        try { return await Present(dialog) == ContentDialogResult.Primary && !token.IsCancellationRequested; }
        finally { picking = false; }
    }

    private async void ChooseFolder(OnlineBook book, OnlineChapter[] chapters, string? from = null, string updateTime = "")
    {
        var token = change.Token;
        try
        {
            var shelf = await OpenShelf();
            var state = await shelf.SyncLocal(library, token);
            var membership = state.Favorites.Where(f => f.Book.Same(book)).Select(f => f.Folder).ToArray();
            var folders = new ComboBox { Header = L("收藏文件夹", "Favorites folder"), HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = state.Folders, SelectedItem = from ?? membership.FirstOrDefault() ?? state.DefaultFor(library) };
            var create = new TextBox { Header = L("或新建文件夹", "Or create a folder"), MaxLength = 64, PlaceholderText = L("文件夹名称", "Folder name") };
            var form = new StackPanel { Spacing = 12, Children = { folders, create } };
            var copy = new CheckBox { Content = L("保留原文件夹中的收藏", "Keep a copy in the original folder"), IsChecked = from == null };
            if (membership.Length > 0)
            {
                form.Children.Add(Text(L("已收藏到 ", "Saved to ") + string.Join("、", membership)));
                form.Children.Add(copy);
            }
            if (!await Ask(from == null ? L("收藏到文件夹", "Add to folder") : L("移动或复制收藏", "Move or copy favorites"), form, L("保存", "Save"), token)) return;
            string folder = create.Text.Trim();
            if (folder.Length == 0) folder = (string)folders.SelectedItem;
            else if (!state.Folders.Contains(folder)) await shelf.Collection(new { op = "folder", folder }, token);
            await shelf.Collection(new { op = "favorite", folder, book, chapters, updateTime, from = from ?? membership.FirstOrDefault(),
                copy = copy.IsChecked == true }, token);
            if (book.Local && library.Books.Contains(book.Id) && !library.Favorites.Contains(book.Id)) library.Toggle(book.Id);
            if (InCollection)
            {
                if (selectedFolder.Length > 0) selectedFolder = folder;
                Show(here);
            }
            Inform(L($"已收藏到「{folder}」。", $"Saved to {folder}."));
        }
        catch (Exception e) { if (!token.IsCancellationRequested) Warn(SourceMessage(e)); }
    }

    private sealed partial class SourcePane
    {
        private async Task ShowCollection(StackPanel body, ShelfState sources, CancellationToken active)
        {
            await owner.lastRead;
            active.ThrowIfCancellationRequested();
            switch (owner.here.Section)
            {
                case Section.Favorites:
                    Favorites(body, sources, await shelf.SyncLocal(owner.library, active));
                    break;
                case Section.Updates:
                    Updates(body, sources, await shelf.Collection(new { op = "library" }, active));
                    break;
                case Section.Downloads:
                    await Downloads(body, sources, active);
                    break;
                case Section.Pictures:
                    Pictures(body, sources, await shelf.Collection(new { op = "library" }, active), active);
                    break;
            }
            owner.RestoreOnline();
        }

        private async Task Apply(object request)
        {
            await shelf.Collection(request, token);
            await Redraw();
        }

        private void AddBookActions(StackPanel body, OnlineDetails detail)
        {
            var tools = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
            tools.Children.Add(owner.ActionButton(L("收藏到文件夹", "Add to folder"), "\uE734",
                () => owner.ChooseFolder(detail.Book, detail.Chapters, updateTime: detail.UpdateTime), "online.favorite"));
            if (detail.Remote) tools.Children.Add(Command(L("网络收藏", "Remote favorites"), "online.remote", () => RemoteDialog(detail.Book)));
            if (detail.Archives || detail.Chapters.Length != 0)
                tools.Children.Add(Command(L("下载", "Download"), "online.download", () => ChooseChapters(detail)));
            Arrange(tools, 160, 3);
            body.Children.Add(tools);
        }

        private void OpenSaved(OnlineBook book, string focus, bool reading, bool offline = false,
                               OnlineChapter? chapter = null, uint? page = null)
        {
            if (book.Local)
            {
                if (!owner.library.Books.Contains(book.Id))
                {
                    Report(L("未找到该书的本地副本，请先导入对应的漫画。", "This book is missing. Import the original comic first."));
                    return;
                }
                owner.Navigate(new(owner.here.Section, Book: book.Id, Reading: reading), focus);
                return;
            }
            owner.Navigate(new(owner.here.Section, Reading: reading, Online: new(book, offline),
                Chapter: chapter, GoToPage: page), focus);
        }

        private static string SourceName(ShelfState sources, OnlineBook book) => book.Local ? L("本地漫画", "Local comics") :
            sources.Items.FirstOrDefault(i => i.Key == book.Key)?.Name ?? book.Key + L("（已移除）", " (removed)");

        private Button BookCard(OnlineBook book, string subtitle, string id, Action open, UIElement? artwork = null)
        {
            var panel = new Grid { ColumnSpacing = 12 };
            panel.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            panel.ColumnDefinitions.Add(new ColumnDefinition());
            panel.Children.Add(artwork ?? (book.Local ? LocalArtwork(book.Id, null, 64, token) :
                Artwork(book.Key, book.Cover, 64, token)));
            var caption = new StackPanel { Spacing = 4, VerticalAlignment = VerticalAlignment.Center };
            caption.Children.Add(Text(book.Title, "BodyStrongTextBlockStyle"));
            caption.Children.Add(Text(subtitle, "CaptionTextBlockStyle"));
            Grid.SetColumn(caption, 1);
            panel.Children.Add(caption);
            return owner.ButtonFor(panel, L($"打开 {book.Title}，{subtitle}", $"Open {book.Title}, {subtitle}"), open, id, "ShelfCard");
        }
    }
}
