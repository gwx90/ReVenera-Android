using Microsoft.Win32.SafeHandles;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization.Metadata;
using System.Text.Encodings.Web;

namespace ReVenera;

internal sealed record SourceItem(
    string Key, string Name, string Version, string Url, bool Enabled, bool Granted, bool Logged,
    bool Login, string[] Cookies, string Website, string Register, string[] Ranking, bool Search,
    string Builtin, string[] Origins, string ScriptDigest = "", bool Direct = false, string? SessionId = null,
    bool TagSuggestions = false)
{
    internal bool CanFind => Search || Direct;
    internal bool HasAccount => Login || Cookies.Length != 0 || Website.Length != 0;
    internal string AccountStatus => !Enabled ? "已停用" : Logged ? "已登录" : HasAccount ? "未登录" : "无需登录";
}
internal sealed record ShelfState(bool External, bool Persistent, string Selected, SourceItem[] Items);
internal sealed record CatalogEntry(string Name, string Key, string Version, string Url);
internal sealed record InstallPreview(string Ticket, string Key, string Name, string Version,
                                      string[] Origins, bool Update);
internal sealed record SourceScript(string Script);
internal sealed record AvailableUpdates(CatalogEntry[] Items, string[] Failed);
internal sealed record SettingOption(string Value, string Text);
internal sealed record SourceSetting(string Key, string Title, string Type, string Value,
                                     SettingOption[] Options, string ButtonText);
internal sealed record SourceBook(string Id, string Title);
internal sealed record SourceRanking(SourceBook[] Comics);

internal sealed class SourceFailure(string code) : Exception(code switch
{
    "no_source" => "尚未选择漫画源。请添加或选择一个来源。",
    "disabled" => "来源已停用。启用后即可使用。",
    "login_required" => "此来源要求登录。登录后会自动重试。",
    "login_expired" => "登录已过期。重新登录后会自动重试。",
    "login_failed" => "登录失败，请核对账号或重新验证。",
    "denied" => "排行榜尚未获得此来源的读取权限。",
    "no_ranking" => "此来源没有对应的排行榜，请切换来源。",
    "missing_channel" => "推荐栏目已失效，请在模块设置中重新选择。",
    "offline" => "无法连接来源，请检查网络或服务器地址后重试。",
    "timeout" => "连接超时，请稍后重试。",
    "busy" => "来源正忙，请稍后重试。",
    "cancelled" => "已取消。",
    "unsupported" => "此版本不支持这项来源功能。",
    "storage" => "无法访问漫画源数据，请检查存储空间和权限。",
    "limit" => "内容超出允许的大小或数量限制。",
    "conflict" => "同名文件夹已存在且未关联此网络收藏。请改用其他名称。",
    "duplicate" => "这个名称已存在，请换一个名称。",
    "missing_folder" => "这个文件夹已不存在，请刷新后重试。",
    "missing_page" => "本机页面丢失或损坏，请重新下载。",
    "not_downloaded" => "此章节尚未下载完成。",
    "no_space" => "存储空间不足，请释放空间后重试。",
    "older_version" => "不能安装比当前版本更旧的脚本。",
    "wrong_source" => "更新返回了其他来源的脚本，已停止安装。",
    "stale" => "来源信息已变化，请重新确认。",
    "invalid_origin" => "来源地址未获允许，请核对 HTTPS 站点。",
    "invalid_arguments" => "输入无效，请核对后重试。",
    "invalid_source" => "无法识别来源，请检查脚本或目录。",
    "web" => "无法完成网页登录，请检查站点和 Microsoft Edge WebView2 运行时，或改用其他登录方式。",
    _ => "来源未能返回有效结果，请重试或检查更新。"
})
{
    internal string Code => code;
}

internal sealed partial class SourceShelf : SafeHandleZeroOrMinusOneIsInvalid
{
    private const DllImportSearchPath Search = DllImportSearchPath.AssemblyDirectory | DllImportSearchPath.System32;

    [LibraryImport("revenera_windows", EntryPoint = "rv_sources_open_v1"), DefaultDllImportSearchPaths(Search)]
    private static unsafe partial nint Open(byte* directory, nuint length, int external, byte* key);

    [LibraryImport("revenera_windows", EntryPoint = "rv_sources_close_v1"), DefaultDllImportSearchPaths(Search)]
    private static partial void CloseShelf(nint shelf);

    [LibraryImport("revenera_windows", EntryPoint = "rv_sources_perform_v1"), DefaultDllImportSearchPaths(Search)]
    private static unsafe partial int Perform(SourceShelf shelf, byte* request, nuint length, out nint data);

    [LibraryImport("revenera_windows", EntryPoint = "rv_sources_cancel_v1"), DefaultDllImportSearchPaths(Search)]
    private static unsafe partial void Cancel(SourceShelf shelf, byte* key, nuint length);

    [LibraryImport("revenera_windows", EntryPoint = "rv_free_comic_v1"), DefaultDllImportSearchPaths(Search)]
    private static partial void Free(nint data, int length);

    internal unsafe SourceShelf(string directory, bool external, byte[] vaultKey) : base(true)
    {
        if (vaultKey.Length is not (0 or 32)) throw new ArgumentException(nameof(vaultKey));
        var resolver = new DefaultJsonTypeInfoResolver();
        resolver.Modifiers.Add(WithLanguage);
        requestOptions = new(JsonSerializerDefaults.Web)
        {
            Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
            TypeInfoResolver = resolver
        };
        var path = Encoding.UTF8.GetBytes(directory);
        fixed (byte* name = path, key = vaultKey)
            SetHandle(Open(name, (nuint)path.Length, external ? 1 : 0, key));
        if (IsInvalid) throw new SourceFailure("storage");
    }

    protected override bool ReleaseHandle()
    {
        CloseShelf(handle);
        return true;
    }

    private unsafe void Interrupt(string key)
    {
        var bytes = Encoding.UTF8.GetBytes(key);
        fixed (byte* value = bytes) Cancel(this, value, (nuint)bytes.Length);
    }

    // Local JSON over a pinned buffer only. Escaping every CJK code unit can
    // push a valid UTF-8 script beyond the transport limit.
    private readonly JsonSerializerOptions requestOptions;
    // Headless clients omit uiLanguage and use the core's default locale.
    internal volatile string? UiLanguage = null;

    // Apply the window's language to command envelopes only. Source options,
    // backup contents and the independent search language filter are untouched.
    private void WithLanguage(JsonTypeInfo type)
    {
        if (!type.Properties.Any(p => p.Name == "op") || type.Properties.Any(p => p.Name == "uiLanguage")) return;
        var language = type.CreateJsonPropertyInfo(typeof(string), "uiLanguage");
        language.Get = _ => UiLanguage;
        language.ShouldSerialize = (_, value) => value != null;
        type.Properties.Add(language);
    }

    private sealed record Response<T>(bool Ok, T? Data, string? Error);

    internal unsafe T Request<T>(object request, CancellationToken token = default, string? key = "") where T : class
    {
        token.ThrowIfCancellationRequested();
        var json = JsonSerializer.SerializeToUtf8Bytes(request, requestOptions);
        try
        {
            using var registration = key == null ? default : token.Register(() => Interrupt(key));
            token.ThrowIfCancellationRequested();
            fixed (byte* input = json)
            {
                int length = Perform(this, input, (nuint)json.Length, out var output);
                if (length <= 0 || output == 0) throw new SourceFailure("source_error");
                try
                {
                    token.ThrowIfCancellationRequested();
                    var data = new ReadOnlySpan<byte>((void*)output, length);
                    var result = JsonSerializer.Deserialize<Response<T>>(data, JsonSerializerOptions.Web);
                    return result is { Ok: true, Data: not null } ? result.Data :
                        throw new SourceFailure(result?.Error ?? "source_error");
                }
                finally { Free(output, length); }
            }
        }
        finally { CryptographicOperations.ZeroMemory(json); }
    }

    internal Task<T> Run<T>(object request, CancellationToken token, string? key = "") where T : class =>
        Task.Run(() => Request<T>(request, token, key), token);
}
