param(
    [Parameter(Mandatory)][string]$Endpoint,
    [Parameter(Mandatory)][string]$PublicCertificate,
    [Parameter(Mandatory)][string]$Destination
)

# Local only. The certificate must be one public DER leaf, never a .pfx or a private key.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Security
$uri = $null
if ($Endpoint -cnotmatch '\Ahttps://(?:[0-9]{1,3}(?:\.[0-9]{1,3}){3}|\[[0-9a-fA-F:]+\]):[0-9]{1,5}(?:/[A-Za-z0-9_-]+)*\z' -or
    ![Uri]::TryCreate($Endpoint, [UriKind]::Absolute, [ref]$uri) -or $uri.Port -lt 1 -or
    $uri.HostNameType -notin @([UriHostNameType]::IPv4, [UriHostNameType]::IPv6)) {
    throw 'Supply an HTTPS base with a numeric IP, explicit port and no trailing slash.'
}
$destinationPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Destination)
if (Test-Path -LiteralPath $destinationPath) { throw 'Choose a new private directory. Existing files will not be overwritten.' }
$certificateFile = Get-Item -LiteralPath $PublicCertificate
if ($certificateFile.Length -gt 32768) { throw 'Invalid DER leaf size.' }
$der = [IO.File]::ReadAllBytes($certificateFile.FullName)
$type = [Security.Cryptography.X509Certificates.X509Certificate2]
if ($type::GetCertContentType($der) -ne [Security.Cryptography.X509Certificates.X509ContentType]::Cert) {
    throw 'Expected a public X.509 certificate.'
}
$leaf = $type::new($der)
try {
    $encoded = [Convert]::ToBase64String($der)
    if ($leaf.HasPrivateKey -or [Convert]::ToBase64String($leaf.RawData) -cne $encoded -or
        $leaf.NotBefore -gt [DateTime]::Now -or $leaf.NotAfter -le [DateTime]::Now) {
        throw 'Expected a currently valid public DER leaf.'
    }
}
finally { $leaf.Dispose() }

# A new token is generated in memory. No secret argument, terminal echo or plaintext token file.
$seed = [byte[]]::new(32)
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$sha = [Security.Cryptography.SHA256]::Create()
$secret = $null
try {
    $rng.GetBytes($seed)
    $secret = [Text.Encoding]::ASCII.GetBytes([Convert]::ToBase64String($seed))
    $digest = [BitConverter]::ToString($sha.ComputeHash($secret)).Replace('-', '').ToLowerInvariant()
    $wrapped = [Security.Cryptography.ProtectedData]::Protect($secret, $null, [Security.Cryptography.DataProtectionScope]::CurrentUser)
}
finally {
    [Array]::Clear($seed, 0, $seed.Length)
    if ($null -ne $secret) { [Array]::Clear($secret, 0, $secret.Length) }
    $rng.Dispose()
    $sha.Dispose()
}
$public = [ordered]@{ base = $Endpoint; certificate = $encoded }
$local = [ordered]@{ base = $Endpoint; certificate = $encoded; protectedToken = [Convert]::ToBase64String($wrapped) }
$files = [ordered]@{
    'owner.json' = ($local | ConvertTo-Json -Compress)
    'owner.sha256' = $digest
    'yy-family.json' = ($public | ConvertTo-Json -Compress)
}
[void](New-Item -ItemType Directory -Path $destinationPath)
foreach ($entry in $files.GetEnumerator()) {
    $file = [IO.File]::Open((Join-Path $destinationPath $entry.Key), [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
    try {
        $bytes = [Text.Encoding]::UTF8.GetBytes($entry.Value)
        $file.Write($bytes, 0, $bytes.Length)
    }
    finally { $file.Dispose() }
}
Write-Output 'Local files created. Keep owner.json on this computer. Transfer only owner.sha256 to the server and yy-family.json to the private Android build.'
