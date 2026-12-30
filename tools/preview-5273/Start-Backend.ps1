param([switch]$Check, [switch]$Initialize, [string]$Snapshot, [switch]$Ensure)
. "$PSScriptRoot/Preview-Common.ps1"
$port = if ($Check) { $checkPort } else { $apiPort }
$slot = if ($Check) { 'check' } else { 'main' }
if ($Initialize -and (!$Snapshot -or $Ensure)) { throw 'Use -Initialize with a complete .json.gz snapshot only.' }
if ($Snapshot) {
    if (!$Initialize -or $Snapshot -notlike '*.json.gz') { throw 'Use -Initialize with a .json.gz snapshot.' }
    $Snapshot = (Resolve-Path -LiteralPath $Snapshot).Path
}

function Show-SnapshotProblem {
    & "$PSScriptRoot/Recover-Snapshot.ps1" -Check:$Check
    throw 'Snapshot validation failed. No automatic rollback. Run Recover-Snapshot.ps1 -Interactive.'
}

Start-PreviewDatabase
if (Test-PreviewPort $port) {
    if (!$Ensure) { throw "Port $port is already in use." }
    $state = Get-PreviewHealth $port $slot
    if ($state -notin 'ready','snapshot-invalid','unexpected') {
        # An already-running JVM may be backing off after this database was down.
        $state = Wait-PreviewHealth $port $slot 21
    }
    if ($state -eq 'ready') { Write-Output "Ready $slot $port"; return }
    if ($state -eq 'snapshot-invalid') { Show-SnapshotProblem }
    if ($state -eq 'unexpected') { throw "Unexpected response on $port. Check the service version before restarting." }
    if (Test-PreviewPort $port) {
        Stop-PreviewProcess -Name $slot -Port $port
    }
}

$argsJava = @("-Dpreview.slot=$slot", "-Dpreview.dbPort=$dbPort", ('"-Dpreview.data=' + $dbData + '"'))
if ($Initialize) { $argsJava += @('-Dpreview.initialize=true', ('"-Dpreview.seed=' + $Snapshot + '"')) }
$argsJava += @('-cp', $classPath, 'cn.edu.nju.legalargument.platform.PlatformApplication',
               "--server.port=$port", '--server.address=127.0.0.1')
if ($Initialize) { $argsJava += '--la.demo.seed-actors=true' }
$log = "$runtime/$slot.log"
try {
    $secret = Get-Content -LiteralPath "$dbHome/pg.secret" | ConvertTo-SecureString
    $env:PREVIEW_DB_PASSWORD = ([pscredential]::new('preview',$secret)).GetNetworkCredential().Password
    $proc = Start-Process -FilePath (Get-Command java).Source -ArgumentList $argsJava -WorkingDirectory $runtime -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError "$runtime/$slot.err" -PassThru
} finally {
    Remove-Item Env:PREVIEW_DB_PASSWORD -ErrorAction SilentlyContinue
}
Save-PreviewProcess $proc $slot
$state = Wait-PreviewHealth $port $slot 45 $proc
if ($state -eq 'snapshot-invalid' -or (Select-String -LiteralPath $log -SimpleMatch 'SNAPSHOT_INVALID' -Quiet)) {
    Show-SnapshotProblem
}
if ($state -ne 'ready' -or $proc.HasExited -or
    (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction Stop).OwningProcess -ne $proc.Id) {
    throw "Backend $state. Inspect runtime/$slot.log and runtime/$slot.err."
}
Write-Output "Ready $slot $port process $($proc.Id)"
