$ErrorActionPreference='Stop'
Set-Location -LiteralPath $PSScriptRoot
$package='obj\vlc.nupkg'
if (!(Test-Path -LiteralPath $package)) {
    [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest 'https://api.nuget.org/v3-flatcontainer/videolan.libvlc.windows/3.0.24/videolan.libvlc.windows.3.0.24.nupkg' -UseBasicParsing -OutFile $package
}
if ((Get-FileHash -LiteralPath $package).Hash -ne '3DA3F37EE2B2B10E5C788D830A3B513658C36521EA1B0F966ED86EB69F41EF3C') {throw 'Unexpected LibVLC package'}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$inputZip=[IO.Compression.ZipFile]::OpenRead((Resolve-Path $package).Path)
$base=Join-Path $PSScriptRoot 'dist\vlc'
try {
    foreach ($file in (Get-Content media\vlc-modules.txt)) {
        if($file -notmatch '^(plugins/[a-z0-9_]+/)?[a-zA-Z0-9_+.-]+\.dll$'){throw 'Bad module name'}
        $entry=$inputZip.GetEntry("build/x64/$file")
        if (!$entry) {throw "Missing module $file"}
        $target=Join-Path $base $file
        $null=[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target))
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,$target,$true)
    }
} finally {$inputZip.Dispose()}
Copy-Item -LiteralPath .\media\COPYING.txt,.\media\NOTICE.txt -Destination $base
