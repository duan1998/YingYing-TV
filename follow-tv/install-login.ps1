[CmdletBinding(SupportsShouldProcess = $true)]
param([switch] $Remove)

$ErrorActionPreference = 'Stop'
$local = [Environment]::GetFolderPath('LocalApplicationData')
$startup = [Environment]::GetFolderPath('Startup')
if (-not $local -or -not $startup) { throw 'Cannot resolve current user folders.' }
$folder = Join-Path $local 'YingYingTV-Community\追剧'
$program = Join-Path $folder 'FollowLogin.exe'
$link = Join-Path $startup '莹莹卫视公开版 - 登录追剧.lnk'
$source = Join-Path $PSScriptRoot 'FollowLogin.cs'
$shell = New-Object -ComObject WScript.Shell

if (Test-Path -LiteralPath $link) {
    $existing = $shell.CreateShortcut($link)
    if ($existing.TargetPath -ne $program -or $existing.Arguments) {
        throw "Another shortcut uses $link"
    }
}
if (Test-Path -LiteralPath $program) {
    if ([Diagnostics.FileVersionInfo]::GetVersionInfo($program).ProductName -ne 'YYTV.FollowLogin') {
        throw "Another program uses $program"
    }
}
if ($Remove) {
    if ($PSCmdlet.ShouldProcess($link, 'Remove this login shortcut and its launcher')) {
        foreach ($item in @($link, $program)) {
            if (Test-Path -LiteralPath $item) { Remove-Item -LiteralPath $item }
        }
        Write-Output 'Login helper removed. Tracking data retained.'
    }
    return
}

$compiler = Join-Path ([Runtime.InteropServices.RuntimeEnvironment]::GetRuntimeDirectory()) 'csc.exe'
if (-not (Test-Path -LiteralPath $compiler -PathType Leaf)) {
    $compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe'
}
if (-not (Test-Path -LiteralPath $compiler -PathType Leaf)) { throw '.NET Framework C# compiler not found.' }
if (-not $PSCmdlet.ShouldProcess($link, 'Install this login shortcut and its launcher')) { return }
[void] [IO.Directory]::CreateDirectory($folder)
$build = Join-Path $folder ('FollowLogin-' + [Guid]::NewGuid().ToString('N') + '.exe')
try {
    & $compiler /nologo /target:winexe /optimize+ /codepage:65001 "/out:$build" $source
    if ($LASTEXITCODE -ne 0) { throw 'Cannot compile FollowLogin.' }
    # Windows PowerShell 5 converts $null to an empty backup path for this overload.
    if ([IO.File]::Exists($program)) { [IO.File]::Replace($build, $program, [System.Management.Automation.Language.NullString]::Value) }
    else { [IO.File]::Move($build, $program) }
} finally {
    if (Test-Path -LiteralPath $build) { Remove-Item -LiteralPath $build }
}

$shortcut = $shell.CreateShortcut($link)
$shortcut.TargetPath = $program
$shortcut.WorkingDirectory = $folder
$shortcut.WindowStyle = 7
$shortcut.Description = '登录时通知追剧检查，Cindy 未运行时尝试最小化启动。'
$shortcut.Save()
$check = $shell.CreateShortcut($link)
if ($check.TargetPath -ne $program -or $check.Arguments -or $check.WindowStyle -ne 7) {
    throw 'Failed to verify the installed shortcut.'
}
[pscustomobject]@{ Shortcut = $link; Target = $check.TargetPath; LoginFlag = (Join-Path $folder 'login.flag') }
