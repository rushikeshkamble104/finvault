$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root
if (-not $env:VAULT_PORT) { $env:VAULT_PORT = "8002" }
$Py = "c:\Users\rushi\Documents\finvault\worker\.venv\Scripts\python.exe"
if (-not (Test-Path $Py)) { $Py = "python" }
& $Py -m uvicorn app.main:app --host 127.0.0.1 --port $env:VAULT_PORT
