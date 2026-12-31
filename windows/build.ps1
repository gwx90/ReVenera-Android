param([ValidateSet("x64", "ARM64")][string]$Platform = "x64", [switch]$Review)
$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $true
Set-Location $PSScriptRoot
if ([Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString() -ne $Platform) {
    throw "Use a native $Platform host for this review."
}
$rid = "win-" + $Platform.ToLowerInvariant()
$report = Join-Path $PWD "out\Review"
New-Item -ItemType Directory -Force $report | Out-Null
$env:DOTNET_CLI_TELEMETRY_OPTOUT = "1"
# The repository's 256x256 PNG is a valid ICO payload. Preserve its original bytes.
python -c "import pathlib,struct; data=pathlib.Path('../docs/images/logo.png').read_bytes(); pathlib.Path('out/ReVenera.ico').write_bytes(struct.pack('<HHHBBBBHHII',0,1,1,0,0,0,0,1,32,len(data),22)+data)"
rustc -vV
dotnet --version
cargo test --locked --manifest-path native/Cargo.toml
cargo build --locked --release --manifest-path native/Cargo.toml
python -B ../apple/prepare_samples.py
dotnet run --project Checks -c Release -- ../apple/build/HomeSamples out/Review/results.json
python -B ../protocol/home/v1/acceptance.py --check out/Review/results.json

function Publish-Reader([string]$Configuration) {
    $target = "out\$Configuration"
    dotnet publish App/ReVenera.csproj -c $Configuration -r $rid -p:Platform=$Platform --self-contained true -o $target
    foreach ($file in "ReVenera.exe", "ReVenera.pri", "App.xbf", "revenera_windows.dll", "coreclr.dll", "Microsoft.ui.xaml.dll") {
        if (!(Test-Path "$target\$file")) { throw "Missing $file" }
    }
}

if ($Review) {
    Publish-Reader "Debug"
    $env:REVENERA_REVIEW = $report
    Remove-Item "$report\Review.txt" -ErrorAction SilentlyContinue
    $started = Get-Date
    $process = Start-Process "$PWD\out\Debug\ReVenera.exe" -WorkingDirectory "$PWD\out\Debug" -ArgumentList "--review" -PassThru
    if (!$process.WaitForExit(90000)) {
        $process.Kill()
        throw "Windows UI review timed out"
    }
    "WinUI process exit $($process.ExitCode)"
    $log = Get-Content "$report\Review.txt" -ErrorAction SilentlyContinue
    $log
    if ($process.ExitCode -ne 0 -or $log -notcontains "PASS Windows") {
        if ($env:GITHUB_ACTIONS -eq 'true') {
            $probe = Start-Process "$PWD\out\Debug\ReVenera.exe" -WorkingDirectory "$PWD\out\Debug" -ArgumentList @("--review","--probe") -PassThru
            if (!$probe.WaitForExit(20000)) { $probe.Kill() }
            Get-Content "$report\Review.txt" -Tail 24
            Start-Sleep -Seconds 2
            Get-WinEvent -FilterHashtable @{LogName='Application';StartTime=$started} -MaxEvents 25 -ErrorAction SilentlyContinue |
                Where-Object Message -Match 'ReVenera.exe' | ForEach-Object { $_.Message }
        }
        throw "WinUI review failed ($($process.ExitCode))"
    }
}
Publish-Reader "Release"
$package = "out\ReVenera-$rid.zip"
tar.exe -a -cf $package -C out\Release .
Get-FileHash $package
