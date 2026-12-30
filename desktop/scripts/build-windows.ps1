$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

Write-Host "Running clean Maven backend build..."
Push-Location (Join-Path $Root "backend")
try {
  .\mvnw.cmd -q clean package -DskipTests
  if ($LASTEXITCODE -ne 0) { throw "Backend Maven build failed (exit $LASTEXITCODE)" }
} finally {
  Pop-Location
}

Write-Host "Building FinVault frontend..."
npm --prefix (Join-Path $Root "frontend") ci
if ($LASTEXITCODE -ne 0) { throw "Frontend npm ci failed (exit $LASTEXITCODE)" }
npm --prefix (Join-Path $Root "frontend") run build
if ($LASTEXITCODE -ne 0) { throw "Frontend build failed (exit $LASTEXITCODE)" }

Write-Host "Installing desktop dependencies & running checks..."
npm --prefix (Join-Path $Root "desktop") install
if ($LASTEXITCODE -ne 0) { throw "Desktop npm install failed (exit $LASTEXITCODE)" }
npm --prefix (Join-Path $Root "desktop") test
if ($LASTEXITCODE -ne 0) { throw "Desktop unit tests failed (exit $LASTEXITCODE)" }

Write-Host "Packaging Windows installer (.exe) and portable build..."
Push-Location (Join-Path $Root "desktop")
try {
  npm run prepare:frontend
  if ($LASTEXITCODE -ne 0) { throw "prepare:frontend failed" }
  npm run prepare:resources
  if ($LASTEXITCODE -ne 0) { throw "prepare:resources failed" }

  $ebArgs = @("electron-builder", "--win", "--config", "electron-builder.yml", "--publish", "never")
  if (-not $env:CSC_LINK -and -not $env:WIN_CSC_LINK) {
    Write-Host "No Windows signing certificate configured; disabling winCodeSign extraction."
    $ebArgs += "--config.win.signAndEditExecutable=false"
  }
  npx @ebArgs
  if ($LASTEXITCODE -ne 0) { throw "electron-builder failed (exit $LASTEXITCODE)" }
} finally {
  Pop-Location
}

Write-Host "Done! Output under desktop\release\"
