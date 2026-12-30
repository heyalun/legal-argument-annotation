. "$PSScriptRoot/Preview-Common.ps1"
# Verify the database before stopping the currently selected service.
Start-PreviewDatabase
if (Test-PreviewPort $apiPort) {
    Stop-PreviewProcess -Name 'main' -Port $apiPort -Legacy
}
& "$PSScriptRoot/Start-Backend.ps1"
