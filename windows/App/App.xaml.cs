using Microsoft.UI.Xaml;

namespace ReVenera;

public partial class App : Application
{
    private Window? window;
    private FileStream? ownership;

    public App()
    {
#if DEBUG
        if (Review.Enabled)
        {
            Review.Log("Starting WinUI");
            DebugSettings.IsXamlResourceReferenceTracingEnabled = true;
            DebugSettings.XamlResourceReferenceFailed += (_, e) => Review.Log(e.Message);
            DebugSettings.BindingFailed += (_, e) => Review.Log(e.Message);
            AppDomain.CurrentDomain.UnhandledException += (_, e) => Review.Log(e.ExceptionObject.ToString()!);
            UnhandledException += (_, e) => Review.Fail(e.Exception);
        }
#endif
        InitializeComponent();
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        string directory = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                                       "ReVenera", "Reader");
#if DEBUG
        if (Review.Enabled)
        {
            Review.Log("Creating reader window");
            directory = Review.Temp;
        }
#endif
        try
        {
            Directory.CreateDirectory(directory);
            ownership = new FileStream(Path.Combine(directory, ".reader"), FileMode.OpenOrCreate,
                FileAccess.ReadWrite, FileShare.None);
            window = new ReaderWindow(new Library(directory, PdfSource.PageCount));
            window.Closed += (_, _) => ownership.Dispose();
            window.Activate();
#if DEBUG
            if (Review.Enabled) Review.Log("Window activated");
#endif
        }
        catch (Exception failure)
        {
            ownership?.Dispose();
            System.Diagnostics.Debug.WriteLine(failure.GetType().Name);
#if DEBUG
            if (Review.Enabled) Review.Fail(failure);
#endif
            window = new Window
            {
                Title = "ReVenera",
                Content = new Microsoft.UI.Xaml.Controls.TextBlock
                {
                    Text = "无法打开本地书库。请先关闭其他 ReVenera 窗口，再检查应用数据目录的读写权限。原文件已保留。",
                    TextWrapping = TextWrapping.Wrap, Margin = new Thickness(32)
                }
            };
            window.Activate();
        }
    }
}
