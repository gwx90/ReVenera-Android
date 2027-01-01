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

    private async void Confirm(string? book = null, bool remove = false, bool select = false)
    {
        if (picking) return;
        picking = true;
        var token = change.Token;
        try
        {
            var body = new StackPanel { Spacing = 12 };
            if (book != null) body.Children.Add(Text(book, "BodyStrongTextBlockStyle"));
            body.Children.Add(Text(remove
                ? L("将删除应用内的漫画副本、收藏、图片书签和阅读记录。导入时选择的外部原件会保留。", "The local copy, favorites, saved pictures and history will be removed. The original file stays in place.")
                : L("将清除阅读历史、阅读次数和进度。漫画副本、外部原件和收藏都会保留。", "Clear history, read counts and progress. Copies, originals and favorites will be kept.")));
            var dialog = new ContentDialog
            {
                XamlRoot = nav.XamlRoot, RequestedTheme = nav.RequestedTheme,
                Title = remove ? L("从书库移除漫画？", "Remove comic from library?") : book != null ? L("清除阅读记录？", "Clear reading history?") :
                    select ? L("选择要清除的阅读记录", "Select history to clear") : L("清空全部阅读记录？", "Clear all reading history?"),
                Content = body, DefaultButton = ContentDialogButton.Close,
                PrimaryButtonText = remove ? L("删除副本", "Delete copy") : L("清除记录", "Clear history"), CloseButtonText = L("取消", "Cancel")
            };
            ListView? choice = null;
            if (select)
            {
                choice = Identify(new ListView
                {
                    ItemsSource = library.History.ToArray(), SelectionMode = ListViewSelectionMode.Multiple,
                    MaxHeight = 320
                }, "history.selection", L("要清除的阅读记录", "History to clear"));
                dialog.IsPrimaryButtonEnabled = false;
                choice.SelectionChanged += (_, _) => dialog.IsPrimaryButtonEnabled = choice.SelectedItems.Count > 0;
                body.Children.Add(choice);
            }
            if (await Present(dialog) != ContentDialogResult.Primary || token.IsCancellationRequested) return;
            if (remove && book != null) { library.Remove(book); SyncStars(); }
            else if (choice != null) library.ClearProgress(choice.SelectedItems.Cast<string>().ToArray());
            else library.ClearProgress(book != null ? [book] : library.State.History);
            if (remove && here.Book == book && trail.Count > 0) Back();
            else Show(here);
        }
        catch (Exception e) { if (!token.IsCancellationRequested) Warn(e.Message); }
        finally { picking = false; }
    }

    private void History()
    {
        if (library.History.Any()) page.Children.Add(Row(
            ActionButton(L("选择记录", "Select entries"), "\uE762", () => Confirm(select: true), "select.history"),
            ActionButton(L("清空历史", "Clear history"), "\uE74D", () => Confirm(), "clear.history")));
        Books(library.History, L("开始阅读后，可以从这里继续。", "Start reading and return here to continue."));
    }
}
