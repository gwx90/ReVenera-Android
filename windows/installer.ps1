# Build a per-user installer. Only the disposable GitHub-hosted job may run an install here.
param([ValidateSet("x64", "ARM64")][string]$Platform, [switch]$Review)
$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $true
Set-Location $PSScriptRoot
$compiler = Join-Path ([Environment]::GetFolderPath('ProgramFilesX86')) 'Inno Setup 6\ISCC.exe'
if (!(Test-Path $compiler)) {
    $compiler = (Get-Command ISCC.exe).Source
}
& $compiler /Qp "/DPlatform=$Platform" installer.iss
if (!$Review) { return }
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or $env:GITHUB_ACTIONS -ne 'true') {
    throw "Install verification needs an isolated GitHub-hosted Windows machine."
}
$install = Join-Path $env:RUNNER_TEMP 'Reader installation'
$books = Join-Path $env:LOCALAPPDATA 'ReVenera\Reader'
if ((Test-Path $books) -or (Test-Path $install)) { throw "Expected an empty user profile." }

$accept = $env:REVENERA_WINDOWS_ACCEPTANCE -eq '1'
if ($accept) {
    . "$PSScriptRoot\acceptance.ps1"
    Build-PreviousReader
}

function Install-ReaderFixture([string]$Version) {
    $options = @()
    if ($accept -and $Version -eq '0.0.9') { $options += '/DPrevious' }
    & $compiler @options /Qp "/DPlatform=$Platform" /DReview "/DAppVersion=$Version" "/FReview-$Version" installer.iss
    $setup = Start-Process "$PWD\out\Review-$Version.exe" -ArgumentList @('/VERYSILENT','/SUPPRESSMSGBOXES',
        '/NORESTART',"/DIR=""$install""") -Wait -PassThru
    if ($setup.ExitCode -ne 0) { throw "Installation failed $($setup.ExitCode)" }
    $display = (Get-ItemProperty "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\ReVenera.InstallReview.$($Platform)_is1").DisplayVersion
    if ($display -ne $Version) { throw "Unexpected registered version $display" }
    "Installed ReVenera $Version"
}

Install-ReaderFixture '0.0.9'
New-Item -ItemType Directory -Force -Path (Split-Path $books) | Out-Null
Copy-Item out\Restore $books -Recurse
$book = (Get-ChildItem "$books\Books\*.pdf" | Select-Object -First 1).FullName
if ($accept) {
    Test-PreviousReader
    Copy-Item $books "$books.previous" -Recurse
}
$before = (Get-FileHash $book).Hash
$metadata = (Get-FileHash "$books\Library.json").Hash
Install-ReaderFixture '0.1.0'
if ((Get-FileHash $book).Hash -ne $before -or (Get-FileHash "$books\Library.json").Hash -ne $metadata) {
    throw 'Installation modified reader data'
}
# Test the installed executable outside the build directory. Do not depend on a global .NET runtime.
$tools = $env:PATH
$dotnetRoot = $env:DOTNET_ROOT
$lookup = $env:DOTNET_MULTILEVEL_LOOKUP
$env:DOTNET_ROOT = Join-Path $env:RUNNER_TEMP 'No SDK'
$env:DOTNET_MULTILEVEL_LOOKUP = 0
$env:PATH = "$env:SystemRoot\System32;$env:SystemRoot"
$reader = Start-Process "$install\ReVenera.exe" -WorkingDirectory $install -PassThru
try {
    Start-Sleep -Seconds 5
    $reader.Refresh()
    if ($reader.HasExited -or $reader.MainWindowHandle -eq 0) { throw "No installed reader window" }
    $loaded = $reader.Modules | Where-Object ModuleName -in @('revenera_windows.dll', 'coreclr.dll', 'Microsoft.UI.Xaml.dll', 'pdfium.dll')
    if ($loaded.Count -ne 4) { throw "Missing installed runtime or layout engine" }
    foreach ($module in $loaded) {
        if (!$module.FileName.StartsWith($install, [StringComparison]::OrdinalIgnoreCase)) {
            throw "Unexpected global dependency $($module.ModuleName)"
        }
        "App-local $($module.ModuleName)"
    }
    "Upgrade preserved the PDF and reader metadata. Release opened a window."
} finally {
    if (!$reader.HasExited) {
        [void]$reader.CloseMainWindow()
        if (!$reader.WaitForExit(15000)) {
            $reader.Kill()
            throw 'Installed reader did not close'
        }
        if ($reader.ExitCode -ne 0) { throw "Installed reader exit $($reader.ExitCode)" }
        'Installed release closed normally'
    }
}

if ($accept) {
    $env:PATH = $tools
    $env:DOTNET_ROOT = $dotnetRoot
    $env:DOTNET_MULTILEVEL_LOOKUP = $lookup
    Test-ReaderRollback
}

# Only remove the fixture installed under RUNNER_TEMP, never a real user install.
$beforeRemoval = (Get-FileHash "$books\Library.json").Hash
$uninstaller = Join-Path $install "unins000.exe"
if (!(Test-Path $uninstaller)) { throw 'Missing test uninstaller' }
$removed = Start-Process $uninstaller -ArgumentList @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART') -Wait -PassThru
if ($removed.ExitCode -ne 0 -or (Test-Path "$install\ReVenera.exe")) { throw 'Test uninstall failed' }
if ((Get-FileHash $book).Hash -ne $before -or (Get-FileHash "$books\Library.json").Hash -ne $beforeRemoval) {
    throw 'Uninstall modified reader data'
}
'Uninstall preserved the PDF and reader metadata'
