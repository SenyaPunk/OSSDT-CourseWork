# SPDX-License-Identifier: Apache-2.0
param(
    [Parameter(Mandatory = $true)][string]$PublicIp,
    [string[]]$AllowedClientIp = @(),
    [string]$CaddyPath = '',
    [switch]$ValidateOnly
)
$ErrorActionPreference = 'Stop'

function Read-Ipv4([string]$Value) {
    $address = $null
    if (-not [Net.IPAddress]::TryParse($Value, [ref]$address) -or
        $address.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork -or
        $Value -cne $address.ToString()) {
        throw 'Use an IPv4 address in dotted decimal notation.'
    }
    return $address.GetAddressBytes()
}

$bytes = @(Read-Ipv4 $PublicIp)
if ($bytes[0] -in @(0, 10, 127) -or $bytes[0] -ge 224 -or
    ($bytes[0] -eq 100 -and $bytes[1] -in (64..127)) -or
    ($bytes[0] -eq 169 -and $bytes[1] -eq 254) -or
    ($bytes[0] -eq 172 -and $bytes[1] -in (16..31)) -or
    ($bytes[0] -eq 192 -and $bytes[1] -eq 168)) {
    throw 'Use the server public IPv4 address for its HTTPS certificate.'
}
foreach ($client in $AllowedClientIp) { Read-Ipv4 $client | Out-Null }

$remoteHome = Join-Path $env:LOCALAPPDATA 'DevSync-Remote'
if (-not $CaddyPath) { $CaddyPath = Join-Path $remoteHome 'tools/caddy-2.11.9/caddy.exe' }
$caddy = (Get-Command $CaddyPath -CommandType Application -ErrorAction Stop).Source

if (-not $ValidateOnly) {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    if ($listeners.Port -contains 443) { throw 'Port 443 is in use. Identify the listener before starting the HTTPS proxy.' }
    $status = Invoke-RestMethod -Uri 'http://127.0.0.1:3000/status' -TimeoutSec 4
    if ($status.status -ne 'ok' -or $status.mode -ne 'authenticated' -or
        (-not $status.githubAvailable -and -not $status.emailAvailable)) {
        throw 'Start the DevSync backend with GitHub or SMTP enabled before starting HTTPS.'
    }
    if ($AllowedClientIp.Count -eq 0) {
        $storePath = Join-Path $remoteHome 'data/store.json'
        $hasOwner = $false
        if (Test-Path -LiteralPath $storePath -PathType Leaf) {
            $store = Get-Content -LiteralPath $storePath -Raw | ConvertFrom-Json
            $owners = @($store.users | Where-Object { $_.verified -eq $true } | ForEach-Object { $_.id })
            $hasOwner = [bool]($store.memberships | Where-Object { $_.role -eq 'admin' -and $_.userId -in $owners } | Select-Object -First 1)
        }
        if (-not $hasOwner) { throw 'Use -AllowedClientIp for the first workspace setup. Unrestricted HTTPS requires a verified admin in this store.' }
    }
}

$tlsStore = Join-Path $remoteHome 'tls'
[IO.Directory]::CreateDirectory($tlsStore) | Out-Null
$configPath = Join-Path $remoteHome ('Caddyfile.' + [Guid]::NewGuid().ToString('N'))
$previousIp = $env:DEVSYNC_REMOTE_PUBLIC_IP
$previousStorage = $env:DEVSYNC_REMOTE_TLS_STORAGE
try {
    $env:DEVSYNC_REMOTE_PUBLIC_IP = $PublicIp
    $env:DEVSYNC_REMOTE_TLS_STORAGE = $tlsStore.Replace('\', '/')
    $config = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'Caddyfile.template') -Raw
    if ($AllowedClientIp.Count -gt 0) {
        $clientIps = (@('127.0.0.1', '::1') + $AllowedClientIp | Select-Object -Unique) -join ' '
        $rule = "@outsideTest not remote_ip $clientIps`n`trespond @outsideTest 403"
        $config = $config.Replace('# DEVSYNC_CLIENT_ALLOWLIST', $rule)
    }
    [IO.File]::WriteAllText($configPath, $config, [Text.UTF8Encoding]::new($false))
    if ($ValidateOnly) {
        & $caddy validate --adapter caddyfile --config $configPath
    } else {
        Write-Host "Starting HTTPS on https://$PublicIp/. Wait for Caddy to obtain the trusted certificate."
        & $caddy run --adapter caddyfile --config $configPath
    }
    if ($LASTEXITCODE -ne 0) { throw 'Caddy exited with an error.' }
} finally {
    $env:DEVSYNC_REMOTE_PUBLIC_IP = $previousIp
    $env:DEVSYNC_REMOTE_TLS_STORAGE = $previousStorage
    if (Test-Path -LiteralPath $configPath) { Remove-Item -LiteralPath $configPath }
}
