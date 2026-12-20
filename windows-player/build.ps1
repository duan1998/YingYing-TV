[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$Dependencies, [switch]$Test, [switch]$Relay)
$ErrorActionPreference = 'Stop'
$lib = (Resolve-Path -LiteralPath $Dependencies).Path
$fx = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319'
$compiler = Join-Path $fx 'csc.exe'
Push-Location $PSScriptRoot
try {
    New-Item -Path 'out' -ItemType Directory -Force | Out-Null
    foreach ($name in 'Microsoft.Web.WebView2.Core.dll','Microsoft.Web.WebView2.Wpf.dll','WebView2Loader.dll','hls.min.js','hls-LICENSE.txt','WebView2-LICENSE.txt') {
        $src = Join-Path $lib $name
        if (!(Test-Path -LiteralPath $src -PathType Leaf)) { throw "Missing $name" }
        Copy-Item -LiteralPath $src -Destination 'out' -Force
    }
    & $compiler /nologo "/reference:$fx\WPF\WindowsBase.dll" "/reference:$fx\WPF\PresentationCore.dll" "/reference:$fx\WPF\PresentationFramework.dll" '@build.rsp'
    if ($LASTEXITCODE -ne 0) { throw 'Player build failed' }
    if ($Relay) {
        $jdk = Join-Path $env:JAVA_HOME 'bin'
        $classes = Join-Path $PSScriptRoot ('out\classes-' + [guid]::NewGuid().ToString('N'))
        New-Item -Path $classes -ItemType Directory | Out-Null
        $java = (Get-ChildItem -File -Path '.\relay\*.java').FullName
        & "$jdk\javac.exe" -encoding UTF-8 -source 8 -target 8 -d $classes @java '..\android-tv\src\cn\yingying\tv\SegmentCdn.java'
        if ($LASTEXITCODE -ne 0) { throw 'Relay compilation failed' }
        & "$jdk\jar.exe" cf out\desk.jar -C $classes .
        if ($LASTEXITCODE -ne 0) { throw 'Relay package failed' }
        $argsRelay = Get-Content -LiteralPath 'build.rsp' | Where-Object { $_ -notmatch '^/out:' }
        & $compiler /nologo "/reference:$fx\WPF\WindowsBase.dll" "/reference:$fx\WPF\PresentationCore.dll" "/reference:$fx\WPF\PresentationFramework.dll" '/main:DeskAccess' '/out:out\DeskAccess.exe' @argsRelay 'relay\DeskAccess.cs'
        if ($LASTEXITCODE -ne 0) { throw 'DeskAccess build failed' }
    }
    if ($Test) {
        $r = Start-Process -FilePath '.\out\YingYing-Player.exe' -WindowStyle Hidden -ArgumentList '--check' -Wait -PassThru
        if ($r.ExitCode -ne 0) { throw 'Offline check failed' }
        'Windows player offline checks passed'
    }
} finally {
    Pop-Location
}
