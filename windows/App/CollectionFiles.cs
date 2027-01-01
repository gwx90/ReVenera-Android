using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Text;
using Windows.ApplicationModel.DataTransfer;
using Windows.Graphics.Imaging;
using Windows.Storage.Pickers;
using Windows.Storage.Streams;
using WinRT.Interop;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private DataTransferManager? sharing;
    private RandomAccessStreamReference? sharedPicture;

    private void StopSharing()
    {
        if (sharing != null) sharing.DataRequested -= ProvidePicture;
        sharedPicture = null;
    }

    private void ProvidePicture(DataTransferManager sender, DataRequestedEventArgs args)
    {
        if (sharedPicture == null) { args.Request.FailWithDisplayText("请在图片收藏中选择要分享的图片。"); return; }
        args.Request.Data.Properties.Title = "ReVenera 收藏图片";
        args.Request.Data.SetBitmap(sharedPicture);
        sharedPicture = null;
    }

    private async Task SharePicture(byte[] bytes, CancellationToken active)
    {
        var stream = new InMemoryRandomAccessStream();
        await stream.WriteAsync(bytes.AsBuffer());
        active.ThrowIfCancellationRequested();
        stream.Seek(0);
        var hwnd = WindowNative.GetWindowHandle(this);
        if (sharing == null)
        {
            sharing = DataTransferManagerInterop.GetForWindow(hwnd);
            sharing.DataRequested += ProvidePicture;
        }
        sharedPicture = RandomAccessStreamReference.CreateFromStream(stream);
        try { DataTransferManagerInterop.ShowShareUIForWindow(hwnd); }
        catch { sharedPicture = null; throw; }
    }

    private async Task<bool> SaveCopy(byte[] bytes, string name, string extension, string type, CancellationToken active)
    {
        if (picking) return false;
        picking = true;
        try
        {
            // Neither a source-provided title nor an image URL can become a path.
            var picker = new FileSavePicker { SuggestedFileName = name };
            picker.FileTypeChoices.Add(type, new[] { extension });
            picker.DefaultFileExtension = extension;
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var file = await picker.PickSaveFileAsync();
            if (file == null) return false;
            active.ThrowIfCancellationRequested();
            using var transaction = await file.OpenTransactedWriteAsync();
            transaction.Stream.Size = 0;
            await transaction.Stream.WriteAsync(bytes.AsBuffer());
            active.ThrowIfCancellationRequested();
            await transaction.CommitAsync();
            return true;
        }
        finally { picking = false; }
    }

    private async Task<byte[]> LocalPictureBytes(LocalPicture page, CancellationToken active)
    {
        var path = library.FileFor(page.Book);
        if (!Library.IsPdf(path)) return await Task.Run(() => Archive.Image(path, page.Key, active), active);
        var (image, index, _) = await PdfSource.Render(path, page.Page, 2048, active);
        if (index != page.Page) throw new SourceFailure("missing_page");
        using var stream = new InMemoryRandomAccessStream();
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, stream);
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied,
            (uint)image.PixelWidth, (uint)image.PixelHeight, 96, 96, image.PixelBuffer.ToArray());
        await encoder.FlushAsync();
        active.ThrowIfCancellationRequested();
        stream.Seek(0);
        using var reader = new DataReader(stream);
        await reader.LoadAsync(checked((uint)stream.Size));
        return reader.ReadBuffer((uint)stream.Size).ToArray();
    }

    private sealed partial class SourcePane
    {
        private Button More(string title, string id, params (string Label, Func<Task> Action)[] commands)
        {
            var menu = new MenuFlyout();
            foreach (var (label, action) in commands)
            {
                var item = new MenuFlyoutItem { Text = label };
                item.Click += (_, _) => Run(action, id);
                menu.Items.Add(item);
            }
            var button = owner.ActionButton(title, "\uE712", () => { }, id);
            button.Flyout = menu;
            return button;
        }

        private Button PictureFiles(string id, Func<Task<byte[]>> fetch) => More("保存和分享", id + ".file",
            ("保存图片…", async () =>
            {
                var bytes = await fetch();
                bool jpeg = bytes is [0xFF, 0xD8, ..];
                if (await owner.SaveCopy(bytes, "收藏图片", jpeg ? ".jpg" : ".png", jpeg ? "JPEG" : "PNG", token))
                    Report("已保存图片。", true);
            }),
            ("分享图片…", async () => await owner.SharePicture(await fetch(), token)));

        private async Task ImportFolder()
        {
            owner.picking = true;
            string content;
            try
            {
                var picker = new FileOpenPicker { FileTypeFilter = { ".json" } };
                InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(owner));
                var file = await picker.PickSingleFileAsync();
                if (file == null) return;
                await using var stream = await file.OpenStreamForReadAsync();
                if (stream.Length is < 1 or > 16 * 1024 * 1024) throw new SourceFailure("limit");
                byte[] bytes = new byte[stream.Length];
                await stream.ReadExactlyAsync(bytes, token);
                try { content = new UTF8Encoding(false, true).GetString(bytes).TrimStart('\uFEFF'); }
                catch (DecoderFallbackException) { throw new SourceFailure("invalid_arguments"); }
            }
            finally { owner.picking = false; }
            var result = await shelf.Collection(new { op = "importFolder", content }, token);
            owner.library.LinkLocalStars(result, []);
            owner.selectedFolder = result.Imported;
            owner.favoritesQuery = "";
            await Redraw();
            Report("已导入「" + result.Imported + "」。", true);
        }

        private async Task ExportFolder(string folder)
        {
            var result = await shelf.Browse<ExportedFolder>(new { op = "exportFolder", folder }, token);
            if (await owner.SaveCopy(Encoding.UTF8.GetBytes(result.Content), "收藏文件夹", ".json", "JSON", token))
                Report("已导出收藏文件夹。", true);
        }

        private async Task SyncFolder(SourceItem source, RemoteFolder remote)
        {
            var name = new TextBox { Header = "本地文件夹名称", MaxLength = 128, Text = source.Name + " · " + remote.Title };
            var limit = new NumberBox { Header = "最多同步的页数（可留空）", Minimum = 1, Maximum = 200,
                PlaceholderText = "所有页面", SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
            var panel = new StackPanel { Spacing = 12, Children =
            {
                Text("将网络收藏加入本地新文件夹或之前关联的文件夹。已有收藏会保留，服务器内容不变。"),
                name, limit
            } };
            if (!await Confirm("同步「" + remote.Title + "」到本机？", panel, "同步")) return;
            var request = new Dictionary<string, object>
            {
                ["op"] = "syncFolder", ["key"] = source.Key, ["folder"] = remote.Id, ["name"] = name.Text.Trim()
            };
            if (double.IsFinite(limit.Value)) request["limit"] = (int)limit.Value;
            var result = await shelf.Collection(request, token);
            owner.remoteKey = null;
            owner.selectedFolder = name.Text.Trim();
            owner.favoritesQuery = "";
            await Redraw();
            Report($"同步完成，新增 {result.Added} 部漫画。", true);
        }

        private async Task Transfer(string from, string[] folders, SavedBook[] books)
        {
            var targets = folders.Where(f => f != from).ToArray();
            if (targets.Length == 0) { Report("请先新建一个目标文件夹。"); return; }
            if (books.Length == 0) { Report("当前没有可选择的收藏。"); return; }
            var destination = new ComboBox { Header = "目标文件夹", ItemsSource = targets, SelectedIndex = 0,
                HorizontalAlignment = HorizontalAlignment.Stretch };
            var copy = new CheckBox { Content = "保留原文件夹中的收藏" };
            var selected = Identify(new ListView
            {
                SelectionMode = ListViewSelectionMode.Multiple, MaxHeight = Math.Clamp(owner.nav.ActualHeight - 372, 132, 360),
                ItemsSource = books.Select(f => f.Book.Title + " · " + f.Book.Key).ToArray()
            }, "saved.transfer.books", "选择收藏");
            var form = new StackPanel { Spacing = 8, Children = { destination, copy, selected } };
            var dialog = Dialog("移动或复制收藏", form, "保存");
            dialog.IsPrimaryButtonEnabled = false;
            selected.SelectionChanged += (_, _) => dialog.IsPrimaryButtonEnabled = selected.SelectedItems.Count > 0;
            if (!await Show(dialog)) return;
            var chosen = books.Where((_, i) => selected.SelectedRanges.Any(r => i >= r.FirstIndex && i <= r.LastIndex))
                .Select(f => new { f.Book.Key, f.Book.Id }).ToArray();
            var folder = targets[destination.SelectedIndex];
            await shelf.Collection(new { op = "transfer", from, folder, books = chosen, copy = copy.IsChecked == true }, token);
            owner.selectedFolder = folder;
            await Redraw();
            Report($"已将 {chosen.Length} 部漫画保存到「{folder}」。", true);
        }
    }
}
