[CmdletBinding()]
param(
    [ValidateSet('Workload', 'Reports')]
    [string]$Mode = 'Reports',

    [ValidatePattern('^[a-z0-9][a-z0-9_-]*$')]
    [string]$ProjectName,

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

function Assert-ProjectResources([string]$ResourceType, [string[]]$Names, [string]$ExpectedProject) {
    $existing = & docker $ResourceType ls --format '{{.Name}}'
    if ($LASTEXITCODE -ne 0) {
        throw "Docker could not list resources of type $ResourceType."
    }
    foreach ($name in $Names) {
        if ($name -notin $existing) { continue }
        $labels = & docker $ResourceType inspect --format '{{json .Labels}}' $name
        if ($LASTEXITCODE -ne 0) {
            throw "Docker could not inspect resource $name."
        }
        $owner = ($labels | ConvertFrom-Json).'com.docker.compose.project'
        if ($owner -ne $ExpectedProject) {
            throw "Resource $name belongs to another project or has no Compose owner. Choose a unique name in the environment file."
        }
    }
}

$repo = Split-Path -Parent $PSScriptRoot
$dataDirectory = Join-Path $repo 'data'
$isWorkload = $Mode -eq 'Workload'
if (!$ProjectName) {
    $ProjectName = if ($isWorkload) { 'gym-postman-workload' } else { 'gym-postman-reports' }
}
$config = Join-Path $dataDirectory "$ProjectName.env"
$required = @(
    'MYSQL_DATABASE', 'MYSQL_USER', 'MYSQL_PASSWORD', 'MYSQL_ROOT_PASSWORD',
    'MONGO_ROOT_USER', 'MONGO_ROOT_PASSWORD', 'GYM_JWT_SECRET',
    'WORKLOAD_REBUILD_KEY', 'ACTIVEMQ_CRM_PASSWORD', 'ACTIVEMQ_WORKLOAD_PASSWORD',
    'ACTIVEMQ_REPORTS_PASSWORD', 'ACTIVEMQ_OPERATOR_PASSWORD',
    'GYM_NETWORK_NAME', 'GYM_MYSQL_VOLUME', 'GYM_MONGO_VOLUME', 'GYM_IMAGE_TAG'
)
if ($isWorkload) { $required += 'WORKLOAD_DB_PASSWORD' }

if (!(Test-Path -LiteralPath $config)) {
    $settings = [ordered]@{
        MYSQL_DATABASE       = 'gymcrm'
        MYSQL_USER           = 'gymcrm'
        MONGO_ROOT_USER      = 'gymroot'
        GYM_JWT_SECRET       = New-LocalSecret -Length 32 -AsBase64
        GYM_NETWORK_NAME     = "$ProjectName-net"
        GYM_MYSQL_VOLUME     = "$ProjectName-mysql-data"
        GYM_MONGO_VOLUME     = "$ProjectName-mongo-data"
        GYM_IMAGE_TAG        = $ProjectName
        GYM_WORKLOAD_CRM_PORT = '28081'
        GYM_REPORTS_CRM_PORT = '28082'
        GYM_BROKER_PORT      = if ($isWorkload) { '16167' } else { '16168' }
        GYM_EUREKA_PORT      = if ($isWorkload) { '28762' } else { '28763' }
        GYM_MONGO_PORT       = if ($isWorkload) { '27029' } else { '27030' }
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
    throw "Set these variables in ${config}: $($missing -join ', ')."
}

Write-Host "Test configuration: $config"
if ($PrepareOnly) {
    return
}

$compose = @('compose', '--env-file', $config, '-p', $ProjectName)
$modeArgs = if ($isWorkload) { @('-f', 'compose.yaml', '-f', 'compose.workload.yaml', '--profile', 'workload') } else { @() }
$crmService = if ($isWorkload) { 'gym-crm-workload' } else { 'gym-crm' }
$consumerService = if ($isWorkload) { 'gym-workload' } else { 'gym-reports' }

Push-Location -LiteralPath $repo
try {
    $model = & docker @compose @modeArgs config --format json
    if ($LASTEXITCODE -ne 0) {
        throw 'Docker Compose could not resolve the configuration.'
    }
    $effective = ($model -join "`n") | ConvertFrom-Json
    if ($effective.networks.'gym-network'.name -ne $configured.GYM_NETWORK_NAME -or
        $effective.volumes.'mysql-data'.name -ne $configured.GYM_MYSQL_VOLUME -or
        $effective.volumes.'mongodb-data'.name -ne $configured.GYM_MONGO_VOLUME -or
        $effective.services.$crmService.image -ne "gym-crm:$($configured.GYM_IMAGE_TAG)" -or
        $effective.services.$consumerService.image -ne "${consumerService}:$($configured.GYM_IMAGE_TAG)") {
        throw 'The effective network, volumes, or image tags differ from the environment file.'
    }

    $volumes = @($effective.volumes.'mysql-data'.name, $effective.volumes.'activemq-data'.name)
    if (!$isWorkload) { $volumes += $effective.volumes.'mongodb-data'.name }
    Assert-ProjectResources 'volume' $volumes $ProjectName
    Assert-ProjectResources 'network' @($effective.networks.'gym-network'.name) $ProjectName

    $volumeServices = @('mysql', 'activemq')
    if (!$isWorkload) { $volumeServices += 'mongodb' }
    foreach ($service in $volumeServices) {
        $containerIds = & docker @compose @modeArgs ps --all --quiet $service
        if ($LASTEXITCODE -ne 0) {
            throw "Docker Compose could not list containers for $service."
        }
        foreach ($containerId in $containerIds) {
            $mounts = & docker container inspect --format '{{json .Mounts}}' $containerId
            if ($LASTEXITCODE -ne 0) {
                throw "Docker could not inspect the mounts on container $containerId."
            }
            $mountedVolumes = $mounts | ConvertFrom-Json
            foreach ($volume in $effective.services.$service.volumes | Where-Object type -eq 'volume') {
                $expectedVolume = $effective.volumes.($volume.source).name
                $mountedVolume = $mountedVolumes | Where-Object Destination -eq $volume.target
                if ($mountedVolume.Type -ne 'volume' -or $mountedVolume.Name -ne $expectedVolume) {
                    throw "Container $containerId for $service uses a different mount. Use a different project name to start with new volumes."
                }
            }
        }
    }

    & docker @compose @modeArgs up --build -d --wait --wait-timeout 180 --scale "$consumerService=2" $crmService
    if ($LASTEXITCODE -ne 0) {
        throw 'Docker Compose could not start the project. Check the first error reported by Docker.'
    }

    $port = $effective.services.$crmService.ports.published
    Write-Host "CRM: http://127.0.0.1:$port/actuator/health"
} finally {
    Pop-Location
}
