$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$env:TENANT_A_PASSWORD = 'local-demo-password-a'
$env:TENANT_B_PASSWORD = 'local-demo-password-b'
$env:TOKEN_ENCRYPTION_KEY = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA='
$env:HUBSPOT_CLIENT_ID = 'synthetic-client'
$env:HUBSPOT_CLIENT_SECRET = 'synthetic-client-secret'
$env:HUBSPOT_API_BASE = 'http://127.0.0.1:9091'
$env:HUBSPOT_AUTHORIZE_URL = 'http://127.0.0.1:9091/authorize'
$env:HUBSPOT_TOKEN_URL = 'http://127.0.0.1:9091/oauth/v3/token'
$env:HUBSPOT_WEBHOOK_URL = 'http://localhost:8080/webhooks/hubspot'
$env:DB_URL = 'jdbc:h2:file:./data/demo;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE'
$fixture = Start-Process python -ArgumentList 'scripts/mock_hubspot.py' -WindowStyle Hidden -PassThru
try {
    Write-Host 'Local synthetic demo only. Open http://localhost:8080'
    Write-Host 'Sign in as tenant-a with local-demo-password-a'
    Write-Host 'Connect HubSpot uses a local fixture, not a real HubSpot account.'
    & java -jar target/hubspot-crm-integration-service-1.0.0.jar
} finally {
    Stop-Process -Id $fixture.Id -ErrorAction SilentlyContinue
}
