param(
    [Parameter(Mandatory=$true)][string]$FormatterJar,
    [switch]$Check
)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$jarPath = (Resolve-Path -LiteralPath $FormatterJar).Path
$javaPath = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
Push-Location $repoRoot
try {
    $arguments = @('-jar', $jarPath, '--kotlinlang-style')
    if ($Check) { $arguments += @('--dry-run', '--set-exit-if-changed') }
    & $javaPath @arguments app/src app/build.gradle.kts
    if ($LASTEXITCODE -ne 0) { throw 'Kotlin format check failed.' }
} finally { Pop-Location }
