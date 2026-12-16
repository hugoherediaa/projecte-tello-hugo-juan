param(
    [string]$ConfigDir,
    [string]$Password = "changeit"
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($ConfigDir)) {
    $projectRoot = Split-Path -Parent $PSScriptRoot
    $ConfigDir = Join-Path $projectRoot "config"
}

$ConfigDir = [System.IO.Path]::GetFullPath($ConfigDir)
New-Item -ItemType Directory -Force -Path $ConfigDir | Out-Null

$keytool = $null
if ($env:JAVA_HOME) {
    $keytoolName = if ($env:OS -eq "Windows_NT") { "keytool.exe" } else { "keytool" }
    $candidate = Join-Path (Join-Path $env:JAVA_HOME "bin") $keytoolName
    if (Test-Path -LiteralPath $candidate) {
        $keytool = $candidate
    }
}
if (-not $keytool) {
    $command = Get-Command keytool -ErrorAction SilentlyContinue
    if ($command) {
        $keytool = $command.Source
    }
}
if (-not $keytool) {
    throw "No se encuentra keytool. Instala JDK 21 y anadelo al PATH o define JAVA_HOME."
}

$keystore = Join-Path $ConfigDir "tello-keystore.p12"
$truststore = Join-Path $ConfigDir "client-truststore.p12"
$certificate = Join-Path $ConfigDir "tello-server.cer"

foreach ($file in @($keystore, $truststore, $certificate)) {
    if (Test-Path -LiteralPath $file) {
        Remove-Item -LiteralPath $file -Force
    }
}

function Invoke-Keytool {
    param([string[]]$KeytoolArgs)

    & $keytool @KeytoolArgs
    if ($LASTEXITCODE -ne 0) {
        throw "keytool ha fallado con el codigo de salida $LASTEXITCODE."
    }
}

Invoke-Keytool -KeytoolArgs @(
    "-genkeypair",
    "-alias", "tello",
    "-keyalg", "RSA",
    "-keysize", "2048",
    "-validity", "3650",
    "-dname", "CN=localhost, OU=Development, O=TelloMissionControl, L=Local, ST=Local, C=ES",
    "-ext", "SAN=dns:localhost,ip:127.0.0.1",
    "-storetype", "PKCS12",
    "-keystore", $keystore,
    "-storepass", $Password,
    "-keypass", $Password,
    "-noprompt"
)

Invoke-Keytool -KeytoolArgs @(
    "-exportcert",
    "-alias", "tello",
    "-keystore", $keystore,
    "-storepass", $Password,
    "-rfc",
    "-file", $certificate
)

Invoke-Keytool -KeytoolArgs @(
    "-importcert",
    "-noprompt",
    "-alias", "tello",
    "-file", $certificate,
    "-keystore", $truststore,
    "-storetype", "PKCS12",
    "-storepass", $Password
)

Write-Host "Certificados locales generados en ${ConfigDir}:"
Write-Host "  $keystore"
Write-Host "  $truststore"
Write-Host "  $certificate"
Write-Host "Contrasena usada: $Password"
Write-Host "Si no usas la contrasena por defecto, configura SERVER_TLS_KEYSTORE_PASSWORD y SERVER_TLS_TRUSTSTORE_PASSWORD."
Write-Host "Los ficheros .p12 y .cer de config/ estan ignorados por Git."
