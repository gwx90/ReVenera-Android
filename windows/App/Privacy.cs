using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using System.Runtime.InteropServices;
using Windows.Security.Credentials.UI;
using WinRT.Interop;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    [LibraryImport("user32.dll")]
    private static partial int SetWindowDisplayAffinity(nint hwnd, uint affinity);

    private string LockMarker => Path.Combine(Path.GetDirectoryName(library.SourceRoot)!, "Hello.enabled");
    private bool useHello, covered, verifying, inactive, started;
    private bool Private => useHello || library.State.MaskWhenInactive;
    private readonly StackPanel veil = new() { Spacing = 16, VerticalAlignment = VerticalAlignment.Center,
        HorizontalAlignment = HorizontalAlignment.Center, MaxWidth = 360, Margin = new Thickness(24) };
    private readonly TextBlock lockStatus = new() { TextWrapping = TextWrapping.Wrap };
    private readonly Button unlock = new();
    private string? pendingNotification;

    // The native capture restriction supplements the opaque XAML curtain.
    // It is best effort on desktops that do not support display affinity.
    private void ProtectCaptures()
    {
        if (SetWindowDisplayAffinity(WindowNative.GetWindowHandle(this), Private ? 0x11u : 0u) == 0 && Private)
            Warn(L("本机无法排除屏幕捕获。切换窗口时仍会隐藏书库。", "Screen capture protection unavailable. The library will still be hidden when inactive."));
    }

    private Grid PrivateRoot()
    {
        // Do not silently disable a configured lock when reading it is denied.
        try { _ = File.GetAttributes(LockMarker); useHello = true; }
        catch (FileNotFoundException) { useHello = false; }
        var root = new Grid { Children = { nav, veil } };
        var heading = Heading("ReVenera");
        var action = L("使用 Windows Hello 解锁", "Unlock with Windows Hello");
        unlock.Content = action;
        Identify(unlock, "privacy.unlock", action);
        unlock.Click += async (_, _) =>
        {
            if (!await VerifyOwner() || inactive) return;
            Cover(false);
            StartIfReady();
            if (pendingNotification is { } identity)
            {
                pendingNotification = null;
                FollowNotification(identity);
            }
        };
        veil.Children.Add(heading);
        veil.Children.Add(lockStatus);
        veil.Children.Add(unlock);
        Cover(useHello);
        if (Private) ProtectCaptures();
        Activated += (_, args) =>
        {
            inactive = args.WindowActivationState == WindowActivationState.Deactivated;
            if (!Private || verifying) return;
            if (inactive) Cover(true);
            else if (!useHello) Cover(false);
            else if (covered) unlock.Focus(FocusState.Keyboard);
        };
        return root;
    }

    private ContentDialog? openDialog;

    private async Task<ContentDialogResult> Present(ContentDialog dialog)
    {
        if (covered || openDialog != null) return ContentDialogResult.None;
        openDialog = dialog;
        try
        {
            var result = await dialog.ShowAsync();
            return covered ? ContentDialogResult.None : result;
        }
        finally { openDialog = null; }
    }

    private void Cover(bool hide)
    {
        covered = hide;
        if (hide) currentReview?.Reset();
        if (hide && currentPassword != null) currentPassword.Password = "";
        if (hide && nav.XamlRoot != null)
        {
            openDialog?.Hide();
            foreach (var popup in VisualTreeHelper.GetOpenPopupsForXamlRoot(nav.XamlRoot))
            {
                // ContentDialog has an internal popup. Hide() owns its
                // deferrals. Closing that popup directly can strand the form.
                if (openDialog == null) popup.IsOpen = false;
            }
        }
        nav.Visibility = hide ? Visibility.Collapsed : Visibility.Visible;
        veil.Visibility = hide ? Visibility.Visible : Visibility.Collapsed;
        unlock.Visibility = useHello ? Visibility.Visible : Visibility.Collapsed;
        lockStatus.Text = useHello ? L("书库已锁定。", "Library locked.") : L("内容已隐藏。", "Content hidden.");
    }

    private async Task<bool> VerifyOwner()
    {
        if (verifying) return false;
        verifying = true;
        unlock.IsEnabled = false;
        var failure = L("验证未完成，请重试。", "Verification was not completed. Try again.");
        try
        {
            if (!OperatingSystem.IsWindowsVersionAtLeast(10, 0, 22000) ||
                await UserConsentVerifier.CheckAvailabilityAsync() != UserConsentVerifierAvailability.Available)
                failure = L("请在 Windows 11 系统设置中配置 Windows Hello 后重试。", "Set up Windows Hello in Windows 11 Settings and try again.");
            else if (await UserConsentVerifierInterop.RequestVerificationForWindowAsync(
                WindowNative.GetWindowHandle(this), L("验证身份以访问 ReVenera", "Verify to access ReVenera")) ==
                UserConsentVerificationResult.Verified && !lifetime.IsCancellationRequested) return true;
        }
        catch (Exception) { failure = L("Windows Hello 暂不可用。", "Windows Hello is unavailable."); }
        finally
        {
            verifying = false;
            unlock.IsEnabled = true;
            if (inactive && Private) Cover(true);
        }
        if (covered) lockStatus.Text = failure;
        else Warn(failure);
        return false;
    }

    private async void ToggleHello()
    {
        if (covered || picking || verifying || !await VerifyOwner() || inactive) return;
        try
        {
            if (useHello) File.Delete(LockMarker);
            else File.WriteAllText(LockMarker, "1");
            useHello = !useHello;
            ProtectCaptures();
            Show(here);
        }
        catch (Exception) { Warn(L("无法保存应用锁设置。", "Unable to save lock settings.")); }
    }
}
