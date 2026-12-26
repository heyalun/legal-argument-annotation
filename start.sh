#!/usr/bin/env bash
# 一键本地运行：构建前端 → 打包含前端静态页的单 jar → 启动 http://localhost:8080
set -euo pipefail
cd "$(dirname "$0")"

JAR="features/platform/target/platform-0.1.0-SNAPSHOT.jar"
URL="http://localhost:8080"
SKIP_BUILD=0
if [ "${1:-}" = "--skip-build" ]; then SKIP_BUILD=1; fi

for cmd in java node npm; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "[ERROR] 未找到 $cmd，请先安装 JDK 21 与 Node.js 22 并加入 PATH。" >&2
    exit 1
  fi
done

if [ "$SKIP_BUILD" -eq 0 ]; then
  echo "[1/3] 构建前端（frontend/dist）..."
  (
    cd frontend
    if [ ! -d node_modules ]; then
      echo "    首次运行，安装前端依赖（npm ci）..."
      npm ci --no-audit --no-fund
    fi
    npm run build
  )
  echo "[2/3] 打包后端单制品（含前端静态页）..."
  bash ./mvnw -B -DskipTests package -Pwith-frontend
fi

if [ ! -f "$JAR" ]; then
  echo "[ERROR] 未找到 $JAR，请先不带 --skip-build 运行 ./start.sh。" >&2
  exit 1
fi

echo "[3/3] 启动服务：$URL   （按 Ctrl+C 停止）"
echo "      本地演示登录：账号 u_creator / u_admin / u_ann1 等，默认口令 Demo@1234（可用 --la.demo.default-password 或环境变量覆盖）"
(
  sleep 4
  if command -v xdg-open >/dev/null 2>&1; then xdg-open "$URL" >/dev/null 2>&1 || true
  elif command -v open >/dev/null 2>&1; then open "$URL" >/dev/null 2>&1 || true
  fi
) &
exec java -jar "$JAR" --server.port=8080 --la.demo.seed-actors=true
