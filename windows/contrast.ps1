# Only the disposable Windows CI machine may switch the system theme. Launch a
# fresh reader under that theme and restore it after the XAML dispatcher exits.
$ErrorActionPreference = 'Stop'
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or $env:GITHUB_ACTIONS -ne 'true') {
    throw 'Contrast verification needs an isolated GitHub-hosted machine.'
}
Set-Location $PSScriptRoot
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class ReviewTheme {
    [StructLayout(LayoutKind.Sequential)]
    struct State {
        public uint Size, Flags;
        public IntPtr Scheme;
    }
    [DllImport("user32.dll", EntryPoint="SystemParametersInfoW", SetLastError=true)]
    private static extern bool Contrast(uint action, uint length, ref State state, uint notify);

    public static uint Read() {
        var state = new State { Size = (uint)Marshal.SizeOf<State>() };
        if (!Contrast(0x42, state.Size, ref state, 0)) throw new System.ComponentModel.Win32Exception();
        return state.Flags;
    }

    public static void Apply(uint flags) {
        var state = new State { Size = (uint)Marshal.SizeOf<State>(), Flags = flags };
        if (!Contrast(0x43, state.Size, ref state, 2)) throw new System.ComponentModel.Win32Exception();
    }
}
'@
$before = [ReviewTheme]::Read()
try {
    [ReviewTheme]::Apply($before -bor 1)
    $env:REVENERA_REVIEW = Join-Path $PWD 'out\Review'
    $target = Join-Path $PWD 'out\Debug'
    $process = Start-Process "$target\ReVenera.exe" -WorkingDirectory $target -ArgumentList @('--review','--contrast') -PassThru
    if (!$process.WaitForExit(45000)) {
        $process.Kill()
        throw 'Contrast review timed out'
    }
    $tail = Get-Content out\Review\Review.txt -Tail 8
    $tail
    if ($process.ExitCode -ne 0 -or $tail -notcontains 'PASS high contrast') {
        throw "Contrast review failed ($($process.ExitCode))"
    }
} finally {
    [ReviewTheme]::Apply($before)
    if (([ReviewTheme]::Read() -band 1) -ne ($before -band 1)) { throw 'Contrast state not restored' }
}
