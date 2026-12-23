param([Parameter(Mandatory=$true)][string]$Dependencies)
$ErrorActionPreference='Stop'
$deps=(Resolve-Path -LiteralPath $Dependencies).Path
Set-Location -LiteralPath $PSScriptRoot
$null=New-Item -ItemType Directory -Force -Path '.\obj','.\dist','.\dist\sample'
$fw="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs=@('System.Net.Http.dll','System.Security.dll','System.Web.Extensions.dll','System.Xaml.dll','System.IO.Compression.dll','System.IO.Compression.FileSystem.dll',
    "$deps\Microsoft.Web.WebView2.Wpf.dll","$deps\Microsoft.Web.WebView2.Core.dll",
    "$fw\WPF\PresentationFramework.dll","$fw\WPF\PresentationCore.dll","$fw\WPF\WindowsBase.dll") | ForEach-Object {"/reference:$_"}
$icon=@()
if (Test-Path .\YYTV.ico) { $icon=@('/win32icon:YYTV.ico') }
$art=Get-ChildItem '..\android-tv\public-assets\art' -File | Where-Object {$_.Name -match '^(index\.json|genres\.tsv|[bp]\d+\.jpg)$'} |ForEach-Object {"/resource:$($_.FullName),art/$($_.Name)"}
& "$fw\csc.exe" /nologo /codepage:65001 /target:winexe /optimize+ /platform:x64 /out:dist\YingYingTV.exe @refs @icon @art /reference:System.Drawing.dll /reference:System.Windows.Forms.dll /reference:"$fw\WPF\WindowsFormsIntegration.dll" .\ArtworkSession.cs .\NativeFilm.cs .\Original.cs .\StreamChoice.cs /resource:tablet.html,tablet.html /resource:tablet.js,tablet.js /resource:tablet.css,tablet.css /resource:player.html,player.html "/resource:$deps\hls.min.js,hls.min.js" .\Probe.cs .\Storage.cs .\LoginSession.cs ..\windows-player\MediaChecks.cs .\PlaybackWindow.cs .\Library.cs .\LocalHistory.cs .\Kin.cs .\TabletCatalog.cs .\Watchbook.cs .\EpisodeMarkers.cs .\Tablet.cs
if($LASTEXITCODE -ne 0) {throw 'Build did not complete'}
& (Join-Path (Get-Location).Path 'PrepareMedia.ps1')
foreach($file in @('Microsoft.Web.WebView2.Wpf.dll','Microsoft.Web.WebView2.Core.dll','WebView2Loader.dll','WebView2-LICENSE.txt','hls-LICENSE.txt')) {
    if (!(Test-Path (Join-Path .\dist $file)) -or (Get-FileHash ("$deps\"+$file)).Hash -ne (Get-FileHash (Join-Path .\dist $file)).Hash) {Copy-Item -LiteralPath ("$deps\"+$file) -Destination .\dist}
}
if(Test-Path "$deps\sample"){Copy-Item -Path "$deps\sample\*" -Destination .\dist\sample -Include sample.m3u8,sample0.ts,sample1.ts,sample2.ts,tracks.mkv}
