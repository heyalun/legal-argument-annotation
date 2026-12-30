$ErrorActionPreference = 'Stop'
$target = Join-Path $PSScriptRoot '../../features/platform/target'
$jars = @(Get-ChildItem -LiteralPath $target -Filter 'platform-*.jar' -File)
if ($jars.Count -ne 1) { throw 'Build a single platform jar with mvnw.cmd -DskipTests package first.' }
$runtime = Join-Path $PSScriptRoot 'runtime'
$build = 'build-' + [Guid]::NewGuid().ToString('N')
$dir = New-Item -ItemType Directory -Path (Join-Path $runtime $build) -Force
Push-Location $dir.FullName
try {
    & jar xf $jars[0].FullName BOOT-INF
    if ($LASTEXITCODE -ne 0 -or !(Test-Path 'BOOT-INF/classes')) { throw 'Failed to extract the Spring Boot jar.' }
    $sources = (Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.java' -File).FullName
    & javac --release 21 -encoding UTF-8 -parameters -cp 'BOOT-INF/classes;BOOT-INF/lib/*' -d classes $sources
    if ($LASTEXITCODE -ne 0) { throw 'Preview compilation failed. Active build unchanged.' }
    Set-Content -LiteralPath (Join-Path $runtime 'build.txt') -Value $build -Encoding Ascii
    Write-Output "Ready: $build"
} finally {
    Pop-Location
}
