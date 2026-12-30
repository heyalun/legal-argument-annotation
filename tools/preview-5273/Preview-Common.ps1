# Shared by Windows PowerShell 5.1 launch and offline maintenance.
$ErrorActionPreference = 'Stop'
$runtime = Join-Path $PSScriptRoot 'runtime'
$dbHome = Join-Path $env:LOCALAPPDATA 'NJU-Legal-5273'
$dbData = Join-Path $dbHome 'pgdata'
$dbPort = 55473
$apiPort = 18088
$checkPort = 18089
$webPort = 5273
$frontend = Join-Path $PSScriptRoot '../../frontend'
if ($env:FORMAL_DB_URL -or $env:TEACHING_DB_URL) {
    throw 'Do not use deployment databases in this preview.'
}
$build = (Get-Content -LiteralPath "$runtime/build.txt" -Raw).Trim()
if ($build -notmatch '^build-[0-9a-f]{32}$') { throw 'Invalid preview build. Run Build.ps1.' }
$classPath = "$build/classes;$build/BOOT-INF/classes;$build/BOOT-INF/lib/*"
foreach ($class in 'DurablePreview','PreviewDatabase','SnapshotRecovery') {
    if (!(Test-Path -LiteralPath "$runtime/$build/classes/cn/edu/nju/legalargument/platform/db/$class.class")) {
        throw 'Update the preview with Build.ps1 first.'
    }
}

function Test-PreviewPort([int]$Port) {
    return [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $Port
}

function Invoke-PreviewJava([string]$Slot, [string]$MainClass, [string[]]$Arguments) {
    Push-Location -LiteralPath $runtime
    try {
        $secret = Get-Content -LiteralPath "$dbHome/pg.secret" | ConvertTo-SecureString
        $env:PREVIEW_DB_PASSWORD = ([pscredential]::new('preview',$secret)).GetNetworkCredential().Password
        & java "-Dpreview.slot=$Slot" "-Dpreview.dbPort=$dbPort" "-Dpreview.data=$dbData" -cp $classPath $MainClass @Arguments
        if ($LASTEXITCODE -ne 0) { throw "Preview check failed ($MainClass)" }
    } finally {
        Remove-Item Env:PREVIEW_DB_PASSWORD -ErrorAction SilentlyContinue
        Pop-Location
    }
}

function Start-PreviewDatabase {
    $control = Join-Path $dbHome 'pg/bin/pg_ctl.exe'
    foreach ($file in $control,"$dbData/PG_VERSION","$dbHome/pg.secret") {
        if (!(Test-Path -LiteralPath $file -PathType Leaf)) {
            throw "Missing $file. No new database was created."
        }
    }
    & $control -D $dbData status | Out-Null
    if ($LASTEXITCODE -ne 0) {
        if ($LASTEXITCODE -ne 3 -or (Test-PreviewPort $dbPort)) {
            throw 'Cannot identify the PostgreSQL listener. No cluster was stopped or replaced.'
        }
        & $control -D $dbData -l "$dbHome/postgres.log" -w -t 40 start
        if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL startup failed. Inspect postgres.log.' }
    }
    $info = Get-Content -LiteralPath "$dbData/postmaster.pid" -TotalCount 4
    if ($info.Count -ne 4 -or $info[3] -ne "$dbPort" -or
        [IO.Path]::GetFullPath($info[1]) -ne [IO.Path]::GetFullPath($dbData)) {
        throw 'Unexpected PostgreSQL port or directory.'
    }
    Invoke-PreviewJava 'main' 'cn.edu.nju.legalargument.platform.db.PreviewDatabase' @()
}

function Get-PreviewHttp([int]$Port, [string]$Path) {
    # Inspect error responses as well as 200. Never redirect a local probe elsewhere.
    $request = [Net.HttpWebRequest]::Create("http://127.0.0.1:$Port$Path")
    $request.Proxy = $null
    $request.AllowAutoRedirect = $false
    $request.Timeout = 2500
    $request.ReadWriteTimeout = 2500
    $response = $null
    try {
        try { $response = $request.GetResponse() }
        catch [Net.WebException] { $response = $_.Exception.Response }
        if (!$response) { return $null }
        $reader = [IO.StreamReader]::new($response.GetResponseStream(), [Text.Encoding]::UTF8)
        try {
            return [pscustomobject]@{
                Http = [int]$response.StatusCode
                State = $response.Headers['X-Preview-State']
                Slot = $response.Headers['X-Preview-Store']
                Text = $reader.ReadToEnd()
            }
        } finally { $reader.Dispose() }
    } catch { return $null }
    finally { if ($response) { $response.Dispose() } }
}

function Get-PreviewHealth([int]$Port, [string]$Slot) {
    $r = Get-PreviewHttp $Port '/api/v1/health'
    if (!$r) { return 'unreachable' }
    if ($r.Slot -ne $Slot) { return 'unexpected' }
    if ($r.Http -eq 503 -and $r.State -eq 'snapshot-invalid') { return 'snapshot-invalid' }
    if ($r.Http -eq 503 -and $r.State -eq 'reconnecting') { return 'reconnecting' }
    if ($r.Http -eq 200 -and $r.State -eq 'ready') {
        try {
            $data = $r.Text | ConvertFrom-Json
            if ($data.status -eq 'UP' -and $data.components.authentication -eq 'SESSION') { return 'ready' }
        } catch { return 'unexpected' }
    }
    return 'unexpected'
}

function Wait-PreviewHealth([int]$Port, [string]$Slot, [int]$Seconds, $Process = $null) {
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    do {
        if ($Process -and $Process.HasExited) { return 'exited' }
        $state = Get-PreviewHealth $Port $Slot
        if ($state -in 'ready','snapshot-invalid') { return $state }
        Start-Sleep -Milliseconds 700
    } while ([DateTime]::UtcNow -lt $deadline)
    return $state
}

function Save-PreviewProcess($Process, [string]$Name) {
    $Process.Id | Set-Content -LiteralPath "$runtime/$Name.pid" -Encoding Ascii
    $Process.StartTime.ToUniversalTime().Ticks | Set-Content -LiteralPath "$runtime/$Name.started" -Encoding Ascii
}

function Stop-PreviewProcess([string]$Name, [int]$Port, [switch]$Legacy) {
    $file = "$runtime/$Name.pid"
    if (!(Test-Path -LiteralPath $file)) { throw "Unrecognized listener on $Port. Left running." }
    $ownerId = [int](Get-Content -LiteralPath $file)
    $listener = @(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction Stop)
    $process = Get-Process -Id $ownerId
    $command = (Get-CimInstance Win32_Process -Filter "ProcessId=$ownerId").CommandLine
    $matchesCommand = if ($Name -eq 'vite') {
        $process.ProcessName -eq 'node' -and $command -like "*vite/bin/vite.js*--mode preview5273*--port $Port --strictPort*"
    } else {
        $process.ProcessName -eq 'java' -and $command -like "*-Dpreview.slot=$Name*cn.edu.nju.legalargument.platform.PlatformApplication*--server.port=$Port --server.address=127.0.0.1*"
    }
    $stamp = "$runtime/$Name.started"
    $sameStart = if (Test-Path -LiteralPath $stamp) {
        [long](Get-Content -LiteralPath $stamp) -eq $process.StartTime.ToUniversalTime().Ticks
    } else {
        $Legacy -and $Name -eq 'main' -and (Select-String -LiteralPath "$runtime/main.log" -SimpleMatch " $ownerId --- " -Quiet)
    }
    if (!$sameStart -or !$matchesCommand -or $listener.Count -ne 1 -or $listener[0].OwningProcess -ne $ownerId) {
        throw "Unrecognized listener on $Port. Left running."
    }
    Stop-Process -InputObject $process -ErrorAction Stop
    if (!$process.WaitForExit(10000) -or (Test-PreviewPort $Port)) { throw "Port $Port still in use." }
}
