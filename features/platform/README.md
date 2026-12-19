# features/platform — 平台域与骨架（owner：甲 / 何亚伦）

- **职责**：公共支撑与唯一可执行制品：`/api/v1` 路由壳、`X-Correlation-Id`、统一错误外壳（读 `contracts/platform/errors.json`）、健康检查、认证 / 权限 / 门禁 / 审计 / 两库隔离的接入点。
- **契约**：`contracts/platform/`（v1 已签收，丙 2026-12-19；v1.1、v1.2 复核通过；**v1.3 复核通过（丙 2026-12-19：T04 m=0 失败出口、升级轮次细化与 NC-19 正向配对，19 条机读用例静态核对通过）**）。
- **边界**：其他域只在自己的 `features/<域>` 目录写代码；共享内核（路由、认证、迁移、`contracts/`）只有甲能合并（`AGENTS.md` §3）。
- **现状（2026-12-19）**：契约测试先红后绿——`PlatformNegativeCasesTest` 逐条执行 `contracts/platform/negative-cases.json`（19 条，含 NC-17/18/19），与 `HealthSmokeTest` 共 23 条全绿；`./mvnw test` 全模块 BUILD SUCCESS。

## 已实现（平台内核第一版，内存态）

| 类 | 职责 |
|---|---|
| `contract/ContractCatalog` | 读取 classpath 下的 `contracts/platform/{states,roles,permissions,gates}.json`（单一来源）：状态中文名、角色权限矩阵、门禁/只读锁固定文案 |
| `kernel/PlatformKernel` | `gates.json` 7 步判定顺序：认证（401）→ 可见性（404 `NOT_VISIBLE`，不泄露存在性）→ 幂等回执（缺键 400 / 同键同摘要重放 / 异摘要 409 `KEY_REUSED`）→ 写权限（角色矩阵 ∩ 分配，403）→ 状态门禁 / 只读锁 / 跳步（409 `STAGE_CLOSED`，必报当前状态、缺失前置条件、下一步）→ 版本（缺 If-Match 428 / 过期 412 / 基准 409 `BASE_CHANGED`）→ 载荷（422 `INVALID_OPERAND`） |
| `kernel/PlatformStore` | 内存态：Actor / WorkItem（8 状态、子标记、提交数、分配、切割上下文）/ Draft（ETag）/ Release / 成功回执 / 审计事件 / 状态迁移记录；`snapshot()` 用于断言「被拒请求无持久化副作用」 |
| `kernel/RequestHasher` | 幂等摘要：`SHA-256(method \n path \n 规范化载荷)`，同键异摘要即 `KEY_REUSED` |
| `web/PlatformCommandController` | `/api/v1/annotation` 写命令：`PUT /works/{w}/drafts/{d}`、`POST /works/{w}/drafts/{d}/relations`、`POST /works/{w}/freeze`（T06）、`POST /works/{w}/finalize`（T08）、`POST /works/{w}/cut-verify-pass`（T03 三条 routes + T04 m=0 / 差异率超阈值）、`POST /exports`（G2） |
| `web/PlatformReadController` | `GET /api/v1/annotation/works/{w}`、`GET /api/v1/teaching/releases/{l}`（学生仅本班）、`GET /api/v1/annotation/audit-events/{id}`（只读资源仅 GET，PUT/PATCH/DELETE 由框架按 405 `METHOD_NOT_ALLOWED` 拒绝） |
| `api/*`、`web/CorrelationIdFilter` | 统一错误外壳 `{error:{code,message,correlationId,details}}`，支持 gates.json 固定文案覆盖；`X-Correlation-Id` 贯穿响应头与错误体 |

## 骨架约定与待接项

- **认证为骨架占位**：请求头 `X-Actor-Id` 从内存用户目录解析主体与角色；接入正式会话认证后只替换 `PlatformKernel.authenticate` 的解析来源，7 步判定顺序不变。
- **存储为内存态**：接入 PostgreSQL 时以 `PlatformStore` 的方法为持久化边界（`features/platform/src/main/resources/db/migration/` 留迁移目录）；两库隔离见 `contracts/platform/isolation.json`。
- **后续**：按 SRS/用例继续补任务配置、审计查询、解冻（T09/U1）等命令；各域在自己的 `features/<域>/` 复用 `PlatformKernel` 的判定顺序与 `ContractCatalog`，不自造错误码或角色码。
