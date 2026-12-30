param([switch]$Check, [switch]$Interactive)
. "$PSScriptRoot/Preview-Common.ps1"
$slot = if ($Check) { 'check' } else { 'main' }
Start-PreviewDatabase
$tool = 'cn.edu.nju.legalargument.platform.db.SnapshotRecovery'
$info = @(Invoke-PreviewJava $slot $tool @('list'))
$valid = @()
$head = $null
$catalog = $null
$copy = $false
Write-Host ""
Write-Host "快照检查 · $slot 分区（本机时间）"
Write-Host "版本        保存时间               校验结果"
foreach ($line in $info) {
    if ($line -match '^SNAPSHOT ([0-9]+) ([^ ]+) (OK|INVALID)$') {
        $rev = $Matches[1]
        $when = [DateTimeOffset]::Parse($Matches[2]).LocalDateTime.ToString('yyyy-MM-dd HH:mm:ss')
        $result = if ($Matches[3] -eq 'OK') { $valid += $rev; '通过' } else { '损坏或内容不完整' }
        Write-Host ('{0,-11} {1}    {2}' -f $rev,$when,$result)
    } elseif ($line -match "^CATALOG $slot ([0-9]+) ([0-9a-f]{64})$") {
        $head = $Matches[1]
        $catalog = $Matches[2]
    } elseif ($line -eq 'MATCHING_BACKUP latest') { $copy = $true }
}
if (!$head -or !$catalog) { throw '未能核实分区和版本，已停止。' }
if ($valid -contains $head) {
    Write-Host "最新版本 $head 检查通过，无需恢复。"
    return
}
Write-Host "最新版本 $head 校验失败，系统已停止使用该版本。" -ForegroundColor Yellow
if ($copy) {
    Write-Host '找到与最新版本匹配的本机完整备份。建议输入 latest，优先保留这次保存。' -ForegroundColor Green
    $valid += 'latest'
}
if (!$valid.Count) { throw '没有可核实的恢复来源。请保留原库，在独立空库验证其他完整备份。' }
if (!$Interactive) {
    Write-Host '本次只做检查。如需恢复，请双击同目录下的「检查与恢复快照.cmd」。测试分区请加 -Check -Interactive。'
    return
}
Write-Host '选择较早的版本后，该版本之后保存的任务、标注和学生作答将不在当前页面中显示。'
Write-Host '恢复前会归档原有快照和当前备份。恢复将新增一个版本，保留损坏记录。'
$choice = (Read-Host '输入上方校验通过的版本号或可用的 latest，直接回车取消').Trim().ToLowerInvariant()
if (!$choice) { Write-Host '已取消，未写入。'; return }
if ($valid -notcontains $choice) { throw '该版本未通过检查，未写入。' }
$confirmation = "RESTORE $slot $choice"
if ((Read-Host "确认从 $choice 恢复到 $slot 分区？请输入 $confirmation") -cne $confirmation) {
    Write-Host '已取消，未写入。'
    return
}
$outputLines = @(Invoke-PreviewJava $slot $tool @('restore',$head,$choice,$catalog))
$line = $outputLines | Where-Object { $_ -like "RECOVERED $slot *" } | Select-Object -Last 1
if ($line -notmatch "^RECOVERED $slot ([0-9]+) (.+)$") { throw '请重新执行快照检查以核实结果，切勿重复写入。' }
Write-Host "已恢复为第 $($Matches[1]) 版并读回校验。归档目录为 runtime\$($Matches[2])。" -ForegroundColor Green
Write-Host '请运行「启动系统.cmd」，重新登录并核对最近的任务和作答。'
