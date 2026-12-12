[CmdletBinding()]
param([switch]$EnableDemoAccounts)

$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Join-Path $PSScriptRoot '..')

function New-ClaimIQSecret([int]$Length) {
    $bytes = New-Object byte[] $Length
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ([Convert]::ToBase64String($bytes)).TrimEnd('=').Replace('+','-').Replace('/','_')
}

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'Install Docker Desktop, start it in Linux container mode, and reopen PowerShell.'
}
docker compose version
if ($LASTEXITCODE -ne 0) { throw 'The Docker Compose plugin is required.' }
docker info --format '{{.OSType}}'
if ($LASTEXITCODE -ne 0) { throw 'Start Docker Desktop and wait until the Docker engine is running.' }
$containerOS = docker info --format '{{.OSType}}'
if ($containerOS -ne 'linux') { throw 'Switch Docker Desktop to Linux containers.' }

if (-not (Test-Path -LiteralPath '.env')) {
    $lines = @(
        "JWT_SECRET=$(New-ClaimIQSecret 48)"
        "AI_KEY=$(New-ClaimIQSecret 32)"
        "DB_PASSWORD=$(New-ClaimIQSecret 32)"
        "S3_SECRET_KEY=$(New-ClaimIQSecret 32)"
        'DB_USER=claimiq'
        'SECURE_COOKIE=false'
    )
    if ($EnableDemoAccounts) { $lines += "DEMO_PASSWORD=$(New-ClaimIQSecret 24)" }
    [IO.File]::WriteAllLines((Join-Path (Get-Location) '.env'), $lines, [Text.UTF8Encoding]::new($false))
    Write-Host 'Created .env. If demo accounts were enabled, read DEMO_PASSWORD there.'
} elseif ($EnableDemoAccounts -and -not (Select-String -LiteralPath '.env' -Quiet -Pattern '^DEMO_PASSWORD=\S+')) {
    throw 'Set a DEMO_PASSWORD in your existing .env, then run this command again.'
}

function Get-ClaimIQHostPort([string]$Service, [int]$ContainerPort, [string]$EnvVar, [int]$DefaultPort) {
    $published = (docker compose port $Service $ContainerPort 2>$null | Select-Object -First 1)
    if ($LASTEXITCODE -eq 0 -and $published -match ':(\d+)$') {
        return $Matches[1]
    }
    $fromEnv = [Environment]::GetEnvironmentVariable($EnvVar)
    if ($fromEnv) { return $fromEnv }
    $match = Select-String -LiteralPath '.env' -Pattern "^$EnvVar=(\d+)\s*$" | Select-Object -First 1
    if ($match) { return $match.Matches[0].Groups[1].Value }
    return "$DefaultPort"
}

docker compose up --build --wait
if ($LASTEXITCODE -ne 0) { throw 'ClaimIQ startup failed. Run docker compose ps and docker compose logs --tail 150.' }
docker compose ps
$webPort = Get-ClaimIQHostPort 'frontend' 8080 'WEB_PORT' 5173
$apiPort = Get-ClaimIQHostPort 'backend' 8080 'API_PORT' 8080
$aiPort = Get-ClaimIQHostPort 'ai' 8000 'AI_PORT' 8000
Write-Host "Frontend http://localhost:$webPort"
Write-Host "API http://localhost:$apiPort/api/v1"
Write-Host "OpenAPI http://localhost:$apiPort/v3/api-docs"
Write-Host "AI health http://localhost:$aiPort/health"
