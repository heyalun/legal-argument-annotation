$ErrorActionPreference='Stop'
$listener=Get-NetTCPConnection -LocalPort 18088 -State Listen -ErrorAction SilentlyContinue
if($listener){
  $serverId=[int](Get-Content "$PSScriptRoot/runtime/main.pid")
  if($listener.OwningProcess -ne $serverId -or (Get-CimInstance Win32_Process -Filter "ProcessId=$serverId").CommandLine -notlike '*preview.slot=main*PlatformApplication*18088*'){throw 'Unexpected server on port 18088. Restart cancelled.'}
  Stop-Process -Id $serverId
  Start-Sleep -Seconds 2
}
& "$PSScriptRoot/Start-Backend.ps1"
