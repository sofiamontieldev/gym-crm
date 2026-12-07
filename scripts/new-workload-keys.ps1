$ErrorActionPreference = 'Stop'
$keyFolder = Join-Path (Split-Path -Parent $PSScriptRoot) '.workload-keys'
New-Item -ItemType Directory -Path $keyFolder -Force | Out-Null

$private = Join-Path $keyFolder 'private.pem'
$public = Join-Path $keyFolder 'public.pem'
$maintenance = Join-Path $keyFolder 'rebuild.key'

if ((Test-Path -LiteralPath $private) -ne (Test-Path -LiteralPath $public)) {
    throw 'The existing RSA pair is incomplete. Restore its matching file before running the script again.'
}
if (-not (Test-Path -LiteralPath $private)) {
    $rsa = [System.Security.Cryptography.RSA]::Create(2048)
    try {
        Set-Content -LiteralPath $private -Value $rsa.ExportPkcs8PrivateKeyPem() -Encoding ascii
        Set-Content -LiteralPath $public -Value $rsa.ExportSubjectPublicKeyInfoPem() -Encoding ascii
    } finally {
        $rsa.Dispose()
    }
}
if (-not (Test-Path -LiteralPath $maintenance)) {
    $bytes = [byte[]]::new(32)
    [System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    Set-Content -LiteralPath $maintenance -Value ([Convert]::ToBase64String($bytes)) -Encoding ascii
}
Write-Output 'Workload keys are available in .workload-keys.'
