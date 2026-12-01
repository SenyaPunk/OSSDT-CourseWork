# SPDX-License-Identifier: Apache-2.0
param([string]$NodePath = '')
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$remoteHome = Join-Path $env:LOCALAPPDATA 'DevSync-Remote'
$settings = Join-Path $env:LOCALAPPDATA 'DevSync'
if (-not $NodePath) { $NodePath = Join-Path $remoteHome 'tools/node-24.22.3/node-v24.22.3-win-x64/node.exe' }
$node = (Get-Command $NodePath -CommandType Application -ErrorAction Stop).Source
$listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
if ($listeners.Port -contains 3000) { throw 'Port 3000 is in use. Identify the listening process before starting DevSync.' }

$storePath = Join-Path $remoteHome 'data/store.json'
[IO.Directory]::CreateDirectory((Split-Path -Parent $storePath)) | Out-Null
$previous = @{}
$variables = @('STORE_PATH', 'PORT', 'GITHUB_APP_CLIENT_ID', 'GITHUB_APP_SLUG', 'SMTP_HOST', 'SMTP_PORT', 'SMTP_USER', 'SMTP_PASSWORD', 'SMTP_FROM')
foreach ($name in $variables) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$smtpSettings = Test-Path -LiteralPath (Join-Path $settings 'smtp-settings.json') -PathType Leaf
$smtpKey = Test-Path -LiteralPath (Join-Path $settings 'smtp-key.dpapi') -PathType Leaf
if ($smtpSettings -ne $smtpKey) { throw 'SMTP settings are incomplete. Run scripts/configure-smtp.ps1.' }

Push-Location $repo
try {
    $env:STORE_PATH = $storePath
    $env:PORT = '3000'
    if ($smtpSettings) {
        & (Join-Path $repo 'scripts/start-server.ps1') -NodePath $node
    } else {
        $githubPath = Join-Path $settings 'github-settings.json'
        if (Test-Path -LiteralPath $githubPath -PathType Leaf) {
            $github = Get-Content -LiteralPath $githubPath -Raw | ConvertFrom-Json
            if (-not $env:GITHUB_APP_CLIENT_ID) { $env:GITHUB_APP_CLIENT_ID = [string]$github.clientId }
            if (-not $env:GITHUB_APP_SLUG) { $env:GITHUB_APP_SLUG = [string]$github.appSlug }
        }
        if (-not $env:GITHUB_APP_CLIENT_ID -or -not $env:GITHUB_APP_SLUG) {
            throw 'Configure GitHub or SMTP before starting the remote DevSync backend.'
        }
        foreach ($name in ($variables | Where-Object { $_.StartsWith('SMTP_') })) {
            [Environment]::SetEnvironmentVariable($name, $null, 'Process')
        }
        & $node 'server/index.js'
        if ($LASTEXITCODE -ne 0) { throw 'DevSync backend exited with an error.' }
    }
} finally {
    foreach ($name in $variables) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    Pop-Location
}
