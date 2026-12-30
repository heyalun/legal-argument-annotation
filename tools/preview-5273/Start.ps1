$ErrorActionPreference='Stop'
$frontend=(Resolve-Path (Join-Path $PSScriptRoot '../../frontend')).Path
if(!(Get-NetTCPConnection -LocalPort 18088 -State Listen -ErrorAction SilentlyContinue)){
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$PSScriptRoot/Start-Backend.ps1"
  if($LASTEXITCODE -ne 0){throw 'Backend startup failed. See runtime/main.log'}
}
if(!(Get-NetTCPConnection -LocalPort 5273 -State Listen -ErrorAction SilentlyContinue)){
  $web=Start-Process -FilePath (Get-Command node).Source -WorkingDirectory $frontend -ArgumentList 'node_modules/vite/bin/vite.js','--mode','preview5273','--host','127.0.0.1','--port','5273','--strictPort' -WindowStyle Hidden -RedirectStandardOutput "$PSScriptRoot/runtime/vite.log" -RedirectStandardError "$PSScriptRoot/runtime/vite.err" -PassThru
  Start-Sleep -Seconds 3
  if($web.HasExited){throw 'Vite startup failed. See runtime/vite.err'}
}
$r=Invoke-WebRequest -UseBasicParsing 'http://127.0.0.1:5273/api/v1/health' -TimeoutSec 10
if($r.StatusCode -ne 200){throw 'Service unavailable'}
Write-Output 'Ready: http://127.0.0.1:5273/#/platform'
