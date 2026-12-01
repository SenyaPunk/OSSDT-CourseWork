# SPDX-License-Identifier: Apache-2.0
param(
    [string]$SenderEmail = '',
    [string]$SmtpLogin = '',
    [string]$NodePath = 'node',
    [string]$BackgroundLogDirectory = '',
    [switch]$AllowGitHubOnly
)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$nodeCommand = (Get-Command $NodePath -ErrorAction Stop).Source
$settingsPath = Join-Path $env:LOCALAPPDATA 'DevSync/smtp-settings.json'
$keyPath = Join-Path $env:LOCALAPPDATA 'DevSync/smtp-key.dpapi'
$githubPath = Join-Path $env:LOCALAPPDATA 'DevSync/github-settings.json'
function Assert-SmtpLogin([string]$Value) {
    if ($Value -and ($Value.StartsWith('xsmtpsib-') -or $Value -notmatch '^[^\s@<>]+@[^\s@<>]+\.[^\s@<>]+$')) {
        throw 'Wrong SMTP login. Copy the Login from Brevo > SMTP & API > SMTP (example: abc123@smtp-brevo.com). Save the key separately with scripts/configure-smtp.ps1.'
    }
}
function Assert-Sender([string]$Value) {
    if ($Value -and ($Value -notmatch '^[^\s@<>]+@[^\s@<>]+\.[^\s@<>]+$' -or $Value -match '@smtp-brevo\.com$')) {
        throw 'Use your verified sender email, not the technical SMTP login.'
    }
}
Assert-SmtpLogin $SmtpLogin
Assert-Sender $SenderEmail
if (Test-Path -LiteralPath $settingsPath) {
    $savedSettings = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json
    if (-not $SenderEmail) { $SenderEmail = [string]$savedSettings.senderEmail }
    if (-not $SmtpLogin) { $SmtpLogin = [string]$savedSettings.smtpLogin }
    Assert-SmtpLogin $SmtpLogin
    Assert-Sender $SenderEmail
}
if (Get-NetTCPConnection -LocalPort 3000 -State Listen -ErrorAction SilentlyContinue) {
    $runningApi = $null
    try { $runningApi = Invoke-RestMethod 'http://127.0.0.1:3000/status' -TimeoutSec 3 } catch { }
    if (-not $BackgroundLogDirectory -and $runningApi.status -eq 'ok' -and
        $runningApi.mode -eq 'authenticated' -and $runningApi.emailAvailable -eq $true) {
        Write-Host 'DevSync API with email is already running at http://127.0.0.1:3000. No second process was started.'
        return
    }
    throw 'Port 3000 is already in use. A second process must not open the same DevSync store.'
}
$smtpConfigured = [bool]($SenderEmail -and $SmtpLogin -and (Test-Path -LiteralPath $keyPath))
if (-not $smtpConfigured -and -not $AllowGitHubOnly) {
    throw 'SMTP settings are missing. Run scripts/configure-smtp.ps1 once; normal startup never prompts for credentials.'
}
$secureKey = $null
if ($smtpConfigured) {
    try { $secureKey = Get-Content -LiteralPath $keyPath -Raw | ConvertTo-SecureString -ErrorAction Stop }
    catch { throw 'Cannot decrypt the SMTP key. Run scripts/configure-smtp.ps1 under this Windows account on this computer.' }
}
$names = @('PORT', 'SMTP_HOST', 'SMTP_PORT', 'SMTP_USER', 'SMTP_PASSWORD', 'SMTP_FROM', 'GITHUB_APP_CLIENT_ID', 'GITHUB_APP_SLUG')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$keyPointer = [IntPtr]::Zero
Push-Location $repoRoot
try {
    if (Test-Path -LiteralPath $githubPath) {
        $githubSettings = Get-Content -LiteralPath $githubPath -Raw | ConvertFrom-Json
        if (-not $env:GITHUB_APP_CLIENT_ID) { $env:GITHUB_APP_CLIENT_ID = [string]$githubSettings.clientId }
        if (-not $env:GITHUB_APP_SLUG) { $env:GITHUB_APP_SLUG = [string]$githubSettings.appSlug }
    }
    $env:PORT = '3000'
    if ($smtpConfigured) {
        $keyPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureKey)
        $env:SMTP_HOST = 'smtp-relay.brevo.com'
        $env:SMTP_PORT = '465'
        $env:SMTP_USER = $SmtpLogin
        $env:SMTP_FROM = $SenderEmail
        $env:SMTP_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($keyPointer).Trim()
        if (-not $env:SMTP_PASSWORD.StartsWith('xsmtpsib-')) { throw 'Enter an SMTP key generated in Brevo SMTP settings.' }
    } elseif (-not $env:SMTP_HOST -and -not $env:GITHUB_APP_CLIENT_ID) {
        throw 'Configure GitHub sign-in or SMTP before starting DevSync.'
    }
    if ($BackgroundLogDirectory) {
        [IO.Directory]::CreateDirectory($BackgroundLogDirectory) | Out-Null
        Start-Process -FilePath $nodeCommand -ArgumentList 'server/index.js' -WorkingDirectory $repoRoot `
            -RedirectStandardOutput (Join-Path $BackgroundLogDirectory 'backend.log') `
            -RedirectStandardError (Join-Path $BackgroundLogDirectory 'backend-error.log') -WindowStyle Hidden -PassThru
    } else {
        & $nodeCommand server/index.js
        if ($LASTEXITCODE -ne 0) { throw 'DevSync API stopped with an error.' }
    }
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    if ($keyPointer -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($keyPointer) }
    if ($secureKey) { $secureKey.Dispose() }
    Pop-Location
}
