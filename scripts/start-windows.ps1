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

docker compose up --build --wait
if ($LASTEXITCODE -ne 0) { throw 'ClaimIQ startup failed. Run docker compose ps and docker compose logs --tail 150.' }
docker compose ps
Write-Host 'Frontend http://localhost:5173'
Write-Host 'API http://localhost:8080/api/v1'
Write-Host 'Swagger http://localhost:8080/swagger-ui/index.html'
Write-Host 'AI health http://localhost:8000/health'
