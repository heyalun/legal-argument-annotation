# features/platform — 平台域与骨架（owner：甲 / 何亚伦）

- **职责**：公共支撑与唯一可执行制品：`/api/v1` 路由壳、`X-Correlation-Id`、统一错误外壳（读 `contracts/platform/errors.json`）、健康检查、认证 / 权限 / 门禁 / 审计 / 两库隔离的接入点。
- **契约**：`contracts/platform/`（v1 已签收，丙 2026-12-19；v1.1~v1.3 复核通过；v1.4/v1.5 复核认可；v1.6 复核认可（丙 2026-12-19 复跑 platform 43/43，指出关系轮旧草稿基准绑定实现缺口）；**v1.7 补关系草稿服务端绑定 pRev（`Draft.boundPRev`）、旧 pRev 草稿写入/提交一律 409 `BASE_CHANGED`、旧轮提交历史保留与 NC-30~33（共 33 条），v1.7 复核通过（丙 2026-12-19 评论 7866153012：独立复跑 83 全绿，`boundPRev` 链路实测闭环）**）。
- **边界**：其他域只在自己的 `features/<域>` 目录写代码；共享内核（路由、认证、迁移、`contracts/`）只有甲能合并（`AGENTS.md` §3）。
- **现状（2026-12-19）**：契约测试先红后绿——`PlatformNegativeCasesTest` 逐条执行 `contracts/platform/negative-cases.json`（33 条，含 NC-17/18/19、回退 NC-20~22、推进 NC-23/24、同人去重 NC-25、草稿可见性/只读 NC-26~28、重新冻结 NC-29、旧 pRev 关系草稿拒绝 NC-30~32、新基准草稿正向推进 NC-33），另有 `PlatformReopenFlowTest`（回退三步链 + 角色限制 + 修订号与重冻结新 pRev）、`PlatformSubmissionFlowTest`（提交归集 + 同人补交去重 + 草稿只读/他人不可见 + 旧 pRev 关系草稿省略/改填 basePRev 均被拒 + 新基准草稿提交后才推进 T07 + AUTO/MANUAL 推进 + 幂等重放）、`PlatformAuditQueryTest`（审计筛选 + 只读 405）与 `HealthSmokeTest`，共 **48 条全绿**；根 `mvn test` 全模块 BUILD SUCCESS（core 3 + proposition 32 + platform 48）。

## 已实现（平台内核第一版，内存态）

| 类 | 职责 |
|---|---|
| `contract/ContractCatalog` | 读取 classpath 下的 `contracts/platform/{states,roles,permissions,gates}.json`（单一来源）：状态中文名、角色权限矩阵、门禁/只读锁固定文案 |
| `kernel/PlatformKernel` | `gates.json` 7 步判定顺序：认证（401）→ 可见性（404 `NOT_VISIBLE`，不泄露存在性；**个人草稿仅所有者本人可见**，他人草稿与不存在同 404）→ 幂等回执（缺键 400 / 同键同摘要重放 / 异摘要 409 `KEY_REUSED`）→ 写权限（角色矩阵 ∩ 分配，403）→ 状态门禁 / 只读锁 / 跳步（409 `STAGE_CLOSED`，必报当前状态、缺失前置条件、下一步）→ 版本（缺 If-Match 428 / 过期 412 / 基准 409 `BASE_CHANGED`；**关系草稿以 `boundPRev` 与当前活跃 pRev 校验**，请求 basePRev 不能替代）→ 载荷（422 `INVALID_OPERAND`） |
| `kernel/PlatformStore` | 内存态：Actor / WorkItem（8 状态、子标记、提交数、有效提交人去重集合与提交草稿历史（关系轮含 `relationSubmissionHistory` 跨轮历史）、`pRevSequence`/`pRevHistory`、分配、切割上下文、归档 pRev、关系待复核）/ Draft（ETag、`ownerId`、`submitted`、`boundPRev`）/ Release / ReopenRequest（含 `workItemRevisionAtRequest`）/ 成功回执 / 审计事件（含 UTC 时间）/ 状态迁移记录；`snapshot()` 覆盖新增字段并用于断言「被拒请求无持久化副作用」 |
| `kernel/RequestHasher` | 幂等摘要：`SHA-256(method \n path \n 规范化载荷)`，同键异摘要即 `KEY_REUSED` |
| `web/PlatformCommandController` | `/api/v1/annotation` 写命令：`PUT /works/{w}/drafts/{d}`（仅本人；已提交草稿只读 409；关系草稿首次写入绑定 `boundPRev`，旧 pRev 草稿 409 `BASE_CHANGED`）、`POST /works/{w}/drafts/{d}/relations`（同上，响应带 `boundPRev`）、`POST /works/{w}/submissions`（提交个人草稿修订：按有效标注员去重归集、补交保留草稿历史不增加人数不触发 AUTO；**关系草稿以服务端 `boundPRev` 校验当前活跃 pRev，旧草稿省略/改填请求 basePRev 均 409 `BASE_CHANGED`**；首份提交设 `ADJUDICATION_DRAFT`；AUTO 全部提交即走 T05/T07，MANUAL 等待人工确认）、`POST /works/{w}/advance-confirm`（人工确认推进 T05/T07，须全部有效标注员已提交）、`POST /works/{w}/freeze`（T06：生成新稳定 pRev，sequence 递增、不复用归档 pRev；关系轮提交计数重置、旧轮历史保留）、`POST /works/{w}/finalize`（T08）、`POST /works/{w}/cut-verify-pass`（T03 三条 routes + T04 m=0 / 差异率超阈值）、`POST /exports`（G2）、`POST /works/{w}/reopen-requests` + `.../{reqId}/approve` + `.../{reqId}/execute`（U1 三步链 / T09 解冻：申请记录 `workItemRevision`；归档旧 pRev、清空活跃 pRev 与关系轮提交计数、回待命题裁定 + `PROPOSITION_REVISION_FLAG`、关系置待复核，写 `UNFREEZE` 强制审计） |
| `web/PlatformReadController` | `GET /api/v1/annotation/works/{w}`、`GET /api/v1/teaching/releases/{l}`（学生仅本班）、`GET /api/v1/annotation/audit-events`（按 actor / objectId / action / from / to 筛选，UTC ISO-8601 半开区间，FR-F16-04）、`GET /api/v1/annotation/audit-events/{id}`（只读资源仅 GET，PUT/PATCH/DELETE 由框架按 405 `METHOD_NOT_ALLOWED` 拒绝） |
| `api/*`、`web/CorrelationIdFilter` | 统一错误外壳 `{error:{code,message,correlationId,details}}`，支持 gates.json 固定文案覆盖；`X-Correlation-Id` 贯穿响应头与错误体 |

## 骨架约定与待接项

- **认证为骨架占位**：请求头 `X-Actor-Id` 从内存用户目录解析主体与角色；接入正式会话认证后只替换 `PlatformKernel.authenticate` 的解析来源，7 步判定顺序不变。
- **存储为内存态**：接入 PostgreSQL 时以 `PlatformStore` 的方法为持久化边界（`features/platform/src/main/resources/db/migration/` 留迁移目录）；两库隔离见 `contracts/platform/isolation.json`。
- **后续**：按 SRS/用例继续补平台域其余能力（任务配置发布 T01、审计导出、人员变更审计、两库隔离接入）与 PostgreSQL 迁移（含审计/版本记录只追加的数据库层约束）；各域在自己的 `features/<域>/` 复用 `PlatformKernel` 的判定顺序与 `ContractCatalog`，不自造错误码或角色码。
