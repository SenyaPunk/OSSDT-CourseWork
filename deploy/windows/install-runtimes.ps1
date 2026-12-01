# SPDX-License-Identifier: Apache-2.0
$ErrorActionPreference = 'Stop'
$architecture = $env:PROCESSOR_ARCHITEW6432
if (-not $architecture) { $architecture = $env:PROCESSOR_ARCHITECTURE }
if ($architecture -ne 'AMD64') { throw 'This installer requires Windows x64.' }

$tools = Join-Path $env:LOCALAPPDATA 'DevSync-Remote/tools'
[IO.Directory]::CreateDirectory($tools) | Out-Null

function Install-Runtime($Name, $Url, $Sha256, $Executable) {
    $destination = Join-Path $tools $Name
    $installed = Join-Path $destination $Executable
    if (Test-Path -LiteralPath $installed -PathType Leaf) {
        Write-Host "$Name is already installed."
        return
    }
    if (Test-Path -LiteralPath $destination) {
        throw "Incomplete runtime directory: $destination. Inspect it before trying again."
    }

    $download = Join-Path $tools ('.download-' + [Guid]::NewGuid().ToString('N'))
    [IO.Directory]::CreateDirectory($download) | Out-Null
    $archive = Join-Path $download 'runtime.zip'
    $staged = Join-Path $download 'expanded'
    try {
        Write-Host "Downloading $Name from its official release..."
        Invoke-WebRequest -UseBasicParsing -Uri $Url -OutFile $archive -TimeoutSec 180
        if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $Sha256) {
            throw "$Name archive SHA-256 does not match the pinned release."
        }
        Expand-Archive -LiteralPath $archive -DestinationPath $staged
        if (-not (Test-Path -LiteralPath (Join-Path $staged $Executable) -PathType Leaf)) {
            throw "The verified $Name archive has an unexpected directory layout."
        }
        Move-Item -LiteralPath $staged -Destination $destination
        Write-Host "$Name installed under $destination."
    } finally {
        # Delete only the archive created by this run. A failed expansion is left for inspection.
        if (Test-Path -LiteralPath $archive) { Remove-Item -LiteralPath $archive }
        if (-not (Get-ChildItem -LiteralPath $download -Force)) { Remove-Item -LiteralPath $download }
    }
}

Install-Runtime 'node-24.22.3' `
    'https://nodejs.org/dist/v24.22.3/node-v24.22.3-win-x64.zip' `
    'e612af99f626ab415ea225af6bce5c971feb448cb5cae250bb1c3fa50c5f7d9f' `
    'node-v24.22.3-win-x64/node.exe'
Install-Runtime 'caddy-2.11.9' `
    'https://github.com/caddyserver/caddy/releases/download/v2.11.9/caddy_2.11.9_windows_amd64.zip' `
    'ad93112d335ee687100c4c9f11bced16ca590377976b7fe7883882b9e797e472' `
    'caddy.exe'
