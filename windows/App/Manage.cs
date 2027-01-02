using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private async void Pick()
    {
        if (picking) return;
        picking = true;
        var token = change.Token;
        try
        {
            var picker = new FileOpenPicker();
            foreach (var extension in Library.Extensions) picker.FileTypeFilter.Add(extension);
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var files = await picker.PickMultipleFilesAsync();
            token.ThrowIfCancellationRequested();
            if (files.Count == 0) return;
            if (files.Count == 1)
            {
                await Import(files[0].Path);
                return;
            }

            var errors = new List<string>();
            foreach (var file in files)
            {
                token.ThrowIfCancellationRequested();
                try { await library.ImportAsync(file.Path, PdfSource.Valid, token); }
                catch (Exception e) when (e is not OperationCanceledException)
                {
                    errors.Add(file.Name + " · " + ImportMessage(e));
                }
            }
            token.ThrowIfCancellationRequested();
            SyncStars();
            if (here == new Location(Section.Local)) Show(here);
            else Select(Section.Local);
            if (errors.Count > 0) Warn(L($"已导入 {files.Count - errors.Count} 本，{errors.Count} 本未导入。\n", $"Imported {files.Count - errors.Count} comics. Failed to import {errors.Count}.\n")
                                       + string.Join("\n", errors.Take(3)));
        }
        catch (OperationCanceledException) { }
        catch (Exception e) { if (!token.IsCancellationRequested) Warn(ImportMessage(e)); }
        finally { picking = false; }
    }

    private Button FolderButton()
    {
        var button = ActionButton(L("导入图片文件夹", "Import picture folder"), "\uE8B7", PickFolder, "folder");
        ToolTipService.SetToolTip(button, L("将文件夹导入为一本漫画，按子目录分章，保留原文件。", "Import as a comic with one chapter per subfolder. Originals will be kept."));
        return button;
    }

    private async void PickFolder()
    {
        if (picking) return;
        picking = true;
        var token = change.Token;
        try
        {
            var picker = new FolderPicker { FileTypeFilter = { "*" }, SuggestedStartLocation = PickerLocationId.PicturesLibrary };
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var folder = await picker.PickSingleFolderAsync();
            if (folder == null || token.IsCancellationRequested) return;
            var dialog = new ContentDialog
            {
                XamlRoot = nav.XamlRoot, RequestedTheme = nav.RequestedTheme, Title = L("导入图片文件夹？", "Import picture folder?"),
                Content = Text(L($"将「{folder.DisplayName}」中的图片导入为一本 CBZ 漫画，按子目录分章。原文件会保留。", $"Import images in {folder.DisplayName} as a CBZ with one chapter per subfolder. Originals will be kept.")),
                PrimaryButtonText = L("导入", "Import"), CloseButtonText = L("取消", "Cancel"), DefaultButton = ContentDialogButton.Close
            };
            if (await Present(dialog) != ContentDialogResult.Primary || token.IsCancellationRequested) return;
            string book = await library.ImportFolderAsync(folder.Path, token);
            token.ThrowIfCancellationRequested();
            OpenImport(book);
        }
        catch (OperationCanceledException) { }
        catch (Exception e) { if (!token.IsCancellationRequested) Warn(ImportMessage(e)); }
        finally { picking = false; }
    }

    private static string ImportMessage(Exception e) => e is InvalidDataException or IOException
        ? e.Message : L("无法读取文件，请确认访问权限或重新选择。", "Cannot read this file. Check permissions or choose a different file.");

    private async Task Import(string path)
    {
        var token = change.Token;
        string book = await library.ImportAsync(path, PdfSource.Valid, token);
        token.ThrowIfCancellationRequested();
        OpenImport(book);
    }

    private void OpenImport(string book)
    {
        SyncStars();
        Navigate(new(Section.Local, Book: book));
        Navigate(here with { Reading = true }, "read");
    }

    private async void Rename(string book)
    {
        if (picking) return;
        picking = true;
        var token = change.Token;
        try
        {
            var input = Identify(new TextBox
            {
                Header = L("显示书名，文件名保持不变", "Display title only. Filename stays the same."), Text = library.Title(book), MaxLength = 120
            }, "rename.title", L("显示书名", "Display title"));
            var dialog = new ContentDialog
            {
                XamlRoot = nav.XamlRoot, RequestedTheme = nav.RequestedTheme, Title = L("编辑书名", "Edit title"),
                Content = input, DefaultButton = ContentDialogButton.Primary,
                PrimaryButtonText = L("保存", "Save"), CloseButtonText = L("取消", "Cancel")
            };
            input.TextChanged += (_, _) => dialog.IsPrimaryButtonEnabled = !string.IsNullOrWhiteSpace(input.Text);
            if (await Present(dialog) != ContentDialogResult.Primary || token.IsCancellationRequested) return;
            library.Rename(book, input.Text);
            Show(here);
        }
        catch (Exception e) { if (!token.IsCancellationRequested) Warn(e.Message); }
        finally { picking = false; }
    }

    private async void Confirm(string? book = null, bool remove = false, HistoryEntry[]? select = null,
                               HistoryEntry? entry = null, CollectionState? collection = null)
    {
        if (picking) return;
        picking = true;
        var token = change.Token;
        try
        {
            var body = new StackPanel { Spacing = 12 };
            if (book != null) body.Children.Add(Text(book, "BodyStrongTextBlockStyle"));
            if (entry != null) body.Children.Add(Text(HistoryName(entry), "BodyStrongTextBlockStyle"));
            body.Children.Add(Text(remove
                ? L("将删除应用内的漫画副本、收藏、图片书签和阅读记录。导入时选择的外部原件会保留。", "The local copy, favorites, saved pictures and history will be removed. The original file stays in place.")
                : L("将清除阅读历史、阅读次数和进度。漫画副本、外部原件和收藏都会保留。", "Clear history, read counts and progress. Copies, originals and favorites will be kept.")));
            var dialog = new ContentDialog
            {
                XamlRoot = nav.XamlRoot, RequestedTheme = nav.RequestedTheme,
                Title = remove ? L("从书库移除漫画？", "Remove comic from library?") : book != null || entry != null ? L("清除阅读记录？", "Clear reading history?") :
                    select != null ? L("选择要清除的阅读记录", "Select history to clear") : L("清空全部阅读记录？", "Clear all reading history?"),
                Content = body, DefaultButton = ContentDialogButton.Close,
                PrimaryButtonText = remove ? L("删除副本", "Delete copy") : L("清除记录", "Clear history"), CloseButtonText = L("取消", "Cancel")
            };
            ListView? choice = null;
            if (select != null)
            {
                var items = select.Select(item => new ListViewItem { Content = Text(HistoryName(item)), Tag = item }).ToArray();
                choice = Identify(new ListView
                {
                    ItemsSource = items,
                    SelectionMode = ListViewSelectionMode.Multiple,
                    MaxHeight = 320
                }, "history.selection", L("要清除的阅读记录", "History to clear"));
                dialog.IsPrimaryButtonEnabled = false;
                choice.SelectionChanged += (_, _) => dialog.IsPrimaryButtonEnabled = choice.SelectedItems.Count > 0;
                if (collection != null || select.All(item => item.Local != null))
                {
                    body.Children.Add(ActionButton(L("选中未收藏的作品", "Select comics outside Favorites"), "\uE762", () =>
                    {
                        var favorites = library.Favorites.ToHashSet();
                        if (collection != null) favorites.UnionWith(collection.Favorites.Select(f => Library.ReaderKey(f.Book)));
                        choice.SelectedItems.Clear();
                        foreach (var item in items)
                            if (!favorites.Contains(((HistoryEntry)item.Tag).Key)) choice.SelectedItems.Add(item);
                    }, "history.unstarred"));
                }
                body.Children.Add(choice);
            }
            if (await Present(dialog) != ContentDialogResult.Primary || token.IsCancellationRequested) return;
            if (remove && book != null) { library.Remove(book); SyncStars(); }
            else if (choice != null) library.ClearHistory(choice.SelectedItems.Cast<ListViewItem>().Select(i => (HistoryEntry)i.Tag));
            else if (book != null) library.ClearProgress([book]);
            else library.ClearHistory(entry == null ? null : [entry]);
            if (remove && here.Book == book && trail.Count > 0) Back();
            else Show(here);
        }
        catch (Exception e) { if (!token.IsCancellationRequested) Warn(e.Message); }
        finally { picking = false; }
    }

    private string HistoryName(HistoryEntry entry) => entry.Local is { } local ? library.Title(local) :
        entry.Book is { } book ? $"{book.Title} · {book.Key}" :
        L("待匹配的在线漫画", "Unmatched online comic") + " · " + entry.Key[..Math.Min(entry.Key.Length, 8)];

    private async void History(bool home = false)
    {
        var token = change.Token;
        var panel = new StackPanel { Spacing = 12 };
        page.Children.Add(panel);
        CollectionState? collection = null;
        if (library.State.OnlineMarks.Length != 0)
        {
            try { collection = await (await OpenShelf()).Collection(new { op = "library" }, token); }
            catch (Exception error) { if (!token.IsCancellationRequested) Warn(SourceMessage(error)); }
            if (token.IsCancellationRequested) return;
        }
        HistoryEntry[] entries;
        try { entries = library.Recent(collection); }
        catch (Exception error) { Warn(error.Message); return; }
        if (entries.Length == 0)
        {
            if (!home) panel.Children.Add(Text(L("开始阅读后，可以从这里继续。", "Start reading and return here to continue.")));
            return;
        }
        if (home) panel.Children.Add(Heading(L("继续阅读", "Continue reading"), true));
        else panel.Children.Add(Row(
            ActionButton(L("选择记录", "Select entries"), "\uE762", () => Confirm(select: entries, collection: collection), "select.history"),
            ActionButton(L("清空历史", "Clear history"), "\uE74D", () => Confirm(), "clear.history")));
        var grid = new Grid { ColumnSpacing = 12, RowSpacing = 12 };
        foreach (var entry in home ? entries.Take(1) : entries)
            grid.Children.Add(entry.Local is { } book ? BookButton(book, resume: home) : OnlineHistoryButton(entry, home));
        Arrange(grid, 272, home ? 1 : 3);
        panel.Children.Add(grid);
    }

    private Button OnlineHistoryButton(HistoryEntry entry, bool home)
    {
        string id = home ? "resume" : "history." + entry.Key;
        string title = HistoryName(entry);
        var number = Reading.Number(entry.Position!.Page);
        var label = L($"第 {number} 页", $"Page {number}");
        string action = entry.Book == null
            ? L("搜索并打开作品详情以匹配记录", "Find the comic and open its details to match")
            : entry.Offline ? L("离线阅读", "Read offline") : L("继续阅读", "Continue reading");
        var info = new StackPanel { Spacing = 6, Children =
        {
            Text(title, home ? "SubtitleTextBlockStyle" : "BodyStrongTextBlockStyle"),
            Text(label), Text(action, "CaptionTextBlockStyle")
        } };
        var content = new Grid { ColumnSpacing = 16 };
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        content.ColumnDefinitions.Add(new ColumnDefinition());
        content.Children.Add(new FontIcon { Glyph = entry.Offline ? "\uE896" : "\uE8F1", FontSize = home ? 40 : 28 });
        Grid.SetColumn(info, 1);
        content.Children.Add(info);
        var token = change.Token;
        void Open(bool read)
        {
            if (token.IsCancellationRequested) return;
            if (entry.Book == null) Select(Section.Search);
            else Navigate(new(here.Section, Reading: read, Online: new(entry.Book, read && entry.Offline)), id);
        }
        var button = ButtonFor(content, $"{action} · {title} · {label}", () => Open(true), id, "ShelfCard");
        var menu = new MenuFlyout();
        if (entry.Book != null)
        {
            var details = new MenuFlyoutItem { Text = L("详情", "Details"), Icon = Icon("\uE8F1") };
            details.Click += (_, _) => Open(false);
            menu.Items.Add(details);
        }
        var clear = new MenuFlyoutItem { Text = L("清除阅读记录", "Clear reading history"), Icon = Icon("\uE74D") };
        clear.Click += (_, _) => { if (!token.IsCancellationRequested) Confirm(entry: entry); };
        menu.Items.Add(clear);
        button.ContextFlyout = menu;
        return button;
    }
}
