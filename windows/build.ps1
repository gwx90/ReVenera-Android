param([ValidateSet("x64", "ARM64")][string]$Platform = "x64", [switch]$Review)
$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $true
Set-Location $PSScriptRoot
if ([Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString() -ne $Platform) {
    throw "Use a native $Platform host for this review."
}
$rid = "win-" + $Platform.ToLowerInvariant()
# The Windows ARM64 assembly in ring uses clang even with the Rust MSVC target.
if ($Platform -eq 'ARM64' -and !(Get-Command clang.exe -ErrorAction SilentlyContinue)) {
    $llvm = Join-Path $env:ProgramFiles 'LLVM\bin'
    if (!(Test-Path "$llvm\clang.exe")) { throw 'Install LLVM with clang on the ARM64 build machine.' }
    $env:PATH = "$llvm;$env:PATH"
}
$report = Join-Path $PWD "out\Review"
New-Item -ItemType Directory -Force $report | Out-Null
$env:DOTNET_CLI_TELEMETRY_OPTOUT = "1"
# The repository's 256x256 PNG is a valid ICO payload. Preserve its original bytes.
python -c "import pathlib,struct; data=pathlib.Path('../docs/images/logo.png').read_bytes(); pathlib.Path('out/ReVenera.ico').write_bytes(struct.pack('<HHHBBBBHHII',0,1,1,0,0,0,0,1,32,len(data),22)+data)"
rustc -vV
dotnet --version
cargo test --locked --manifest-path native/Cargo.toml
# Pass CRT linkage to the target only, leaving build scripts and proc macros alone.
$triple = if ($Platform -eq 'x64') { 'x86_64-pc-windows-msvc' } else { 'aarch64-pc-windows-msvc' }
$previous = $env:RUSTFLAGS
try {
    $env:RUSTFLAGS = "$previous -C target-feature=+crt-static".Trim()
    cargo build --locked --release --target $triple --manifest-path native/Cargo.toml
} finally {
    $env:RUSTFLAGS = $previous
}
Copy-Item "native\target\$triple\release\revenera_windows.dll" out\revenera_windows.dll -Force
$binary = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes("$PWD\out\revenera_windows.dll"))
if ($binary -match 'VCRUNTIME140(_1)?\.dll') { throw 'Rust DLL still needs the Visual C++ runtime' }
python -B ../apple/prepare_samples.py
dotnet run --project Checks -c Release -- ../apple/build/HomeSamples out/Review/results.json
python -B ../protocol/home/v1/acceptance.py --check out/Review/results.json

# Non-V8 PDFium with its bundled third-party notices. Only extract the
# pinned native runtime and license files for the selected architecture.
$expected = @{
    'win-x64' = '10b05c6add7e0cdc5d675321b794215356c3ec48bff410c673d62a83538b798b'
    'win-arm64' = '37347f9f655fcf70ffcd2c90c1c09a929d6749c46fb6d371363f1aa82eca0a42'
}
$archive = "out\pdfium-$rid-8244.tgz"
if (!(Test-Path $archive)) {
    Invoke-WebRequest "https://github.com/bblanchon/pdfium-binaries/releases/download/chromium%2F8244/pdfium-$rid.tgz" -OutFile $archive
}
if ((Get-FileHash $archive).Hash -ne $expected[$rid]) { throw 'Unexpected PDFium archive' }
New-Item -ItemType Directory -Force out\PDFium | Out-Null
tar.exe -xzf $archive -C out\PDFium bin/pdfium.dll LICENSE VERSION licenses

function Publish-Reader([string]$Configuration) {
    $target = "out\$Configuration"
    dotnet publish App/ReVenera.csproj -c $Configuration -r $rid -p:Platform=$Platform --self-contained true -o $target
    foreach ($file in "ReVenera.exe", "ReVenera.pri", "App.xbf", "revenera_windows.dll", "pdfium.dll",
                          "PDFium\LICENSE", "PDFium\licenses\pdfium.txt", "coreclr.dll", "Microsoft.ui.xaml.dll") {
        if (!(Test-Path "$target\$file")) { throw "Missing $file" }
    }
}

if ($Review) {
    Publish-Reader "Debug"
    $env:REVENERA_REVIEW = $report
    Remove-Item "$report\Review.txt" -ErrorAction SilentlyContinue
    $started = Get-Date
    $process = Start-Process "$PWD\out\Debug\ReVenera.exe" -WorkingDirectory "$PWD\out\Debug" -ArgumentList "--review" -PassThru
    if (!$process.WaitForExit(150000)) {
        $process.Kill()
        throw "Windows UI review timed out"
    }
    "WinUI process exit $($process.ExitCode)"
    $log = Get-Content "$report\Review.txt" -ErrorAction SilentlyContinue
    $log
    if ($process.ExitCode -ne 0 -or $log -notcontains "PASS Windows") {
        if ($env:GITHUB_ACTIONS -eq 'true') {
            Start-Sleep -Seconds 2
            Get-WinEvent -FilterHashtable @{LogName='Application';StartTime=$started} -MaxEvents 25 -ErrorAction SilentlyContinue |
                Where-Object Message -Match 'ReVenera.exe' | ForEach-Object { $_.Message }
        }
        throw "WinUI review failed ($($process.ExitCode))"
    }
}
Publish-Reader "Release"
if (Test-Path "out\Release\SourceFixtures") { throw "Debug source fixtures leaked into Release" }
$package = "out\ReVenera-$rid.zip"
tar.exe -a -cf $package -C out\Release .
Get-FileHash $package
