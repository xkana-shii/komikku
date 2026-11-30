# KNS -->
# Runs the opt-in wire test against a disposable official SyncYomi v1.7.4 container.
# The official release publishes ghcr.io/syncyomi/syncyomi:v1.7.4; no local credentials
# or pre-existing SyncYomi instance are used.
param()

$ErrorActionPreference = 'Stop'
$image = 'ghcr.io/syncyomi/syncyomi:v1.7.4'
$suffix = [guid]::NewGuid().ToString('N').Substring(0, 12)
$container = "kns-sync-test-$suffix"
$volume = "kns-sync-test-data-$suffix"
$root = Split-Path -Parent $PSScriptRoot

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'Docker CLI is required to run the official SyncYomi integration test.'
}

try {
    & docker volume create $volume | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the disposable SyncYomi volume.' }

    & docker run --detach --rm --name $container --publish '127.0.0.1::8282' `
        --mount "type=volume,source=$volume,target=/config" $image | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not start the official SyncYomi container.' }

    $portMapping = (& docker port $container '8282/tcp') | Select-Object -First 1
    if ($LASTEXITCODE -ne 0 -or $portMapping -notmatch '127\.0\.0\.1:(\d+)$') {
        throw "Could not determine the loopback port: $portMapping"
    }
    $testUrl = "http://127.0.0.1:$($Matches[1])"

    $ready = $false
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        try {
            $health = Invoke-WebRequest -Uri "$testUrl/api/healthz/liveness" -TimeoutSec 2
            if ($health.StatusCode -lt 500) { $ready = $true; break }
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    if (-not $ready) { throw 'The disposable SyncYomi server did not become ready.' }

    $env:SYNCYOMI_OFFICIAL_TEST_URL = $testUrl
    try {
        Push-Location $root
        try {
            if ($IsWindows) {
                & .\gradlew.bat :app:testDebugUnitTest --tests '*SyncYomiOfficialServerIntegrationTest'
            } else {
                & ./gradlew :app:testDebugUnitTest --tests '*SyncYomiOfficialServerIntegrationTest'
            }
            if ($LASTEXITCODE -ne 0) { throw "Integration test failed with exit code $LASTEXITCODE." }
        } finally {
            Pop-Location
        }
    } finally {
        Remove-Item Env:SYNCYOMI_OFFICIAL_TEST_URL -ErrorAction SilentlyContinue
    }
} finally {
    & docker rm --force $container 2>$null | Out-Null
    & docker volume rm $volume 2>$null | Out-Null
}
# KNS <--
