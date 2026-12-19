# frontend — TypeScript 浏览器端（SVG 渲染）

- 技术基线：TypeScript + SVG（设计 V5.0 §2.4）；开发端口 5173，`/api` 代理到后端 8080。
- 目录：`src/features/<platform|input|proposition|relation-render>/` 按域放组件与页面；各域只改自己的子目录（`AGENTS.md` §3）。
- 现状（骨架）：React + Vite 最小外壳，只做两域入口与 `/api/v1/health` 连通性探测。
- 命令：`npm install` → `npm run dev`；构建 `npm run build`（产物 `frontend/dist/`，`node_modules/`、`dist/` 不提交）。
