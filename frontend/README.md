# frontend — TypeScript 浏览器端（SVG 渲染）

- 技术基线：TypeScript + SVG（设计 V5.0 §2.4）；开发端口 5173，`/api` 代理到后端 8080。
- 目录：`src/features/<platform|input|proposition|relation-render>/` 按域放组件与页面；各域只改自己的子目录（`AGENTS.md` §3）。
- 现状（2026-12-30，平台契约 v1.33）：React + Vite + 轻量哈希路由（无新增依赖）。平台端全部路由已接入真实页面（任务、工作项、通知、审计、账号、备份、输入准备、各工作项子页面与教学 F9–F13）；默认使用正式登录会话（`#/login` 登录、`Authorization: Bearer` 会话令牌、401 `UNAUTHENTICATED` 清除本地登录态并回到登录页），无令牌访问其它路由自动重定向到 `#/login`。任务创建向导、草稿配置与人员分配已改为选项化：指南从已导入指南下拉选择（显示绑定状态与是否满足发布要求），文书从已导入文书列表勾选（逐项移除，高级 JSON 仅作兜底），标注员多选/裁定者单选按角色过滤自 v1.33 账号目录（`GET /api/v1/annotation/actors`），并保留已保存但不在目录中的原值。教学练习发布表单的「最大提交次数」始终可编辑：默认「仅一次」策略下输入 2~10 会自动切换为「多次取最高」，提交后发布提示会显示生效的提交次数策略与上限。

## 路由表（平台端骨架，`src/App.tsx`）

哈希路由（如 `#/platform/tasks`），单制品静态托管无需服务端回退：

| 路由 | 页面 | 归属 / 说明 |
|---|---|---|
| `#/login` | 登录页 | 甲：账号口令登录，签发 Bearer 会话令牌并持久化；已登录访问回到平台总览 |
| `#/platform` | 平台总览 | 甲：流程入口与平台支撑入口 |
| `#/platform/tasks` | 任务列表 | 甲：服务端任务列表（`GET /tasks`）+ 按任务 ID 打开 + 新建任务草稿 + 本机最近记录 |
| `#/platform/tasks/:taskId` | 任务详情 | 甲：任务查看、发布、归档 / 恢复、工作项列表 |
| `#/platform/works/:workId` | 工作项概览 | 甲：状态、版本指针、提交摘要、域页面入口 |
| `#/platform/works/:workId/input` | 切分对齐 | 乙：输入域 `WorkCutPage` |
| `#/platform/works/:workId/proposition` | 命题标注 | 丙：`WorkPropositionPage` |
| `#/platform/works/:workId/compare` | 比对裁定 | 丙 / 甲：命题与关系两轮只读比对、不可变比对报告保存与历史回读 |
| `#/platform/works/:workId/relation` | 关系标注 | 丁：关系草稿编辑器 `WorkRelationPage` |
| `#/platform/works/:workId/relation-adjudication` | 关系裁定与定稿 | 甲：权威关系草稿面板、关系比对报告影响度排名（丙 `rankRelationDifferences`）与 T08 定稿 |
| `#/platform/works/:workId/graph` | 正式图示 | 丁：`WorkGraphPage`，含平台注入的授权对照投影 |
| `#/platform/works/:workId/export` | 导出 | 丁渲染 / 甲平台接线：发起导出作业、分卷文件列表与下载 |
| `#/platform/input` | 输入准备 | 乙：指南 / 文书导入 `InputPrepPage` |
| `#/platform/notifications` | 站内通知 | 甲：当前操作人通知列表与类型筛选 |
| `#/platform/audit` | 审计日志 | 甲：条件查询，需 `AUDIT_READ` |
| `#/platform/accounts` | 账号管理 | 甲（FR-F14-09 / v1.29）：创建、整份维护、停用与重置密码，需 `ACCOUNT_MANAGE` |
| `#/platform/backup` | 整场备份与恢复 | 甲（FR-F16-08 / UC31 / v1.28）：下载完整备份、读取当前状态摘要与显式确认恢复，需 `BACKUP_RESTORE` |
| `#/teaching`、`#/teaching/*` | 教学支持 | 教师 / 学生端：F9 学习中心、F10 / F11 练习作答、F12 报告、F13 学情（`/api/v1/teaching/*`） |

未知工作项子路由（`#/platform/works/:workId/<未知 section>`）显示回退提示与返回工作项概览入口。

## 骨架约定

- `src/router.tsx`：轻量 hash 路由（`RouterProvider`、`Link`、`matchRoute`），不引入额外 npm 依赖。
- `src/api/client.ts`：统一 `fetch` 封装。登录后令牌存 `localStorage`（`la.sessionToken`），请求自动带 `Authorization: Bearer`（同时保留 `X-Actor-Id` 供本地联调与契约测试兼容）；写请求支持自动生成 `Idempotency-Key`，命令可传 `If-Match`；响应 401 `UNAUTHENTICATED` 时清除本地登录态并跳回 `#/login`；错误解析为 `{ error: { code, message, details } }`。
- `src/features/platform/`：平台布局、共享 UI 与平台页面；各域页面建议新建 `src/features/<域>/` 并复用 `src/api/client.ts`、`src/router.tsx`。
- 任务列表由平台契约 v1.20 `GET /api/v1/annotation/tasks` 提供（仅返回当前操作人可见任务），页面同时保留按 ID 打开与本机近期记录作为补充。
- 主体隔离：本机近期记录按操作人分隔（`localStorage` 键 `la.recentTasks:<actorId>`，旧全局键只清除不读取），且仅展示当前服务端可见任务；任务列表/详情/工作项/通知/审计按 `actorId` 绑定已加载数据，切换或清除操作人时立即隐藏旧数据并忽略旧主体在途响应。
- 回归测试：`node --test src/features/platform/__tests__/actorIsolation.test.mjs`（Node 24 直接运行 TS 源码，模拟 `localStorage` 验证同浏览器切主体不泄漏私有任务名/ID；含创建任务在途切主体时旧成功/失败回包不导航、不记入新主体历史、不展示旧错误，同主体正常创建路径保留）；登录会话见 `src/features/platform/__tests__/authSession.test.mjs`（会话持久化、Bearer 请求头、401 清会话回登录）。任务配置选项见 `src/features/platform/__tests__/taskPickers.test.mjs`（指南状态与账号角色标签、角色过滤与未知值保留、文书勾选列表渲染）。

## 命令

- `npm install` → `npm run dev`；构建 `npm run build`（产物 `frontend/dist/`，`node_modules/`、`dist/` 不提交）。
- 单制品本地运行：仓库根 `start.cmd` / `bash start.sh` 会先构建本目录，再用 `-Pwith-frontend` 把 `dist/` 打进平台 jar 的 `static/`，访问 `http://localhost:8080`（前端静态页与 `/api` 同源）。
