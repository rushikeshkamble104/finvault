$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Write-Host "Building FinVault frontend..."
npm --prefix (Join-Path $Root "frontend") ci
npm --prefix (Join-Path $Root "frontend") run build
Write-Host "Installing desktop dependencies..."
npm --prefix (Join-Path $Root "desktop") install
Write-Host "Packaging Windows installer (.exe) and portable build..."
npm --prefix (Join-Path $Root "desktop") run dist:win
Write-Host "Done! Output under desktop\release\"
