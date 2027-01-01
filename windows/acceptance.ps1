# Imported only by installer.ps1 after checking the hosted runner and the opt-in.
# All old source files come from this repository at a fixed prior main commit.
function Build-PreviousReader {
    $revision = 'b2a8baa382742b718c0965949da825dee166db7b'
    git cat-file -e "$revision^{commit}"
    $tree = Join-Path $env:RUNNER_TEMP 'ReVenera-previous'
    $output = Join-Path $PWD 'out\Previous'
    if (Test-Path $tree) { throw 'Expected an empty historical checkout.' }
    $root = (git rev-parse --show-toplevel)
    $target = Join-Path $PWD 'native\target'
    $priorFlags = $env:RUSTFLAGS
    $rid = 'win-' + $Platform.ToLowerInvariant()
    $triple = if ($Platform -eq 'x64') { 'x86_64-pc-windows-msvc' } else { 'aarch64-pc-windows-msvc' }
    if ($Platform -eq 'ARM64' -and !(Get-Command clang.exe -ErrorAction SilentlyContinue)) {
        $env:PATH = (Join-Path $env:ProgramFiles 'LLVM\bin') + ';' + $env:PATH
    }
    try {
        git -C $root worktree add --detach $tree $revision
        $source = Join-Path $tree 'windows'
        New-Item -ItemType Directory -Path "$source\out" | Out-Null
        # Both revisions use the same pinned PDFium build and app icon, already
        # verified in build.ps1. Reuse Cargo dependencies, not the resulting DLL.
        Copy-Item out\PDFium "$source\out\PDFium" -Recurse
        Copy-Item out\ReVenera.ico "$source\out\ReVenera.ico"
        $env:RUSTFLAGS = "$priorFlags -C target-feature=+crt-static".Trim()
        cargo build --locked --release --target $triple --manifest-path "$source\native\Cargo.toml" --target-dir $target
        Copy-Item "$target\$triple\release\revenera_windows.dll" "$source\out\revenera_windows.dll"
        dotnet publish "$source\App\ReVenera.csproj" -c Release -r $rid -p:Platform=$Platform --self-contained true -o $output
        foreach ($file in 'ReVenera.dll','revenera_windows.dll') {
            $before = (Get-FileHash "$output\$file").Hash
            $after = (Get-FileHash "out\Release\$file").Hash
            if ($before -eq $after) { throw "Historical build did not replace $file" }
            "Historical $revision $file $before, candidate $after"
        }
    } finally {
        $env:RUSTFLAGS = $priorFlags
        if (Test-Path "$tree\.git") { git -C $root worktree remove --force $tree }
    }
}

function Test-PreviousReader {
    $app = Start-Process "$install\ReVenera.exe" -WorkingDirectory $install -PassThru
    try {
        Start-Sleep -Seconds 5
        $app.Refresh()
        if ($app.HasExited -or $app.MainWindowHandle -eq 0) { throw 'Historical Release did not open.' }
        if ((Get-FileHash "$install\ReVenera.dll").Hash -ne (Get-FileHash 'out\Previous\ReVenera.dll').Hash) {
            throw 'Historical code is not installed.'
        }
    } finally {
        if (!$app.HasExited) {
            [void]$app.CloseMainWindow()
            if (!$app.WaitForExit(15000)) { $app.Kill(); throw 'Historical Release did not exit.' }
        }
        if ($app.ExitCode -ne 0) { throw "Historical Release exit $($app.ExitCode)" }
    }
    'PASS opened and closed the installed prior Release'
}

function Test-ReaderRollback {
    $baseline = "$books.previous"
    $snapshot = "$books.current"
    $metadata = (Get-FileHash "$books\Library.json").Hash
    if ((Test-Path $snapshot) -or !(Test-Path $baseline)) { throw 'Profile snapshot conflict.' }
    # Never open newer settings for writing in a binary that drops fields it
    # does not know. Restore each program together with its own closed profile.
    Move-Item $books $snapshot
    try {
        Copy-Item $baseline $books -Recurse
        Install-ReaderFixture '0.0.9'
        Test-PreviousReader
        if ((Get-FileHash $book).Hash -ne $before) { throw 'Prior Release changed the archived PDF.' }
        Move-Item $books "$books.rollback-check"
        Install-ReaderFixture '0.1.0'
        if ((Get-FileHash "$install\ReVenera.dll").Hash -ne (Get-FileHash 'out\Release\ReVenera.dll').Hash) {
            throw 'Reinstall did not restore the new binary.'
        }
        dotnet run --project Acceptance -c Release -- $install "$PWD\..\protocol\reading\chapters.cbz"
    } finally {
        if (Test-Path $books) { Move-Item $books "$books.acceptance-check" }
        Move-Item $snapshot $books
    }
    if ((Get-FileHash "$books\Library.json").Hash -ne $metadata -or (Get-FileHash $book).Hash -ne $before) {
        throw 'Candidate profile did not survive the rollback.'
    }
    'PASS historical build, actual upgrade, rollback with the previous profile and candidate restoration'
}
