@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"

set "JAR=features\platform\target\platform-0.1.0-SNAPSHOT.jar"
set "URL=http://localhost:8080"
set "SKIP_BUILD=0"
if /i "%~1"=="--skip-build" set "SKIP_BUILD=1"

where java >nul 2>nul
if errorlevel 1 (
  echo [ERROR] 未找到 java。请先安装 JDK 21 并加入 PATH。
  exit /b 1
)
where node >nul 2>nul
if errorlevel 1 (
  echo [ERROR] 未找到 node。请先安装 Node.js 22 并加入 PATH。
  exit /b 1
)
where npm >nul 2>nul
if errorlevel 1 (
  echo [ERROR] 未找到 npm。请先安装 Node.js 22 并加入 PATH。
  exit /b 1
)

if "%SKIP_BUILD%"=="1" goto checkjar

echo [1/3] 构建前端（frontend/dist）...
pushd frontend
if not exist "node_modules" (
  echo     首次运行，安装前端依赖（npm ci）...
  call npm ci --no-audit --no-fund
  if errorlevel 1 (
    popd
    echo [ERROR] 前端依赖安装失败。
    exit /b 1
  )
)
call npm run build
if errorlevel 1 (
  popd
  echo [ERROR] 前端构建失败。
  exit /b 1
)
popd

echo [2/3] 打包后端单制品（含前端静态页）...
call mvnw.cmd -B -DskipTests package -Pwith-frontend
if errorlevel 1 (
  echo [ERROR] 后端打包失败。
  exit /b 1
)

:checkjar
if not exist "%JAR%" (
  echo [ERROR] 未找到 %JAR%，请先不带 --skip-build 运行 start.cmd。
  exit /b 1
)

echo [3/3] 启动服务：%URL%   （按 Ctrl+C 停止）

echo      本地演示登录：账号 u_creator / u_admin / u_ann1 等，默认口令 Demo@1234（可用 --la.demo.default-password 覆盖）
start "" /b powershell -NoProfile -WindowStyle Hidden -Command "Start-Sleep -Seconds 4; Start-Process '%URL%'" >nul 2>nul
java -jar "%JAR%" --server.port=8080 --la.demo.seed-actors=true
endlocal
