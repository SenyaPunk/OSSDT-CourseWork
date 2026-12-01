# SPDX-License-Identifier: Apache-2.0
# One-time setup only. Normal startup uses start-server.ps1 without any prompts.
param(
    [Parameter(Mandatory = $true)][string]$SenderEmail,
    [Parameter(Mandatory = $true)][string]$SmtpLogin,
    [Security.SecureString]$SmtpKey
)
$ErrorActionPreference = 'Stop'
if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) { throw 'This configuration uses Windows DPAPI.' }
if ($SmtpLogin.StartsWith('xsmtpsib-') -or $SmtpLogin -notmatch '^[^\s@<>]+@[^\s@<>]+\.[^\s@<>]+$') {
    throw 'Use the SMTP Login from Brevo, not the SMTP key.'
}
if ($SenderEmail -notmatch '^[^\s@<>]+@[^\s@<>]+\.[^\s@<>]+$' -or $SenderEmail -match '@smtp-brevo\.com$') {
    throw 'Use your verified sender email, not the technical SMTP login.'
}
$ownsKey = $false
if ($null -eq $SmtpKey) {
    $SmtpKey = Read-Host 'Brevo SMTP key (hidden; starts with xsmtpsib-)' -AsSecureString
    $ownsKey = $true
}
$keyPointer = [IntPtr]::Zero
$plainKey = $null
try {
    $keyPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($SmtpKey)
    $plainKey = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($keyPointer)
    if ($plainKey -notmatch '^xsmtpsib-[A-Za-z0-9-]+$') { throw 'Use an SMTP key generated in Brevo SMTP settings, without spaces.' }
    $settingsDirectory = Join-Path $env:LOCALAPPDATA 'DevSync'
    [IO.Directory]::CreateDirectory($settingsDirectory) | Out-Null
    # No explicit encryption key: Windows DPAPI binds this to the current user/computer.
    $encryptedKey = ConvertFrom-SecureString -SecureString $SmtpKey
    $settingsJson = @{ senderEmail = $SenderEmail; smtpLogin = $SmtpLogin } | ConvertTo-Json
    [IO.File]::WriteAllText((Join-Path $settingsDirectory 'smtp-key.dpapi'), $encryptedKey, [Text.Encoding]::UTF8)
    [IO.File]::WriteAllText((Join-Path $settingsDirectory 'smtp-settings.json'), $settingsJson, [Text.Encoding]::UTF8)
    Write-Host 'SMTP configured for this Windows user. Start with ./scripts/start-server.ps1; no credentials will be requested.'
} finally {
    $plainKey = $null
    if ($keyPointer -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($keyPointer) }
    if ($ownsKey) { $SmtpKey.Dispose() }
}
