param([switch]$Preview)

# Windows PowerShell 5.1 and .NET Framework 4.8. The builds run only local synthetic tests.
$ErrorActionPreference = 'Stop'
$framework = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319'
$out = Join-Path (Split-Path -Parent $PSScriptRoot) 'build'
[void][IO.Directory]::CreateDirectory($out)
$owner = Join-Path $out 'YYTV-Owner.exe'
$inbox = Join-Path $out 'YYTV-FaultInbox.exe'
$source = Join-Path (Split-Path -Parent $PSScriptRoot) 'alerts\FaultInbox.cs'
$common = @('/nologo', '/define:SINGLE_ACCOUNT_OWNER', '/codepage:65001', '/platform:x64', '/optimize+', '/warnaserror+',
    '/reference:System.Security.dll', '/reference:System.Web.Extensions.dll')
Push-Location -LiteralPath $PSScriptRoot
try {
    $wpf = @('/resource:Owner.xaml,Owner.xaml', '/reference:System.Xaml.dll',
        "/reference:$framework\WPF\WindowsBase.dll", "/reference:$framework\WPF\PresentationCore.dll",
        "/reference:$framework\WPF\PresentationFramework.dll")
    & "$framework\csc.exe" @common @wpf /target:winexe "/out:$owner" OwnerApi.cs Owner.cs OwnerCheck.cs
    if ($LASTEXITCODE -ne 0) { throw 'Desktop build failed.' }
    & "$framework\csc.exe" @common /target:exe "/out:$inbox" OwnerApi.cs $source
    if ($LASTEXITCODE -ne 0) { throw 'Fault inbox build failed.' }
    $options = @('--check')
    if ($Preview) { $options += '--preview' }
    $check = Start-Process -FilePath $owner -WorkingDirectory $out -ArgumentList $options -WindowStyle Hidden -Wait -PassThru
    if ($check.ExitCode -ne 0) { throw "Offline desktop checks failed ($($check.ExitCode))." }
    & $inbox --check
    if ($LASTEXITCODE -ne 0) { throw 'Offline inbox checks failed.' }
    Write-Output 'Desktop and inbox builds passed offline checks.'
}
finally { Pop-Location }
