. "$PSScriptRoot/Preview-Common.ps1"
& "$PSScriptRoot/Start-Backend.ps1" -Ensure

function Test-PreviewPage {
    $page = Get-PreviewHttp $webPort '/'
    if (!$page -or $page.Http -ne 200 -or $page.Text -notmatch 'id="root"' -or
        $page.Text -notmatch '/src/main.tsx' -or $page.Text -notmatch '/@vite/client') { return $false }
    $module = Get-PreviewHttp $webPort '/src/main.tsx'
    if (!$module -or $module.Http -ne 200 -or $module.Text -notmatch 'createRoot') { return $false }
    return (Get-PreviewHealth $webPort 'main') -eq 'ready'
}

if ((Test-PreviewPort $webPort) -and !(Test-PreviewPage)) {
    Start-Sleep -Seconds 2
    if ((Test-PreviewPort $webPort) -and !(Test-PreviewPage)) {
        # A broken database or backend cannot be repaired by terminating the page.
        if ((Get-PreviewHealth $apiPort 'main') -ne 'ready') { throw 'Backend health changed. Vite was left running.' }
        Stop-PreviewProcess -Name 'vite' -Port $webPort
    }
}
if (!(Test-PreviewPort $webPort)) {
    if (!(Test-Path -LiteralPath "$frontend/node_modules/vite/bin/vite.js")) {
        throw 'Vite is missing. Install frontend dependencies first.'
    }
    $arguments = @('node_modules/vite/bin/vite.js','--mode','preview5273','--host','127.0.0.1','--port',"$webPort",'--strictPort')
    $web = Start-Process -FilePath (Get-Command node).Source -WorkingDirectory $frontend -ArgumentList $arguments -WindowStyle Hidden -RedirectStandardOutput "$runtime/vite.log" -RedirectStandardError "$runtime/vite.err" -PassThru
    Save-PreviewProcess $web 'vite'
    $deadline = [DateTime]::UtcNow.AddSeconds(35)
    do {
        Start-Sleep -Milliseconds 550
        if ($web.HasExited) { throw 'Vite startup failed. Inspect runtime/vite.err.' }
        if ((Test-PreviewPort $webPort) -and (Test-PreviewPage)) { break }
    } while ([DateTime]::UtcNow -lt $deadline)
}
if (!(Test-PreviewPage)) { throw 'Page or /api proxy not ready. Inspect runtime/vite.log and runtime/vite.err.' }
Write-Output "Ready: http://127.0.0.1:$webPort/#/platform"
