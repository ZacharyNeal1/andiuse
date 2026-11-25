<#
.SYNOPSIS
    Creates the Google Play upload key and the gitignored keystore.properties
    that app/build.gradle.kts reads for the release build.

.DESCRIPTION
    Play App Signing means this key is only the *upload* key; Google holds the
    real app signing key. If the upload key is lost you can reset it in Play
    Console, but you still need this file to publish. Back it up.

    Re-running without -Force is refused so an existing upload key is never
    silently replaced.

.EXAMPLE
    ./scripts/create-upload-keystore.ps1
#>
[CmdletBinding()]
param(
    [string]$Alias = "andiuse-upload",
    [string]$DistinguishedName = "CN=Andiuse, O=Andiuse, C=US",
    [int]$ValidityDays = 10000,
    [switch]$Force
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$keystoreDir = Join-Path $root "keystore"
$keystorePath = Join-Path $keystoreDir "upload.jks"
$propertiesPath = Join-Path $root "keystore.properties"

if ((Test-Path $keystorePath) -and -not $Force) {
    throw "keystore/upload.jks already exists. Re-run with -Force only if you intend to replace the upload key."
}

if (-not (Get-Command keytool -ErrorAction SilentlyContinue)) {
    throw "keytool not found on PATH. Install a JDK (17 is what this project builds with) or run from Android Studio's terminal."
}

New-Item -ItemType Directory -Force -Path $keystoreDir | Out-Null

# 32 characters from an unambiguous alphabet: no shell-quoting surprises.
$alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
$bytes = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$password = -join ($bytes | ForEach-Object { $alphabet[$_ % $alphabet.Length] })

& keytool -genkeypair -v `
    -keystore $keystorePath `
    -alias $Alias `
    -keyalg RSA -keysize 4096 `
    -validity $ValidityDays `
    -storetype PKCS12 `
    -storepass $password -keypass $password `
    -dname $DistinguishedName
if ($LASTEXITCODE -ne 0) { throw "keytool failed with exit code $LASTEXITCODE" }

# Written as ASCII so Gradle's Properties.load never sees a BOM.
$properties = @"
# Google Play upload key. NEVER commit this file and never share it.
# storeFile is resolved relative to the repository root (app/).
storeFile=keystore/upload.jks
storePassword=$password
keyAlias=$Alias
keyPassword=$password
"@
Set-Content -Path $propertiesPath -Value $properties -Encoding ASCII

Write-Host ""
Write-Host "Upload key created."
Write-Host "  keystore:            keystore/upload.jks"
Write-Host "  credentials:         keystore.properties"
Write-Host "  validity:            $ValidityDays days"
Write-Host ""
Write-Host "Both paths are gitignored. Copy both files to password-managed backup"
Write-Host "(and to a second machine) before your first upload. Losing them means"
Write-Host "resetting the upload key in Play Console."
