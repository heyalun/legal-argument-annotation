# contracts/platform/ — 平台域契约 v1（甲：何亚伦）

**状态：v1 草案，待签收**（2026-12-18，甲起草）。本目录对所有人与所有 AI 只读；只有 owner（甲）能改，改动走 PR + 契约测试。

本域把四份基线里「横切所有阶段」的公共约束落成机读文件：7 类角色、11 项操作权限矩阵、8 状态与 9 条迁移、两处门禁与只读锁、统一判定顺序、错误码表、请求头约定、审计与状态迁移 Schema、两库隔离、核心实体与不变量。教学 F9–F13 的细粒度（T/Q/S/L/D/A/B/V/F）权限矩阵不在 v1 范围，由教学域契约按本文档的判定顺序补齐（见 P-02）。

- **起草**：甲（何亚伦），四域契约 v1 统一起草，避免词表对不齐
- **签收人**：按分工方案 V2.0 交叉签收——platform 由丙（修源）签收；input 由丁、proposition 由甲、relation-render 由乙签收（详见 `../SIGNOFF.md`）
- **签收方式**：对照基线逐条核对 + 跑 `negative-cases.json`；在 PR 写「签收：姓名 日期」（例：`签收：修源 2026-12-19`），异议直接改文件，改完该域归对应 owner
- **签收后**：甲不再改其他三域目录，逐域变更恢复「各 owner 独占」

## 文件清单

| 文件 | 内容 | 主要基线来源 |
|---|---|---|
| `roles.json` | 7 类角色（code / 中文名 / 侧别 / 摘要）+ 角色规则 R-ROLE-01~06 | SRS FR-F14-01/02/04/07/09；UC V1.1 §2.1–2.2、BR01 |
| `permissions.json` | 标注侧 5 角色 × 11 操作权限矩阵；可见性规则 V-01~06；教学 2 角色范围摘要 | SRS FR-F14-03~07、FR-F14-10；UC V1.1 §2.2；设计 §6.3 |
| `states.json` | 8 主状态、4 个子标记、9 条迁移 T01–T09（守卫 / 效果 / 来源）、状态机规则 | SRS FR-F15-01~11、FR-F3-09~11、FR-F5-07/08、FR-F7-08~12；设计表 3-1/3-5、§3.7.3 |
| `gates.json` | 判定顺序（6 步）、两处门禁 G1/G2、只读锁 L1/L2、解除门禁两条路径 U1/U2、拒绝文案规则 | SRS FR-F14-10、FR-F15-04~09/12、CR-03/07、QR-06；设计表 6-5、§6.6.2、§6.7.1 |
| `errors.json` | 错误码表（服务端 13 个 + 客户端 1 个）、错误响应外壳、`details` 结构 | 设计表 6-5、§6.7.2/6.7.3；SRS IF-UI-05、QR-12 |
| `api-conventions.json` | `/api/v1/annotation|teaching`、请求头（Idempotency-Key / If-Match / ETag / X-Correlation-Id）、响应约定、平台层路由清单、只读资源 | 设计 §6.4~6.7、§2.9.2；SRS FR-F2-10、IF-SW-03 |
| `isolation.json` | 两库隔离 ISO-01~08：物理隔离、凭据隔离、各自审计/发件箱、跨域无外键、复用 `argument-core`、验证方式 | SRS FR-F16-06/07、CR-08、GR-10/11；设计 §2.7.1、§6.2、§6.6.2；AGENTS.md §2 |
| `data-model.json` | ID/版本/请求标识约定（U/P/R、gRev/dRev/cRev/pRev/rRev/finalId…）、正式库 11 组实体、教学库 8 组实体、不变量 INV-01~09、实体归属默认落点 | 设计表 6-2/6-3、§6.1–6.2、§6.6；UC V1.1 §2.1、BR03/BR13 |
| `audit-event.schema.json` | 审计事件 JSON Schema（draft 2020-12）：四项必备要素 + 五类强制审计类别 + 版本/关联字段 | SRS FR-F16-01~04；设计 §2.9.2、§6.1.2；IF-SW-05 |
| `state-transition.schema.json` | 状态变更版本记录 Schema：变更前后状态、触发人、时间、触发原因、状态修订号 | SRS FR-F15-11、CR-04；设计 §6.1.2 |
| `negative-cases.json` | 14 条机读用例：13 条负向（门禁 / 越权 / 不可见 / 跳步 / 版本冲突 / 幂等键 / 只读资源）+ 1 条幂等重放 | 见各条 `sources` |
| `samples/*.json` | `audit-event.freeze.sample.json`、`state-transition.freeze.sample.json`、`work-item.sample.json` | 同上 |

## 速查（实现时先看这五条）

1. **判定顺序**（`gates.json` → `decisionOrder`，fail closed）：认证 401 → 可见性/授权 404 `NOT_VISIBLE` / 403 `SCOPE_DENIED` → 状态门禁 409 `STAGE_CLOSED` → 版本 412 `REV_CONFLICT` / 409 `BASE_CHANGED` → 载荷 422/413 → 幂等 409 `KEY_REUSED`（同键同摘要直接重放原回执）。
2. **两道门禁**（G1 冻结：无 pRev 不得进关系标注，409「命题集尚未冻结，关系标注未开放」；G2 定稿：未定稿不得导出，409「关系轮尚未定稿，暂不可导出」）；门禁按状态判定不按角色，优先于角色权限；只有 U1 解冻、U2 定稿两条解除路径，无管理员旁路。
3. **只读锁**：冻结后命题（序号、边界、类型）对所有角色含裁定者只读（L1）；定稿后关系只读（L2）；数据库层同步拒绝 UPDATE/DELETE，不靠应用层判断。
4. **权限三层缺一不可**：角色上限（`permissions.json` 矩阵）∩ 任务/轮次分配或有效授予 ∩ 状态门禁与版本。兼任不扩权。
5. **导出**：仅 `TASK_CREATOR`、`PROPOSITION_ADJUDICATOR`、`RELATION_ADJUDICATOR`；须已定稿；须携 gRev/pRev/rRev（及 finalId）；留痕不改状态。

## 契约约定（基线未写死，由本契约补，签收确认）

| 项 | 内容 |
|---|---|
| 角色 / 状态 / 子标记 / 操作 / 错误码的英文 code | 基线只给中文名或散见表述；本目录统一给出机器编码，四域与实现只引用不另造 |
| 401 / 400 / 405 / 428 / 500 状态码与 `KEY_REUSED` 用 409 | 设计表 6-5 只列 403/404/409/412/413/422/503；按 IF-UI-05 与 QR-12「唯一错误码」补齐，见 `errors.json` 各条 `basis` |
| 错误响应外壳 `{error:{code,message,correlationId,details}}` | 设计未给 JSON 外壳；文案与 details 规则满足 IF-UI-05 |
| 判定顺序「先鉴权、再门禁」的 403/404 与 409 先后 | FR-F14-10 只规定门禁优先于角色权限；本契约定为任一步失败即拒，步骤顺序见 `gates.json` |
| 权限矩阵逐格 ALLOW/DENY | FR-F14-03 未给机读表（其引用的 UC「表 1」已被用例 V1.1 §2.2 的资格表替代）；按 FR-F14-03/07/15 与 §2.2 落格，见 `permissions.json.derivationNote` |
| `availableActions` 字段名、`work-item.sample.json` 字段 | 取自设计 §6.7.1 与表 6-2 的最小投影，供四域对齐；正式结构以各域契约为准 |
| `data-model.json` 的 `ownerDomain` 落点 | 按 AGENTS.md 目录归属给出的默认归属，签收时确认 |

## 待确认（P 编号；不改基线，只登记）

| 编号 | 事项 | 结论 / 当前处理 | 状态 | 影响 |
|---|---|---|---|---|
| P-01 | 管理员/受信任管理人员在基线中承担建账号（FR-F14-09）、查审计（FR-F16-04）、全场备份恢复（UC31），但 FR-F14-01 只列 7 类角色 | **按暂定处理（2026-12-18 确认）**：不设为第 8 个业务角色；按运维/系统权限单列，不计入标注权限矩阵。若日后要设角色，须改 FR-F14-01 与 `permissions.json`/`roles.json` | 暂定（已确认） | `roles.json` R-ROLE-05、`permissions.json` |
| P-02 | 教学侧 T/Q/S/L/D/A/B/V/F 对象级权限矩阵不在本契约 v1 内 | `permissions.json.teaching` 只给教师/学生角色级范围，细则归教学域契约；待分配 owner（乙/丙/丁）补齐 | 待签收时确认归属 | F9–F13 |
| P-03 | 定稿前回退/解冻后目标状态：设计 §3.7.3 写「主状态放回待命题裁定」；SR-F15-08 只写出口「待复核」；FR-F15-10 又把「待复核」列为非正常态 | **已确认（2026-12-18）**：T09 目标 = `PENDING_PROPOSITION_ADJUDICATION`（待命题裁定）+ 子标记 `PROPOSITION_REVISION_FLAG`；关系迁移后受影响关系置 `PENDING_REVIEW`（待复核，不占据主状态） | 已确认 | `states.json` T09、F5/F7/F15 |
| P-04 | 解冻审批链：FR-F15-12 写「由裁定者解冻命题」；设计表 3-1 与 FR-F7-12 写「关系裁定者申请 → 任务创建者审批 → 命题裁定者建立新稿」 | **已确认（2026-12-18）**：按三步链执行——关系裁定者申请 → 任务创建者审批 → 命题裁定者建立新稿；SRS FR-F15-12 的「由裁定者解冻」为概括表述，不另设单人直解通道 | 已确认 | `gates.json` U1、`states.json` T09 |
| P-05 | FR-F15-10 把「裁定中」列为非正常态，但 FR-F15-01 的 8 状态无此值 | 以子标记 `ADJUDICATION_DRAFT`（裁定草稿）表达，主状态不变（设计 §3.7.1）；若要独立状态须改 FR-F15-01 的 8 状态封闭枚举 | 待签收确认 | `states.json` subFlags、T05/T07 |

## 签收记录

| 域（owner） | 版本 | 起草 | 签收人 | 签收日期 | 结论 / 备注 |
|---|---|---|---|---|---|
| platform/（甲） | v1 | 甲（何亚伦） | 丙（修源） | 待签收 | 待丙按 `../SIGNOFF.md` 核对后填写 |
| input/（乙） | v1 | 甲（何亚伦） | 丁（王贵晨） | 待起草 | — |
| proposition/（丙） | v1 | 甲（何亚伦） | 甲（何亚伦） | 待起草 | v1 视同甲已签，丙以 owner 身份认领 |
| relation-render/（丁） | v1 | 甲（何亚伦） | 乙（徐凡） | 待起草 | — |

## 变更记录

| 版本 | 日期 | 修改人 | 变更 | 影响 FR / UC |
|---|---|---|---|---|
| v1 | 2026-12-18 | 甲（何亚伦） | 首版：7 角色 / 11 操作矩阵 / 8 状态 + 9 迁移 / 2 门禁 / 只读锁 / 判定顺序 / 错误码 / 请求头 / 审计与迁移 Schema / 两库隔离 / 数据模型 / 14 条用例 | F14–F16、F2、F3、F5、F7、IF-UI-05、QR-06/07/12、IF-SW-05 |
| v1 修订 | 2026-12-18 | 甲（何亚伦） | 按确认更新待确认项：P-01 管理员按暂定处理（不设第 8 角色）；P-03 回退/解冻后主状态 = 待命题裁定；P-04 解冻按三步链。同步 roles/states/gates/permissions 的 resolvedQuestions | P-01/P-03/P-04 |
