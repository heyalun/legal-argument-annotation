# frontend — TypeScript 浏览器端（SVG 渲染）

- 技术基线：TypeScript + SVG（设计 V5.0 §2.4）；开发端口 5173，`/api` 代理到后端 8080。
- 目录：`src/features/<platform|input|proposition|relation-render>/` 按域放组件与页面；各域只改自己的子目录（`AGENTS.md` §3）。
- 现状（平台端页面骨架）：React + Vite 最小外壳 + 轻量哈希路由（无新增依赖），平台域已接通任务配置、工作项概览、通知、审计等现有 `/api/v1/annotation` 只读/命令路由；输入、命题、关系、图示、导出与教学页面为占位，由对应域 owner 替换。

## 路由表（平台端骨架，`src/App.tsx`）

哈希路由（如 `#/platform/tasks`），单制品静态托管无需服务端回退：

| 路由 | 页面 | 归属 / 说明 |
|---|---|---|
| `#/platform` | 平台总览 | 甲：流程入口与平台支撑入口 |
| `#/platform/tasks` | 任务列表 | 甲：服务端任务列表（`GET /tasks`）+ 按任务 ID 打开 + 新建任务草稿 + 本机最近记录 |
| `#/platform/tasks/:taskId` | 任务详情 | 甲：任务查看、发布、归档 / 恢复、工作项列表 |
| `#/platform/works/:workId` | 工作项概览 | 甲：状态、版本指针、提交摘要、域页面入口 |
| `#/platform/works/:workId/input` | 切分对齐 | 乙（占位） |
| `#/platform/works/:workId/proposition` | 命题标注 | 丙（占位） |
| `#/platform/works/:workId/compare` | 比对裁定 | 丙（占位） |
| `#/platform/works/:workId/relation` | 关系标注 | 丁（占位） |
| `#/platform/works/:workId/graph` | 正式图示 | 丁（占位） |
| `#/platform/works/:workId/export` | 导出 | 丁（占位） |
| `#/platform/input` | 输入准备 | 乙（占位：指南 / 文书导入） |
| `#/platform/notifications` | 站内通知 | 甲：当前操作人通知列表与类型筛选 |
| `#/platform/audit` | 审计日志 | 甲：条件查询，需 `AUDIT_READ` |
| `#/platform/accounts` | 账号管理 | 甲（FR-F14-09 / v1.29）：创建、整份维护、停用与重置密码，需 `ACCOUNT_MANAGE` |
| `#/platform/backup` | 整场备份与恢复 | 甲（FR-F16-08 / UC31 / v1.28）：下载完整备份、读取当前状态摘要与显式确认恢复，需 `BACKUP_RESTORE` |
| `#/teaching` | 教学支持 | 占位，`/api/v1/teaching/*` 待教学域接入 |

## 骨架约定

- `src/router.tsx`：轻量 hash 路由（`RouterProvider`、`Link`、`matchRoute`），不引入额外 npm 依赖。
- `src/api/client.ts`：统一 `fetch` 封装，自动带请求头 `X-Actor-Id`（操作人在右上角输入，存 `localStorage`），写请求支持自动生成 `Idempotency-Key`，命令可传 `If-Match`；错误解析为 `{ error: { code, message, details } }`。
- `src/features/platform/`：平台布局、共享 UI 与平台页面；各域页面建议新建 `src/features/<域>/` 并复用 `src/api/client.ts`、`src/router.tsx`。
- 任务列表由平台契约 v1.20 `GET /api/v1/annotation/tasks` 提供（仅返回当前操作人可见任务），页面同时保留按 ID 打开与本机近期记录作为补充。
- 主体隔离：本机近期记录按操作人分隔（`localStorage` 键 `la.recentTasks:<actorId>`，旧全局键只清除不读取），且仅展示当前服务端可见任务；任务列表/详情/工作项/通知/审计按 `actorId` 绑定已加载数据，切换或清除操作人时立即隐藏旧数据并忽略旧主体在途响应。
- 回归测试：`node --test src/features/platform/__tests__/actorIsolation.test.mjs`（Node 24 直接运行 TS 源码，模拟 `localStorage` 验证同浏览器切主体不泄漏私有任务名/ID；含创建任务在途切主体时旧成功/失败回包不导航、不记入新主体历史、不展示旧错误，同主体正常创建路径保留）。

## 命令

- `npm install` → `npm run dev`；构建 `npm run build`（产物 `frontend/dist/`，`node_modules/`、`dist/` 不提交）。
- 单制品本地运行：仓库根 `start.cmd` / `bash start.sh` 会先构建本目录，再用 `-Pwith-frontend` 把 `dist/` 打进平台 jar 的 `static/`，访问 `http://localhost:8080`（前端静态页与 `/api` 同源）。
