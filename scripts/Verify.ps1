# Force isolated automated tests even when the calling session is configured for MySQL.
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$variables = @(
    'PAYMENT_DB_URL', 'PAYMENT_DB_USER', 'PAYMENT_DB_PASSWORD',
    'SPRING_DATASOURCE_URL', 'SPRING_DATASOURCE_USERNAME', 'SPRING_DATASOURCE_PASSWORD',
    'PAYPAL_CLIENT_ID', 'PAYPAL_CLIENT_SECRET',
    'PAYMENT_INTERNAL_API_KEY', 'PAYMENT_MERCHANT_API_KEY', 'PAYPAL_PROVIDER_URL'
)
$saved = @{}
foreach ($name in $variables) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
try {
    foreach ($name in $variables) { Remove-Item "Env:$name" -ErrorAction SilentlyContinue }
    $env:PAYMENT_DB_URL = 'jdbc:h2:mem:payments;MODE=MySQL;DB_CLOSE_DELAY=-1'
    $env:PAYMENT_DB_USER = 'sa'
    foreach ($module in @('paypal-provider','payment-processing')) {
        Push-Location (Join-Path $root $module)
        try {
            Write-Host "=== Building and testing $module ===" -ForegroundColor Cyan
            & .\mvnw.cmd -B -ntp clean verify
            if ($LASTEXITCODE -ne 0) { throw "$module build failed." }
        }
        finally { Pop-Location }
    }
    Write-Host 'Both modules built and verified.' -ForegroundColor Green
}
finally {
    foreach ($name in $variables) {
        [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process')
    }
}
