# SPDX-License-Identifier: Apache-2.0
param(
    [string]$LanIp = '',
    [switch]$Stop,
    [switch]$AddFirewallRule
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$laptopHome = Join-Path $env:LOCALAPPDATA 'DevSync/LaptopServer'
$caddyPath = Join-Path $env:LOCALAPPDATA 'DevSync-Remote/tools/caddy-2.11.9/caddy.exe'
$statePath = Join-Path $laptopHome 'processes.json'
$caPath = Join-Path $laptopHome 'tls/pki/authorities/local/root.crt'
$httpsPort = 8443

function Get-TrackedProcess($Record) {
    $process = Get-Process -Id $Record.id -ErrorAction SilentlyContinue
    if ($process -and $process.Path -eq $Record.path -and
        $process.StartTime.ToUniversalTime().Ticks.ToString() -eq $Record.started) {
        return $process
    }
}

function New-ProcessRecord($Process) {
    return @{
        id = $Process.Id
        path = $Process.Path
        started = $Process.StartTime.ToUniversalTime().Ticks.ToString()
    }
}

function Get-LanAddress {
    $physical = @(Get-NetAdapter -Physical | Where-Object Status -eq 'Up')
    $addresses = @(Get-NetIPAddress -AddressFamily IPv4 -AddressState Preferred | Where-Object {
        $_.InterfaceIndex -in $physical.ifIndex -and
        $_.IPAddress -match '^(10\.|172\.(1[6-9]|2\d|3[01])\.|192\.168\.)' -and
        (-not $LanIp -or $_.IPAddress -eq $LanIp)
    })
    if (-not $LanIp) {
        $wifiIndexes = @($physical | Where-Object { [int]$_.NdisPhysicalMedium -in @(1, 9) } | Select-Object -ExpandProperty ifIndex)
        $wifi = @($addresses | Where-Object InterfaceIndex -in $wifiIndexes)
        if ($wifi.Count -gt 0) { $addresses = $wifi }
    }
    if ($addresses.Count -ne 1) {
        throw 'Connect the laptop to Wi-Fi or Ethernet. If multiple LAN addresses exist, specify the laptop private IPv4 with -LanIp.'
    }
    return $addresses[0]
}

function Get-LanSubnet($Address) {
    $bytes = ([Net.IPAddress]$Address.IPAddress).GetAddressBytes()
    $bits = [int]$Address.PrefixLength
    for ($i = 0; $i -lt $bytes.Length; $i++) {
        $used = [Math]::Min(8, [Math]::Max(0, $bits - 8 * $i))
        $mask = 256 - [int][Math]::Pow(2, 8 - $used)
        $bytes[$i] = $bytes[$i] -band $mask
    }
    return (($bytes -join '.') + '/' + $bits)
}

function Read-DevSyncStatus([string]$Url, [string]$Ca = '') {
    $options = @('--noproxy', '*', '--silent', '--fail', '--max-time', '2', $Url)
    if ($Ca) {
        # The private CA has no public revocation service. Keep chain and hostname verification.
        $options += @('--cacert', $Ca, '--ssl-revoke-best-effort')
    }
    $response = & curl.exe @options
    if ($LASTEXITCODE -eq 0) { return ($response | ConvertFrom-Json) }
}

function Wait-DevSync([string]$Url, $Process, [string]$Ca = '') {
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        if ($Process.HasExited) { throw "DevSync process exited. See logs in $laptopHome." }
        if (-not $Ca -or (Test-Path -LiteralPath $Ca -PathType Leaf)) {
            $status = Read-DevSyncStatus $Url $Ca
            if ($status.status -eq 'ok' -and $status.mode -eq 'authenticated') { return $status }
        }
        Start-Sleep -Milliseconds 500
    }
    throw "Timed out checking $Url. See logs in $laptopHome."
}

function Update-AndroidStudioSettings([string]$Url) {
    $settingsPath = Join-Path $repoRoot 'devsync.local.properties'
    $certificatePath = $caPath.Replace('\', '/')
    $settings = "apiBaseUrl=$Url`ncaFile=$certificatePath`n"
    if ((Test-Path -LiteralPath $settingsPath -PathType Leaf) -and
        (Get-Content -LiteralPath $settingsPath -Raw) -ceq $settings) { return }
    [IO.File]::WriteAllText($settingsPath, $settings, [Text.UTF8Encoding]::new($false))
    Write-Host 'Android Studio debug settings updated. Sync Project with Gradle Files before running the app.'
}

if ($Stop -and $AddFirewallRule) { throw 'Choose either -Stop or -AddFirewallRule.' }
[IO.Directory]::CreateDirectory($laptopHome) | Out-Null
$lock = [IO.File]::Open((Join-Path $laptopHome 'operation.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
try {
    $state = $null
    if (Test-Path -LiteralPath $statePath) { $state = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json }
    $trackedCaddy = if ($state) { Get-TrackedProcess $state.caddy }
    $trackedBackend = if ($state) { Get-TrackedProcess $state.backend }

    if ($Stop) {
        foreach ($process in @($trackedCaddy, $trackedBackend)) {
            if ($process) { Stop-Process -InputObject $process; $process.WaitForExit() }
        }
        if ($state) { Remove-Item -LiteralPath $statePath }
        Write-Host 'DevSync laptop server is stopped.'
        return
    }

    $address = Get-LanAddress
    $LanIp = $address.IPAddress
    $subnet = Get-LanSubnet $address
    $siteAddress = "https://${LanIp}:$httpsPort"
    $endpoint = "$siteAddress/"

    if (-not (Test-Path -LiteralPath $caddyPath -PathType Leaf)) {
        if ($AddFirewallRule) { throw 'Start the DevSync laptop server first to install the pinned Caddy runtime.' }
        & (Join-Path $repoRoot 'deploy/windows/install-runtimes.ps1')
    }

    if ($AddFirewallRule) {
        $principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
        if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
            throw 'Run PowerShell as administrator to add the DevSync laptop firewall rule.'
        }
        $ruleName = 'DevSyncLaptopHttps'
        $rule = Get-NetFirewallRule -Name $ruleName -ErrorAction SilentlyContinue
        $scope = @{
            Direction = 'Inbound'
            Action = 'Allow'
            Enabled = 'True'
            Profile = @('Private', 'Public')
            Protocol = 'TCP'
            LocalPort = $httpsPort
            InterfaceAlias = $address.InterfaceAlias
            LocalAddress = $LanIp
            RemoteAddress = $subnet
            Program = $caddyPath
            EdgeTraversalPolicy = 'Block'
            ErrorAction = 'Stop'
        }
        if ($rule) { Set-NetFirewallRule -InputObject $rule @scope | Out-Null }
        else { New-NetFirewallRule -Name $ruleName -DisplayName 'DevSync laptop HTTPS on the local network' @scope | Out-Null }
        Write-Host "Allowed TCP $httpsPort for Caddy on $LanIp from $subnet."
        return
    }

    if ($trackedBackend -and $trackedCaddy -and $state.url -eq $endpoint) {
        $status = Read-DevSyncStatus ($endpoint + 'status') $caPath
        if ($status.status -eq 'ok' -and $status.mode -eq 'authenticated') {
            Update-AndroidStudioSettings $endpoint
            Write-Host "DevSync is already running at $endpoint"
            Write-Host "Android CA: $caPath"
            return
        }
    }
    if ($trackedBackend -or $trackedCaddy) { throw 'Run stop-laptop-server.ps1 before restarting the tracked server.' }

    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    if ($listeners.Port -contains 3000 -or $listeners.Port -contains $httpsPort) {
        throw 'Port 3000 or 8443 is already in use. Stop the confirmed conflicting process before starting DevSync.'
    }

    $storage = (Join-Path $laptopHome 'tls').Replace('\', '/')
    $caddyConfig = @"
{
    admin off
    auto_https disable_redirects
    default_sni $LanIp
    skip_install_trust
    storage file_system {
        root "$storage"
    }
    servers {
        protocols h1 h2
    }
}

$siteAddress {
    bind $LanIp
    tls internal
    @outside not remote_ip $subnet
    respond @outside 403
    reverse_proxy 127.0.0.1:3000
}
"@
    $configPath = Join-Path $laptopHome 'Caddyfile'
    [IO.File]::WriteAllText($configPath, $caddyConfig, [Text.UTF8Encoding]::new($false))
    & $caddyPath validate --adapter caddyfile --config $configPath
    if ($LASTEXITCODE -ne 0) { throw 'Invalid DevSync laptop HTTPS configuration.' }

    $backend = $null
    $caddy = $null
    $savedState = $false
    $previousStore = $env:STORE_PATH
    try {
        $env:STORE_PATH = Join-Path $repoRoot 'server/data/store.json'
        $nodePath = 'node'
        $packagedNode = Join-Path $env:LOCALAPPDATA 'DevSync-Remote/tools/node-24.22.3/node-v24.22.3-win-x64/node.exe'
        if (Test-Path -LiteralPath $packagedNode -PathType Leaf) { $nodePath = $packagedNode }
        $backend = & (Join-Path $PSScriptRoot 'start-server.ps1') -AllowGitHubOnly -NodePath $nodePath -BackgroundLogDirectory $laptopHome
        $backendStatus = Wait-DevSync 'http://127.0.0.1:3000/status' $backend
        if (-not $backendStatus.githubAvailable -and -not $backendStatus.emailAvailable) {
            throw 'DevSync has no sign-in provider configured.'
        }
        $caddy = Start-Process -FilePath $caddyPath -ArgumentList "run --adapter caddyfile --config `"$configPath`"" `
            -RedirectStandardOutput (Join-Path $laptopHome 'https.log') `
            -RedirectStandardError (Join-Path $laptopHome 'https-error.log') -WindowStyle Hidden -PassThru
        $status = Wait-DevSync ($endpoint + 'status') $caddy $caPath
        $record = @{ url = $endpoint; backend = New-ProcessRecord $backend; caddy = New-ProcessRecord $caddy }
        $pending = "$statePath.pending"
        [IO.File]::WriteAllText($pending, ($record | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
        Move-Item -LiteralPath $pending -Destination $statePath -Force
        $savedState = $true
        Update-AndroidStudioSettings $endpoint
        Write-Host "DevSync is running at $endpoint"
        Write-Host "Android CA: $caPath"
        Write-Host "GitHub login: $($status.githubAvailable); email: $($status.emailAvailable)"
    } finally {
        $env:STORE_PATH = $previousStore
        if (-not $savedState) {
            foreach ($process in @($caddy, $backend)) {
                if ($process -and -not $process.HasExited) { Stop-Process -InputObject $process }
            }
        }
    }
} finally {
    $lock.Dispose()
}
