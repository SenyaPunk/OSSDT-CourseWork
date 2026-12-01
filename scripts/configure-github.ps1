# SPDX-License-Identifier: Apache-2.0
param(
    [Parameter(Mandatory = $true)][ValidatePattern('^[A-Za-z0-9.]{8,80}$')][string]$ClientId,
    [Parameter(Mandatory = $true)][ValidatePattern('^[a-z0-9]+(?:-[a-z0-9]+)*$')][string]$AppSlug
)
$ErrorActionPreference = 'Stop'
if ($AppSlug.Length -gt 100) { throw 'GitHub App slug is too long.' }
$settingsDirectory = Join-Path $env:LOCALAPPDATA 'DevSync'
[IO.Directory]::CreateDirectory($settingsDirectory) | Out-Null
$settingsPath = Join-Path $settingsDirectory 'github-settings.json'
$settings = @{ clientId = $ClientId; appSlug = $AppSlug } | ConvertTo-Json
[IO.File]::WriteAllText($settingsPath, $settings, [Text.UTF8Encoding]::new($false))
Write-Host 'GitHub App settings saved. Restart DevSync to apply them.'
