[CmdletBinding()]
param(
    [ValidateSet('Workload', 'Reports')]
    [string]$Mode = 'Workload',

    [switch]$PrepareOnly
)

$ErrorActionPreference = 'Stop'

function New-LocalSecret([int]$Length, [switch]$AsBase64) {
    $bytes = New-Object byte[] $Length
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $generator.GetBytes($bytes)
    } finally {
        $generator.Dispose()
    }

    if ($AsBase64) {
        return [Convert]::ToBase64String($bytes)
    }
    return [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
}

$repo = Split-Path -Parent $PSScriptRoot
$dataDirectory = Join-Path $repo 'data'
$configName = if ($Mode -eq 'Workload') { 'postman-local.env' } else { 'postman-reports.env' }
$config = Join-Path $dataDirectory $configName
$mysqlVolume = if ($Mode -eq 'Workload') { 'gym-postman-workload-mysql' } else { 'gym-postman-reports-mysql' }
$required = @(
    'MYSQL_DATABASE', 'MYSQL_USER', 'MYSQL_PASSWORD', 'MYSQL_ROOT_PASSWORD',
    'MONGO_ROOT_USER', 'MONGO_ROOT_PASSWORD', 'GYM_JWT_SECRET', 'WORKLOAD_DB_PASSWORD',
    'WORKLOAD_REBUILD_KEY', 'ACTIVEMQ_CRM_PASSWORD', 'ACTIVEMQ_WORKLOAD_PASSWORD',
    'ACTIVEMQ_REPORTS_PASSWORD', 'ACTIVEMQ_OPERATOR_PASSWORD'
)

if (!(Test-Path -LiteralPath $config)) {
    $settings = [ordered]@{
        MYSQL_DATABASE       = 'gymcrm'
        MYSQL_USER           = 'gymcrm'
        MONGO_ROOT_USER      = 'gymroot'
        GYM_JWT_SECRET       = New-LocalSecret -Length 32 -AsBase64
        GYM_NETWORK_NAME     = 'gym-postman-net'
        GYM_MYSQL_VOLUME     = $mysqlVolume
        GYM_MONGO_VOLUME     = 'gym-postman-mongo'
        GYM_IMAGE_TAG        = 'postman-local'
        GYM_TASK2_PORT       = '28080'
        GYM_REPORTS_CRM_PORT = '28080'
        GYM_BROKER_PORT      = '16166'
        GYM_EUREKA_PORT      = '28761'
        GYM_MONGO_PORT       = '27028'
    }
    foreach ($key in $required) {
        if (!$settings.Contains($key)) {
            $settings[$key] = New-LocalSecret -Length 24
        }
    }

    [IO.Directory]::CreateDirectory($dataDirectory) | Out-Null
    $lines = $settings.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }
    [IO.File]::WriteAllLines($config, [string[]]$lines)
}

$configured = Get-Content -LiteralPath $config -Raw | ConvertFrom-StringData
$missing = @($required | Where-Object { [string]::IsNullOrWhiteSpace($configured[$_]) })
if ($missing.Count -gt 0) {
    throw "Completa estas variables en ${config}: $($missing -join ', ')."
}

Write-Host "Configuracion de prueba: $config"
if ($PrepareOnly) {
    return
}

$compose = @('compose', '--env-file', $config, '-p', 'gym-postman')
$up = @('up', '--build', '-d', '--wait', '--wait-timeout', '180')
$modeArgs = if ($Mode -eq 'Workload') { @('--profile', 'task2') } else { @() }
$services = if ($Mode -eq 'Workload') {
    @('--scale', 'gym-workload=2', 'main-task2')
} else {
    @('--scale', 'reports=2', 'main')
}

# Older copies of the local file rely on a volume chosen at startup.
$previousVolume = $env:GYM_MYSQL_VOLUME
try {
    $env:GYM_MYSQL_VOLUME = if ($configured.GYM_MYSQL_VOLUME) { $configured.GYM_MYSQL_VOLUME } else { $mysqlVolume }
    Push-Location -LiteralPath $repo
    try {
        & docker @compose @modeArgs @up @services
        if ($LASTEXITCODE -ne 0) {
            throw 'Docker Compose no pudo arrancar. Revisa el primer error que mostro Docker.'
        }

        $portVariable = if ($Mode -eq 'Workload') { 'GYM_TASK2_PORT' } else { 'GYM_REPORTS_CRM_PORT' }
        $port = [Environment]::GetEnvironmentVariable($portVariable)
        if (!$port) { $port = $configured[$portVariable] }
        if (!$port) { $port = '8080' }
        Write-Host "CRM: http://127.0.0.1:$port/actuator/health"
    } finally {
        Pop-Location
    }
} finally {
    $env:GYM_MYSQL_VOLUME = $previousVolume
}
