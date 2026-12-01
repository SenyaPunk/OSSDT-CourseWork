param(
    [string]$NodePath = 'node',
    [string]$SdkRoot = '',
    [string]$Serial = '',
    [switch]$SkipBuild,
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_HOME }
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_SDK_ROOT }
if (-not $SdkRoot) { $SdkRoot = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$adbPath = Join-Path $SdkRoot 'platform-tools/adb.exe'
if (-not (Test-Path -LiteralPath $adbPath)) { throw "adb not found at $adbPath" }
$nodeCommand = (Get-Command $NodePath -ErrorAction Stop).Source
if (-not $Serial) {
    $devices = @(& $adbPath devices | Select-String '^(\S+)\s+device\s*$' | ForEach-Object { $_.Matches[0].Groups[1].Value })
    if ($devices.Count -ne 1) { throw 'Connect one emulator or pass -Serial explicitly.' }
    $Serial = $devices[0]
}
if (Get-NetTCPConnection -LocalPort 3001 -State Listen -ErrorAction SilentlyContinue) {
    throw 'Port 3001 is occupied. This script will not stop another process.'
}
$outputRoot = Join-Path $repoRoot ('.test-output/android-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $outputRoot | Out-Null
$fixture = $null
Push-Location $repoRoot
try {
    if (-not $SkipBuild) {
        $gradleArgs = @('assembleDebug', 'assembleFixture', 'assembleFixtureAndroidTest', 'testDebugUnitTest')
        if ($Offline) { $gradleArgs += '--offline' }
        & ./gradlew.bat @gradleArgs
        if ($LASTEXITCODE -ne 0) { throw 'Android build failed.' }
    }
    $serverScript = Join-Path $PSScriptRoot 'test-server.js'
    $storeFile = Join-Path $outputRoot 'store.json'
    $fixture = Start-Process -FilePath $nodeCommand -ArgumentList @('"' + $serverScript + '"', '"' + $storeFile + '"') -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $outputRoot 'server.log') -RedirectStandardError (Join-Path $outputRoot 'server-error.log')
    $ready = $false
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        if ($fixture.HasExited) { throw 'Isolated test API exited; inspect server-error.log.' }
        try { $response = Invoke-RestMethod 'http://127.0.0.1:3001/status' -TimeoutSec 1; $ready = $response.status -eq 'ok' } catch { }
        if ($ready) { break }
        Start-Sleep -Milliseconds 100
    }
    if (-not $ready) { throw 'Isolated test API did not become ready.' }
    & $adbPath -s $Serial install -r app/build/outputs/apk/fixture/app-fixture.apk
    if ($LASTEXITCODE -ne 0) { throw 'Application install failed.' }
    & $adbPath -s $Serial install -r app/build/outputs/apk/androidTest/fixture/app-fixture-androidTest.apk
    if ($LASTEXITCODE -ne 0) { throw 'Test APK install failed.' }
    $classes = 'ru.senyapunk.devsyncmessenger.MessengerFlowTest,ru.senyapunk.devsyncmessenger.ActivityStateTest,ru.senyapunk.devsyncmessenger.NetworkContractTest,ru.senyapunk.devsyncmessenger.WorkspaceFlowTest,ru.senyapunk.devsyncmessenger.AuthenticatedFlowTest,ru.senyapunk.devsyncmessenger.GitHubFlowTest'
    $result = & $adbPath -s $Serial shell am instrument -w -r -e class $classes ru.senyapunk.devsyncmessenger.fixture.test/androidx.test.runner.AndroidJUnitRunner
    $result | Tee-Object -FilePath (Join-Path $outputRoot 'instrumentation.log')
    $summary = $result -join "`n"
    if ($LASTEXITCODE -ne 0 -or $summary -notmatch 'OK \(12 tests\)' -or $summary -match 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed') {
        throw "Instrumented checks failed. Logs: $outputRoot"
    }
    Write-Output "All 12 Android checks passed. Evidence: $outputRoot"
} finally {
    if ($null -ne $fixture -and -not $fixture.HasExited) { Stop-Process -Id $fixture.Id }
    Pop-Location
}
