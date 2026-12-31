using Microsoft.UI.Xaml;

namespace ReVenera;

public partial class App : Application
{
    private Window? window;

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
            if (Environment.GetCommandLineArgs().Contains("--probe"))
            {
                window = new Window();
                Review.Probe(window);
                return;
            }
            Review.Log("Creating reader window");
            directory = Review.Temp;
        }
#endif
        try
        {
            window = new ReaderWindow(new Library(directory));
            window.Activate();
#if DEBUG
            if (Review.Enabled) Review.Log("Window activated");
#endif
        }
        catch (Exception failure)
        {
            System.Diagnostics.Debug.WriteLine(failure.GetType().Name);
#if DEBUG
            if (Review.Enabled) Review.Fail(failure);
#endif
            window = new Window
            {
                Title = "ReVenera",
                Content = new Microsoft.UI.Xaml.Controls.TextBlock
                {
                    Text = "无法打开本地书库。请检查应用数据目录的读写权限，或重新安装完整的应用。原文件已保留。",
                    TextWrapping = TextWrapping.Wrap, Margin = new Thickness(32)
                }
            };
            window.Activate();
        }
    }
}
