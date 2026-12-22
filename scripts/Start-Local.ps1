# Run from a Windows PowerShell session. Credentials are never stored in files.
[CmdletBinding()]
param(
    [ValidateSet('H2', 'MySQL')]
    [string]$Database = 'H2'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

function New-ApiKey {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
        [BitConverter]::ToString($bytes).Replace('-', '')
    }
    finally { $rng.Dispose() }
}

function Read-SecretText([string]$Prompt) {
    $secure = Read-Host $Prompt -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)
    }
    finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
        $secure.Dispose()
    }
}

$occupied = Get-NetTCPConnection -LocalPort 8082,8083 -State Listen -ErrorAction SilentlyContinue
if ($occupied) {
    throw 'Stop the existing local demo services on ports 8082/8083 before generating new keys.'
}
$localClientId = (Read-SecretText 'Sandbox Client ID').Trim()
$localClientSecret = (Read-SecretText 'Sandbox Client Secret').Trim()
if (-not $localClientId -or -not $localClientSecret) {
    throw 'Sandbox client ID and secret are required.'
}
$dbPassword = $null
if ($Database -eq 'MySQL') {
    $dbPassword = Read-SecretText 'MySQL application password'
    if (-not $dbPassword) { throw 'MySQL application password is required.' }
}

$env:PROVIDER_BIND_ADDRESS = '127.0.0.1'
$env:PROVIDER_PORT = '8083'
$env:PROCESSING_BIND_ADDRESS = '127.0.0.1'
$env:PROCESSING_PORT = '8082'
$env:PAYMENT_INTERNAL_API_KEY = New-ApiKey
$env:PAYPAL_PROVIDER_URL = 'http://127.0.0.1:8083'
$env:PAYPAL_CLIENT_ID = $localClientId
$env:PAYPAL_CLIENT_SECRET = $localClientSecret

try {
    Start-Process powershell.exe -WorkingDirectory "$root\paypal-provider" `
        -ArgumentList '-NoExit', '-Command', '.\mvnw.cmd spring-boot:run'
}
finally {
    Remove-Item Env:PAYPAL_CLIENT_ID, Env:PAYPAL_CLIENT_SECRET -ErrorAction SilentlyContinue
    Remove-Variable localClientId, localClientSecret -ErrorAction SilentlyContinue
}

$env:PAYMENT_MERCHANT_API_KEY = New-ApiKey
if ($Database -eq 'MySQL') {
    $env:PAYMENT_DB_URL = 'jdbc:mysql://127.0.0.1:3306/paypal_portfolio?sslMode=REQUIRED'
    $env:PAYMENT_DB_USER = 'paypal_portfolio_app'
    $env:PAYMENT_DB_PASSWORD = $dbPassword
}
else {
    $env:PAYMENT_DB_URL = 'jdbc:h2:mem:payments;MODE=MySQL;DB_CLOSE_DELAY=-1'
    $env:PAYMENT_DB_USER = 'sa'
    Remove-Item Env:PAYMENT_DB_PASSWORD -ErrorAction SilentlyContinue
}

try {
    Start-Process powershell.exe -WorkingDirectory "$root\payment-processing" `
        -ArgumentList '-NoExit', '-Command', '.\mvnw.cmd spring-boot:run'
}
finally {
    Remove-Item Env:PAYMENT_DB_PASSWORD -ErrorAction SilentlyContinue
    Remove-Variable dbPassword -ErrorAction SilentlyContinue
}

Write-Host "Started two service windows ($Database). Wait for startup, then check both health endpoints."
Write-Host 'Keep this PowerShell session open for its merchant and internal API keys.'
