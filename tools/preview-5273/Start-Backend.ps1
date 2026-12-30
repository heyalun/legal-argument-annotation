param([switch]$Check,[switch]$Initialize,[string]$Snapshot)
$ErrorActionPreference='Stop'
if($Initialize -and !$Snapshot){throw 'Specify the complete .json.gz snapshot for initial import.'}
if($Snapshot){
 if(!$Initialize -or $Snapshot -notlike '*.json.gz'){throw 'Use -Initialize with a .json.gz snapshot.'}
 $Snapshot=(Resolve-Path -LiteralPath $Snapshot).Path
}
$runtime=Join-Path $PSScriptRoot 'runtime'
$dbHome=Join-Path $env:LOCALAPPDATA 'NJU-Legal-5273'
$port=if($Check){18089}else{18088}
$slot=if($Check){'check'}else{'main'}
if ($env:FORMAL_DB_URL -or $env:TEACHING_DB_URL) {throw 'Do not use deployment databases in this preview.'}
$build=(Get-Content -LiteralPath "$runtime/build.txt" -Raw).Trim()
if ($build -notmatch '^build-[0-9a-f]{32}$' -or !(Test-Path "$runtime/$build/classes/cn/edu/nju/legalargument/platform/db/DurablePreview.class")) {
  throw 'Build the local preview first.'
}
Set-Location $dbHome
if(!(Test-Path 'pgdata/PG_VERSION')){throw 'PostgreSQL data directory missing. No new database was created.'}
& .\pg\bin\pg_ctl.exe -D pgdata status | Out-Null
if($LASTEXITCODE -ne 0){
  & .\pg\bin\pg_ctl.exe -D pgdata -l postgres.log -w start
  if($LASTEXITCODE -ne 0){throw 'PostgreSQL startup failed'}
}
Set-Location $runtime
if(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue){throw "Port $port already in use"}
$secret=Get-Content "$dbHome/pg.secret" | ConvertTo-SecureString
$env:PREVIEW_DB_PASSWORD=([pscredential]::new('preview',$secret)).GetNetworkCredential().Password
$argsJava=@("-Dpreview.slot=$slot")
if($Initialize){$argsJava+='-Dpreview.initialize=true'}
if($Snapshot){$argsJava+=('"-Dpreview.seed='+$Snapshot+'"')}
$argsJava+=@('-cp',"$build/classes;$build/BOOT-INF/classes;$build/BOOT-INF/lib/*",'cn.edu.nju.legalargument.platform.PlatformApplication',"--server.port=$port",'--server.address=127.0.0.1')
if($Initialize){$argsJava+='--la.demo.seed-actors=true'}
try{
 $proc=Start-Process -FilePath (Get-Command java).Source -ArgumentList $argsJava -WindowStyle Hidden -RedirectStandardOutput "$slot.log" -RedirectStandardError "$slot.err" -PassThru
}finally{Remove-Item Env:PREVIEW_DB_PASSWORD}

for($i=0;$i -lt 50;$i++){
 Start-Sleep -Milliseconds 500
 if($proc.HasExited){Get-Content "$slot.log" -Tail 40 | Select-String 'Caused by|Exception|Error';Get-Content "$slot.err" -Tail 3;throw 'Startup failed'}
 if(Select-String -Path "$slot.log" -Pattern 'DURABLE_READY' -Quiet){
   if((Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue).OwningProcess -eq $proc.Id){
     $proc.Id | Set-Content "$slot.pid"
     Write-Output "Ready $slot $port process $($proc.Id)"
     exit 0
   }
 }
}
throw 'Database startup timeout'
