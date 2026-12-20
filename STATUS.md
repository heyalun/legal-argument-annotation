# STATUS — 当前状态与下一步（每次进展由甲更新）

> **读的顺序**：`AGENTS.md`（规则）→ 本文件（现状与你的动作）→ 你域的 `features/<域>/README.md` 与 `contracts/<域>/README.md`。
> 更新：2026-12-20，甲（何亚伦）。所有动态信息以本文件为准；本文件没写的不要自己脑补。

## 当前阶段

第 1 周：**契约签收 4/4 完成；platform v1.12 按丙复核 v1.11 意见修复两项冻结硬门禁并统一 J/I 规范顺序（2026-12-20）**——丙复核 v1.10 通过（7885088196，platform 77 条）；复核 v1.11（7885444395）认可接线方向但复现两项已签收冻结硬门禁被平台适配器默认值绕过：① FZ-10 缺失/null `submissionDigest` 被补当前摘要返回 200（应 422 `INVALID_OPERAND`）；② FZ-12 `noIssueAcknowledged` 未读取且 Prerequisites 恒 true（无 IS 未显式确认应 422 `VALIDATION_FAILED`）。**v1.12（甲 2026-12-20）**：freeze 的 `submissionDigest` 改为必填非空（省略/null/非字符串/空串/空白交命题域 422 `INVALID_OPERAND` 零写入；非空不符仍 409 `BASE_CHANGED`），`noIssueAcknowledged` 仅取请求显式布尔 true 传入 `propositionPrerequisites(work, ack)`（缺失/null/false 均 false；无 IS 未确认 422，有 IS 无需确认）；同步回应丁 issue #12 三条映射意见：校验失败保留请求位次（`operands[i]` 1 起、`members` 简写同序映射），成功后 J/I 操作数按「命题显示序号升序在前、关系引用在后」重排并自 1 重编号保存/回显/生成表达式；`PropositionBridge.submissionDigest(work)` 共享摘要计算；全部 platform JSON 升 v1.12；`negative-cases.json` 修改 NC-29/42/51/52 请求体并新增 **NC-55~58**（共 **58 条**，夹具 `{{current}}` 由支撑替换为当前摘要）；新增 `PlatformIntegrationFlowTest`「有 IS 无需显式确认仍可冻结」等至 5 条；**platform 91 条全绿，root 351 = core 3 + input 37 + proposition 45 + relation-render 175 + platform 91**（含已复核合并 PR #16 `26ea626`、PR #17 `ee75e2f`）。**丙 2026-12-20 复核 v1.12 通过**（issue #2 评论 7887980210：9 份 v1.12 JSON 与 58 条 NC 静态核对一致、独立复跑 351/351、独立 Spring MVC 复测 digest 缺失/null/类型边界与 ack 非布尔 true 均 422 零写入、J/I 与混排 `J(p2,M(p1,p3))`/`graphRevision=2` 复验通过，认可契约与内存态实现；issue #15 四项确认按 v1.13 处理，PR #18 待甲抽查）。**PR #18 已抽查合并**（`6798e11`，proposition 47、root 353 全绿）；下一步：甲处理 issue #15（逐案文书元数据过滤、有效角色撤销后的可见性、PENDING_RECHECK 补交与阶段转换子标记清理，platform v1.13），随后推进审计导出、两库隔离、PostgreSQL 迁移与端到端联调。

| 事项 | 状态 |
|---|---|
| 四域契约（`contracts/`） | 已入 `main`；**签收 4/4 完成**，回执见 **issue #2**：`relation-render/` 已签收（乙）；`platform/` 已签收（丙），v1.1~v1.3 复核通过、v1.4/v1.5 复核认可、v1.6 复核认可 → v1.7 复核通过 → v1.8 发现 4 项边界 → v1.9 修订闭环 → v1.9 复核提 3 项新边界 → **v1.10（甲 2026-12-20）修订（任务可见性派生、裁定阶段补交不写自环、只读分配/拒绝零副作用、兼任标记审计前值）；**v1.11（甲 2026-12-20，issue #12 平台接线）**：T06 调 `freezeForPlatform` 真实冻结（pRev 只取真实结果、FrozenVersion 落盘、confirm/digest/reason 口径与领域拒绝原码映射）、新增关系经 `findFrozenVersion` + `RelationValidator.validateCreate` 校验并同事务落内容/表达式/graphRevision+1/graphDirty、新增 `GET /works/{w}/drafts/{d}` 回读；NC-50~54 共 54 条，platform 86 条全绿（root 257）；丙 2026-12-20 复核 v1.10 通过（7885088196）、对 v1.11 提出 2 项冻结硬门禁（7885444395）→ **v1.12（甲 2026-12-20）**：submissionDigest 必填非空（缺失/null 422 `INVALID_OPERAND`，非空不符 409 `BASE_CHANGED`）、noIssueAcknowledged 仅显式 true（无 IS 未确认 422，有 IS 无需确认）、J/I 成功按规范重排重编号；NC-55~58 共 58 条，platform 91 条全绿（root 351），**丙 2026-12-20 复核通过（评论 7887980210：独立复跑 351/351，FZ-10/FZ-12 拒绝零写入与 J/I 重排/混排表达式/图版本复验通过）**；`input/` 已签收 v1.2（丁），**v1.3 已确认并入 main（PR #4 `0819b48`）**，**PR #10（`a993f8d`）/PR #13（`a90b406`）已复核合并**；`proposition/` v1.1 Q-05 复核通过（PR #3），**v1.2 复核通过并合并 PR #8 `b101ca8`（甲签收）**，PR #9 复核合并 `75a527e`，PR #16 复核合并 `26ea626`、PR #18 抽查合并 `6798e11`；`relation-render/` v1 签收，**PR #11 复核合并 `887ac89`（F6 实现 87 条；NC-R-11 六层合法样例待丁澄清）** |
| 工程骨架（`argument-core` + `features/*` + `frontend/` + `compose.yaml` + `mvnw`） | PR #1 已并入 `main`；启动见 `README.md`「工程骨架与本地启动」 |
| 各域契约测试（`negative-cases.json` → 自动化） | **当前 main 353 条全绿**（2026-12-20）：**platform 91**（`PlatformNegativeCasesTest` 58/58 含 NC-43~54 与 **NC-55/56 省略/null 摘要 → 422 `INVALID_OPERAND`（FZ-10）、NC-57/58 无 IS 未显式确认（省略/false）→ 422 `VALIDATION_FAILED`（FZ-12）**；`PlatformIntegrationFlowTest` 5（真实冻结 pRev/FrozenVersion 落盘与重放、FZ-10/FZ-12/FZ-11/FZ-09/KEY_REUSED 拒绝映射零副作用、有 IS 无需确认正向、J 重排重编号、关系校验/内容/回读/重放、缺失快照不回退）；`PlatformPersonnelFlowTest` 8、`PlatformTaskFlowTest` 4、`PlatformSubmissionFlowTest` 6、`PlatformReopenFlowTest` 3、`PlatformAuditQueryTest` 3、`HealthSmokeTest` 4）；**input 37**（18 契约 + 7 正向/初切/一致率 + `InputCapabilitiesTest` 11）；**proposition 47**（含 PR #16 个人草稿/提交历史跨请求恢复 1 条、PR #18 比对结果→一致率报告计数入口 2 条）；**relation-render 175**（含 PR #17 RelationNormalizer 规范化 47 + 组合判重 33 + 表达式长度 8 等 88 条新增）；core 3 |
| 端到端空壳（导入→切分→标注→裁定→冻结→关系→定稿→导出） | 未开始（四域领域服务已各自可用，待平台联调接线） |
| 闸门 1（第 6 周：文书→两人标注→裁定→冻结） | 未到 |
| 闸门 2（第 10 周：建任务→导出图示） | 未到 |

## 上次进展（2026-12-19）

- 乙（徐凡）在 issue #2 签收 `relation-render/`：核对 v1 与 19 条 `negative-cases.json` 无异议；同意 RR-01（A→A 按 422 拒绝）、RR-02（简称 ≤20 字符）、RR-03（默认投影）、D-04（JPG/XLSX 不阻断）。
- **丙（修源）在 issue #2 签收 `platform/` 并认领 `proposition/`**：核对两域 v1 与各 14 条用例、样例 Schema、一致率 3 算例复算一致（65.00%、75.00%、67.50%）；P-02、P-05 同意；Q-01~Q-04 确认；附 3 条边界意见——① `gates.json` 判定顺序把幂等放太靠后（与 NC-14、NC-P-07、UC17 5d、设计 §6.7.2 冲突）；② `ADJUDICATION_DRAFT` 适用状态缺待要素标注 / 待关系标注，并补首份提交可起草、未全员不得冻结/定稿的用例；③ `consistency.json` 权重为 0 时有效权重和可能为 0 除零（归丙修订）。
- 甲确认第 1、2 项并出**平台 v1.1**：`gates.json` 判定顺序改 7 步（认证 → 可见性 → 幂等回执 → 写权限 → 门禁 → 版本 → 载荷）；`states.json` 的 `ADJUDICATION_DRAFT` appliesToStates 增 `PENDING_ELEMENT_ANNOTATION`、`PENDING_RELATION_ANNOTATION`；`negative-cases.json` 增 NC-15、NC-16（共 16 条）；全部平台 JSON `contractVersion` 升 v1.1；P-02 / P-05 标已确认；签收表 / SIGNOFF / 本文件 / proposition README（认领 + Q-01~Q-04 确认 + Q-05 登记）已同步。待丙在 issue #2 复核 v1.1。

## 上次进展（2026-12-19 续）

- **丁（王贵晨）核对 `input/` v1，暂缓签收**：同意 I-01（指南句号+分号初切）、I-02（JG/AS 例外保留、人工校正）、I-03（生成无标签初始 U 单元）；I-04 建议按文书类型分别定必填字段并明确指导性/参考案例案号来源与去重；另提 5 项问题：① R-TASK-08/13 发布条件冲突 ② 双人 80% 需与 SRS 差异率门禁统一 ③ NC-IN-04 编码冲突阻断与 SR-F1-04 不一致 ④ NC-IN-07 同号覆盖规则与错误码需统一 ⑤ 指导性/参考案例缺 caseNo 与下游渲染/导出衔接。
- **甲出 `input/` v1.1**（待丁复核）：R-TASK-13 发布只校验命题轮（关系轮允许暂缺、命题冻结前补齐，R-TASK-08）；`cut-consistency.json` 明确放行只看 SRS 差异率（设计 §10.4.2），指南 80% 仅人工核对证据，差异率超标时一致率 >80% 也不放行；NC-IN-04 改按 SR-F1-04 编码冲突待确认不阻断；NC-IN-07 统一 422 `VALIDATION_FAILED`（默认另存、原版本保留、待确认绑定），新增 NC-IN-18 已绑定版本同号覆盖 409 `STAGE_CLOSED`；`extraction-range.json` 三类文书统一必填 `caseNo`（普通=首部案号；指导性案例=指导案例编号如「指导案例1号」未载明补录；参考案例=入库编号，`databaseNo` 并入）+ `caseNoPolicy`；登记 I-06（UC03 验收句与 FR-F2-07 冲突，按 FR-F2-07）、I-07（同号覆盖口径分层）；全部 input JSON 升 v1.1。

## 上次进展（2026-12-19 续二）

- **丙（修源）复核平台 v1.1：通过**（issue #2，2026-12-19）。已复核 `e54b71f` 的 `gates.json` / `states.json` / `negative-cases.json` / `permissions.json` 及 README；7 步判定顺序中幂等回执前移、NC-14 重放口径、`ADJUDICATION_DRAFT` 补齐两个标注状态、NC-15/16、16 条机读用例静态核对均一致，两项原签收意见已落实。同时复核 `01e91a0` 时提出 **T03 跨域冲突**：平台 `states.json` T03 允许「多轮重切仍超阈值升级颗粒度争议，由命题裁定者确认基准切割」后从 `CUT_ALIGNING` 直接进入 `PENDING_ELEMENT_ANNOTATION`，而 input v1.1 `cut-consistency.json` 的 `gateAuthority` 写放行只看 SRS 差异率、`UNIFIED_BY_ADJUDICATOR` 不是放行出口 → 平台已放行、输入域仍阻断；丙建议平台调整 T03 并补「差异率仍超阈值，即使裁定者确认基准也不能直接进入要素标注」的跨域用例，并请甲、乙共同确认如何以统一版完成重新校验、确保不无限循环。Q-05 由丙按已确认口径修订命题契约 v1.1（补零权重、单维可比及两维均不可比算例），后续请甲复核。
- **甲回查基线并出 platform v1.2 + input v1.2**：设计表 3-1「超阈值进入待对齐，可重切或升级争议，由命题裁定者确认基准……满足条件才开放要素标注」、表 3-5「通过切割或确认争议：待切割校验或待对齐进入待要素标注」与 FR-F3-10「不得无限循环」→ 保留 `CUT_ALIGNING → PENDING_ELEMENT_ANNOTATION`，但收紧为仅 `routes.PASS_PROPORTION_DISPUTE`（差异率超标 + 多轮重切未收敛，校验轮次 ≥2 且各轮报告均超阈值 + 正式升级颗粒度争议 + 命题裁定者确定基准切割并留痕，基准切割即统一切割版）；未升级争议时裁定者按四项原则确定的统一版仅作对齐/重切基准，差异率超阈值不得从 `CUT_ALIGNING` 放行（主状态保持 `CUT_ALIGNING`，重切后走 T02→T03）；争议出口不得再以重新校验无限循环。`states.json` T03 改结构化 `routes`（`PASS_DIFF_RATE` / `PASS_SINGLE_RESULT` / `PASS_PROPORTION_DISPUTE`）、`CUT_ALIGNING` 含义与 stateMachineRules 同步、登记 P-06；`negative-cases.json` 增 **NC-17**（共 17 条，409 `STAGE_CLOSED`，主状态保持 `CUT_ALIGNING`）；`input/cut-consistency.json` 的 `gateAuthority` 改两类合法依据、`PROPORTION_DISPUTE` 明确升级条件与放行效果、`UNIFIED_BY_ADJUDICATOR` 补非放行说明、新增 `proportionDisputeRule`；全部 platform / input JSON 升 v1.2；platform / input README、`contracts/README.md`、`SIGNOFF.md`、`features/platform/README.md` 同步。待丙复核（platform v1.2）、丁复核（input v1.2）、乙确认 input 口径。

## 上次进展（2026-12-19 续三）

- **四域签收回执齐（4/4）**：① 丙（修源）07:49 复核 **platform v1.2 通过**（同意 P-06 口径；同意校验轮次 ≥2 门槛，建议以两次独立、有效的已完成校验报告为准、幂等重放不累计，并配对正向验收；另提 **T04 m=0 零分母**独立边界——多份结果且中位分母 m=0 时 d/m 不可定义，不能用「差异率 > 阈值」比较进 CUT_ALIGNING，须补失败出口，且 m=0 报告不得计入 P-06 升级轮次；Q-05 已在本地完成 v1.1，8 算例复算通过，待 PR 请甲复核）；② 乙（徐凡）07:57 确认 input v1.2 口径（同意 T03 三路径与一般统一版阻断，附议丙的两条细化与 T04 m=0，声明在 `features/input/` 先写 18 条契约测试）；③ 丁（王贵晨）08:48 **签收 input v1.2**（原 5 项异议均已解决；I-04/I-06/I-07 确认；同意 P-06 跨域处理；附议 T04 m=0 作为后续完善项、不阻塞签收）。
- **甲登记签收并出 platform v1.3**（2026-12-19）：`states.json` T04 补 m=0 失败出口（自动校验不通过进入 `CUT_ALIGNING`、提示先完成切割、不计算差异率、不放行）；T03 守卫 / `routes.PASS_PROPORTION_DISPUTE` / stateMachineRules 细化升级轮次（两次独立、有效的已完成校验报告，至少一次实际重切，同一报告重复请求或幂等重放不累计，m=0 报告不计入）；`negative-cases.json` 增 **NC-18**（m=0 请求校验通过 → 409 `STAGE_CLOSED`，主状态保持 `CUT_VERIFYING`）与 **NC-19**（与 NC-17 配对的正向验收：满足门槛 + 正式升级 + 确认有效基准 → 200 进入 `PENDING_ELEMENT_ANNOTATION`，统一版与依据可追溯），共 **19 条**；全部 platform JSON 升 v1.3；`contracts/README.md`、`SIGNOFF.md`、platform/input README、本文件同步。input 侧 m=0/轮次同步修订归乙（input owner）在 PR 完成。

## 上次进展（2026-12-19 续四）

- **甲：platform 契约测试先红后绿 + 内核第一版落地**（`features/platform/`）。① 新增 `PlatformNegativeCasesTest`（动态测试逐条执行 `contracts/platform/negative-cases.json` 19 条：HTTP 状态、唯一错误码、固定文案、mustReport 三项、stateAfter、无持久化副作用、不泄露存在性、NC-14 重放原回执且不重复写、NC-19 放行留痕可追溯）与 `ContractCaseSupport`（把 given/when 落成初始状态与请求）；首轮 17 条失败（端点未实现 → 404），实现后 19/19 绿。② 平台内核：`ContractCatalog`（读 classpath 下 states/roles/permissions/gates 契约）、`PlatformKernel`（7 步判定顺序：认证 401 → 可见性 404 → 幂等回执 400/重放/409 → 写权限 403 → 状态门禁/只读锁/跳步 409 → 版本 428/412/409 → 载荷 422）、`PlatformStore`（内存态 + `snapshot()` 副作用断言）、`RequestHasher`（SHA-256 规范化摘要）、`PlatformCommandController`（draft 保存/新增关系/freeze/finalize/cut-verify-pass/exports）、`PlatformReadController`（works/releases/audit-events 只读 405）；`pom.xml` 把 `contracts/platform/*.json` 全部打进 classpath；`ApiException` 支持 gates.json 固定文案覆盖。③ `mvn test` 全模块 BUILD SUCCESS（core 3 + platform 23）。认证暂为请求头 `X-Actor-Id` 占位、存储为内存态，接正式认证/数据库时只替换来源，判定顺序不变。

## 上次进展（2026-12-19 续五）

- **丙（修源）复核 platform v1.3 通过**（issue #2，2026-12-19）：T04 覆盖多份有效切割 m=0 独立失败出口（报告不给数值差异率、按 T04 进入 `CUT_ALIGNING`）；T03 争议升级轮次明确为两次独立有效已完成校验报告、至少一次实际重切、幂等重放与 m=0 报告均不计入；NC-19 已补齐与 NC-17 对应的正向验收；P-06 记录一致，19 条机读用例静态核对通过；input 侧 v1.3 同步细化归乙。
- **丙提交 PR #3（提交 `c39c460`）：命题域 v1.1（Q-05）**——两维可比按配置权重加权；仅一维可比直接取该维一致率、有效权重为 1（即使配置权重为 0）；两维均不可比 `overallRate = null`、显示「无可比数据」；报告保留原配置权重，算法标识 `consistency-v1.1`；原 3 算例 + 5 个边界算例（共 8 个）；其余 6 个契约 JSON 仅 `contractVersion` 升 v1.1、报告样例 `algorithmVersion` 升 `consistency-v1.1`；14 条机读用例未改。
- **甲复核 PR #3 通过并合并（`c1b59e6`）**：独立复算 8 个算例全部一致（65.00 / 75.00 / 67.50 / 75.00 / 50.00 / 无可比数据 / 50.00 / 75.00），12 种可比维度 × 权重组合无除零、配置权重不被改写；PR 已 APPROVE 并合并；`contracts/proposition/README.md`、`contracts/README.md`、`SIGNOFF.md`、platform README、本文件同步（platform v1.3 复核通过、proposition v1.1 复核通过为现行契约）。

## 上次进展（2026-12-19 续六）

- **甲：platform v1.4 契约补充 + 定稿前回退三步链 / 审计筛选实现**（待丙复核 v1.4）。① 契约：`api-conventions.json` `pathsInScope` 增 `POST /works/{w}/reopen-requests`（关系裁定者提交，记原因/目标工作项/原 pRev/影响预览，返回申请号，不改主状态）、`POST .../{reqId}/approve`（任务创建者审批，只对原 pRev 与该申请有效）、`POST .../{reqId}/execute`（命题裁定者建立新稿，执行 T09）；`negative-cases.json` 增 **NC-20**（已定稿后申请回退 → 409 `STAGE_CLOSED`，FR-F7-11、设计 §3.7.3）、**NC-21**（未审批即执行 → 409 `STAGE_CLOSED`，主状态保持待关系标注）、**NC-22**（审批后基准已变 → 409 `BASE_CHANGED`，审批失效），共 **22 条**；契约约定表增「定稿前回退三步链路由与操作映射」、速查增第 8 条；全部 platform JSON 升 v1.4。② 实现：`ReopenRequest` 模型与 `PlatformStore` 支持、三步命令（申请 / 审批 / 执行 T09：旧 pRev 归档 `archivedPRev`、清空活跃 pRev、回 `PENDING_PROPOSITION_ADJUDICATION` + `PROPOSITION_REVISION_FLAG`、`relationsPendingReview`、T09 迁移记录、`UNFREEZE` 强制审计）、`AuditEvent.at`（UTC ISO-8601）与 `GET /api/v1/annotation/audit-events?actor=&objectId=&action=&from=&to=` 筛选（from 含 to 不含）。③ 测试：`PlatformNegativeCasesTest` 22/22 绿、`PlatformReopenFlowTest`（三步链 + 幂等重放 + 角色限制）、`PlatformAuditQueryTest`（筛选 + 非法时间 422 + 只读 405），platform 共 30 条全绿，全模块 BUILD SUCCESS；`check_platform.py` ALL OK。④ 文档：platform README（v1.4 状态、文件清单、速查、契约约定、签收记录、变更记录）、`features/platform/README.md`、`contracts/README.md`、本文件。

## 上次进展（2026-12-19 续七）

- **甲：platform v1.5 契约补充 + 提交归集与轮次推进实现**（待丙复核 v1.4/v1.5）。① 契约：`api-conventions.json` 明确 `POST /works/{w}/submissions`（body 含 `draftId`；首份可靠提交设 `ADJUDICATION_DRAFT`；AUTO 全部提交即走 T05/T07，MANUAL 等待人工确认）并新增 `POST /works/{w}/advance-confirm`（人工确认推进：待要素标注由命题裁定者确认 T05、待关系标注由关系裁定者确认 T07；须全部有效标注员已提交）；`states.json` T05/T07 增 `note` 说明触发方式；`negative-cases.json` 增 **NC-23**（命题轮未全部提交时请求人工确认推进 → 409 `STAGE_CLOSED`，主状态保持待要素标注，FR-F15-03/07、BR04）、**NC-24**（命题标注员尝试确认推进 → 403 `SCOPE_DENIED`，兼任不扩权），共 **24 条**；契约约定表增「提交归集与人工确认推进路由」、速查增第 9 条；全部 platform JSON 升 v1.5。② 实现：`WorkItem.advanceMode`（AUTO/MANUAL，默认 MANUAL）、`POST /works/{w}/submissions`（本人草稿 + If-Match；首份设 ADJUDICATION_DRAFT；提交计数 +1；AUTO 达标即 T05/T07 迁移并写审计）、`POST /works/{w}/advance-confirm`（按状态取命题/关系轮操作，先写权限后齐备校验，未齐备 409 必报三项，成功写 T05/T07 迁移与审计）。③ 测试：`PlatformNegativeCasesTest` 24/24 绿、新增 `PlatformSubmissionFlowTest`（AUTO 自动推进 + 首份 ADJUDICATION_DRAFT + 幂等重放不重复计数/审计、MANUAL 等确认、关系轮 T07），platform 共 **35 条全绿**；根 `mvn test` 全模块 BUILD SUCCESS。④ 文档：platform README（v1.5 状态、文件清单、速查、契约约定、签收记录、变更记录）、`features/platform/README.md`、`contracts/README.md`、`SIGNOFF.md`、本文件。

## 上次进展（2026-12-19 续八）

- **甲：复核并合并命题域实现 PR #5；复核输入域 PR #4（待丁确认契约）；登记丙对 v1.4/v1.5 的复核；出 platform v1.6 并实现测试 43 条全绿。**
  ① **PR #5（丙，命题域实现，`ae35830`）**：独立检出复跑 proposition 28/28、platform 35/35、core 3/3；14 条契约用例经测试适配器驱动真实领域入口，一致率按 Q-05 v1.1（单维直接取该维、两维按原始分子分母加权、两维不可比 `overallRate=null`、配置权重不被改写、`consistency-v1.1`），8 算例一致；比对（交并比 ≥0.50 候选 + 匈牙利最大权匹配、三类差异、未匹配率 >30% 仅提示）与冻结清单 FZ-01~12 静态核对一致 → APPROVE 并合并 **`d33ba78`**（本地 main 已 ff）。
  ② **PR #4（乙，输入域 v1.3 + 18 条契约测试/实现，`1d4df1c`）**：独立复跑 input 26/26 全绿；18 条用例期望与 `negative-cases.json` 逐条一致、错误码均 ∈ platform `errors.json`；`CutConsistencyEvaluator` 复现 §7.2.2 算例与门禁/m=0 口径；v1.3 与 platform v1.3 对齐（即丁签收时附议的后续完善项）→ 已 APPROVE，**按「契约改动须签收人同意」待丁确认 `contracts/input/` v1.3 后合并**（issue #2 已 @丁）。
  ③ **platform v1.6（甲，待丙复核）**：按丙复核 v1.4/v1.5 的两条实现意见修订——**提交按有效标注员去重**（`api-conventions` submissions 路由、states T05/T07 守卫与 note；个人草稿仅所有者本人可见可写，他人访问 404 `NOT_VISIBLE`；已提交草稿只读 409 `STAGE_CLOSED`）与 **T09 后重新冻结生成新 pRev**（T06/T09：新稳定 pRev、sequence 递增、不复用 `archivedPRev`、旧 pRev 保留历史；回退申请记录 `workItemRevision`；关系轮提交计数随 pRev 重置）；`data-model.json` 增 INV-10/11；`negative-cases.json` 增 **NC-25**（同人第二份草稿提交仍 1/2、AUTO 不推进，kind=DEDUPE）、**NC-26**（他人草稿 404 不泄露存在性）、**NC-27**（已提交命题草稿再保存 409）、**NC-28**（已提交关系草稿再新增关系 409）、**NC-29**（T09 后重冻结 pRev≠P-03、sequence 2，kind=REFREEZE），共 29 条；全部 platform JSON 升 v1.6。实现：`WorkItem` 增有效提交人集合/提交草稿历史/`pRevSequence`/`pRevHistory`，`ReopenRequest.workItemRevisionAtRequest`，`PlatformKernel.visibleDraft` 校验所有者，`saveDraft`/`addRelation` 接入已提交只读，`submitDraft` 去重归集，`freeze` 生成新 pRev（`P-03`→`P-04`…，跳过归档/历史），`execute` 重置关系轮提交计数；`PlatformStore.snapshot` 覆盖新字段。测试：`PlatformNegativeCasesTest` 29/29（新增 DEDUPE/REFREEZE 断言与草稿 ID 不泄露）、`PlatformSubmissionFlowTest` +2（同人补交去重 + AUTO 不提前推进；已提交只读 + 他人草稿 404）、`PlatformReopenFlowTest` +1（`workItemRevision` + 重冻结 P-04/sequence 2），platform 共 **43 条全绿**；根 `mvn test` 全模块 BUILD SUCCESS（core 3 + proposition 28 + platform 43）。文档：platform README（v1.6/清单/速查第 8·9 条/契约约定 2 行/签收/变更记录）、contracts/README、SIGNOFF §7、features/platform/README、本文件。

## 上次进展（2026-12-19 续九）

- **甲：复核合并命题域 PR #6（冻结摘要 422，`730aa9d`）；采纳丙对 platform v1.6 的关系轮基准绑定意见，出 platform v1.7 契约并实现，48 条全绿。**
  ① **PR #6（丙，`2d5cc80`）**：`PropositionWorkspace.freeze` 在版本校验后、摘要比对前补 `payload == null || blank(submissionDigest)` → 422 `INVALID_OPERAND`（details 定位 `submissionDigest`）；`FreezeDigestValidationTest` 4 组参数（缺失/null/空串/空白）+ 无副作用 + 修正后同键可成功；独立检出复跑 proposition 32/32、platform 35/35、core 3/3 → APPROVE 并合并 **`730aa9d`**。
  ② **丙复核 platform v1.6（issue #2 7865983136）**：独立复跑 platform 43/43、proposition 28/28、core 3/3，29 条用例静态核对一致，**认可契约口径**；复现关系轮基准绑定缺口——T09 后（旧草稿绑定 P-03、新活跃 P-04）旧草稿省略 basePRev 提交返回 200 计 1/2，改填请求 basePRev=P-04 返回 200 凑 2/2 触发 T07；建议按草稿服务端绑定 pRev 校验、旧草稿不得写入/累计并补正反用例。
  ③ **platform v1.7（甲，已复核通过）**：`api-conventions` 明确关系草稿首次写入（保存草稿/新增关系）服务端绑定当时活跃 pRev（`Draft.boundPRev`），写入与提交均以 `boundPRev == activePRev` 校验，请求 `basePRev` 不能替代——旧 pRev 草稿省略/改填请求基准均 409 `BASE_CHANGED`，不写入、不标记已提交、不计入人数；`states.json` T06/T07/T09 同步（旧草稿须新建/迁移、旧轮提交保留历史 `relationSubmissionHistory`）；`data-model.json` 增 INV-12、RelationDraft 字段补 `boundPRev`；`negative-cases.json` 增 **NC-30**（旧草稿省略 basePRev→409 BASE_CHANGED）、**NC-31**（改填当前 basePRev→仍 409 不得凑 2/2）、**NC-32**（旧草稿再新增关系→409）、**NC-33**（与 NC-30/31 配对正向：新 pRev 绑定 P-04 新草稿提交成功、2/2 才走 T07，kind=RELATION_ADVANCE），共 **33 条**；全部 platform JSON 升 v1.7；`check_platform.py` ALL OK。实现：`Draft.boundPRev`、`WorkItem.relationSubmissionHistory`、`PlatformKernel.requireRelationDraftBound`（提交严格校验）与 `relationDraftNeedsBinding`（写入首次绑定、旧草稿 BASE_CHANGED）、`PlatformCommandController` saveDraft/addRelation/submitDraft 接入（成功后写 `boundPRev`）、`PlatformStore.snapshot` 纳入 `boundPRev` 与历史。测试：`PlatformNegativeCasesTest` 33/33（新增 RELATION_ADVANCE 断言）、`PlatformSubmissionFlowTest` +1（旧草稿省略/改填 basePRev 与再写入均 409 且无副作用；新基准草稿 1/2 不推进、2/2 才 T07），platform **48 条全绿**；根 `mvn test` BUILD SUCCESS（core 3 + proposition 32 + platform 48）。文档：platform README（v1.7/清单/速查/契约约定/签收/变更记录）、contracts/README、SIGNOFF §7、features/platform/README、features/proposition/README、本文件。
- 仍待：**丁确认 `contracts/input/` v1.3 → 合并 PR #4**（已复核通过）。

## 上次进展（2026-12-19 续十）

- **丙复核 platform v1.7 通过（issue #2 评论 `7866153012`，2026-12-19 19:28）**：核对 9 份 v1.7 机读契约、33 条用例及错误码/HTTP 状态对应、负向无持久化断言，T06/T07/T09 与 INV-12 口径一致；NC-30~33 新增用例全部通过。独立复跑根 `mvnw.cmd -o -B test` **BUILD SUCCESS（platform 48/48 含契约 33/33、proposition 32/32 含 PR #6 摘要校验 4 组、core 3/3，共 83）**。用实际 Spring MVC 命令入口 + 独立内存存储复跑原缺口链路：P-03 下首次保存/新增关系由服务端绑定 P-03、提交历史保留；回退申请→审批→执行 T09→重冻结 P-04 后旧轮计数清零、旧草稿与历史仍在；旧草稿省略 basePRev、改填 P-04、再保存、再新增关系均 409 `BASE_CHANGED` 且快照一致，旧成功提交幂等重放不增加新轮计数；新草稿未绑定直接提交或首次写入带旧基准均 409 且无副作用，首次合法写入绑定 P-04；首位提交保持 1/2，旧草稿再提交也不推进，第二位提交新基准草稿才 2/2 进待关系裁定；新旧轮提交历史均可追溯。结论：**认可 v1.7 契约及内存态实现，v1.6 复核提出的缺口已闭环；PR #6 亦随最新 main 回归通过**。
- **甲登记**：`STATUS.md`（当前阶段/四域契约 row/续十/每人）、`contracts/platform/README.md`（v1.7 复核通过）、`contracts/README.md`（签收表）、`contracts/SIGNOFF.md` §7、`features/platform/README.md` 同步；issue #2 回复丙的复核并 @丁 催确认 `contracts/input/` v1.3（PR #4 合并前置）。
- 待：丁确认 input v1.3 → 甲合并 PR #4 并 main 回归（26 + 48 + 32 + 3）；下一步平台其余能力（T01 任务配置发布、审计导出、人员变更审计、两库隔离）与 PostgreSQL 迁移 + 四域端到端联调。

## 上次进展（2026-12-19 续十一）

- **丁（王贵晨）确认 `contracts/input/` v1.3 并合并 PR #4（`0819b48`，2026-12-19 21:52）**：核对 m=0（多份切割结果中位分母为 0 时自动校验不通过进 `CUT_ALIGNING`、不计算数值差异率、不计入争议升级轮次）、争议升级以至少两轮独立有效超阈值报告为准且需实际重切（重复请求与幂等重放不重复计数）、I-04 / I-06 / I-07 口径一致；独立副本合最新 `main`（`82a9024`）跑 **109 条全绿**（platform 48 + proposition 32 + input 26 + core 3），同意合并。`contracts/input/` v1.3 生效。
- **甲登记**：`STATUS.md`（当前阶段、四域契约 row、各域契约测试 row、续十一、每人下一步）、`contracts/README.md`（签收表 input 行 + 签收进度段）、`contracts/SIGNOFF.md`（§7 状态表 + 结语）；`contracts/input/README.md`（v1.3 / 丁签收记录 / 变更记录）归乙同步；issue #2 回执已并入 `main` 并请乙同步 README、请丁开工 relation-render 19 条测试。
- **本地回归**：`main` 已快进至 `0819b48`（fetch 时清空失效代理 `HTTP(S)_PROXY=127.0.0.1:17890` 后重试；`origin/main` 引用被误写为旧 `d826533`，`git update-ref` 修正为 `0819b48`）；2026-12-19 22:11 重跑 `mvn -o -B test` **BUILD SUCCESS，109 条全绿**。
- 待：甲开工 platform v1.8（T01 任务配置发布：创建任务 / 角色分配 / 发布，契约先行 + 契约测试先红后绿）；乙同步 input README 并接 HTTP 路由；丁 relation-render 19 条契约测试；随后审计导出、人员变更审计、两库隔离、PostgreSQL 迁移与四域端到端联调。


## 上次进展（2026-12-20）

- **甲：platform v1.8 契约 + 实现 + 测试（T01 任务配置/发布 + 冻结前关系轮补齐），待丙复核。**
  ① 契约：`api-conventions.json` 细化 `POST /tasks`（`CREATE_TASK`，草稿允许缺项、字段出现即校验、同键重放同一任务）、`PUT /tasks/{id}`（`CONFIGURE_ASSIGNMENT`，仅 DRAFT + 本任务配置者 + If-Match，整份替换，已发布 409）、新增 `GET /tasks/{id}`（创建者与已分配人员可见）、`POST /tasks/{id}/publish`（T01 守卫/效果/幂等）；`states.json` T01 重写 guards/effects/sources、T06 note 补「发布允许关系轮暂缺、冻结前须补齐」、stateMachineRules 增任务草稿说明；`data-model.json` 拆出 `Task` 实体、增 INV-13；`negative-cases.json` 增 **NC-34**（命题轮不足 2 人发布 422 `VALIDATION_FAILED` 列出缺项）、**NC-35**（非配置者发布 403）、**NC-36**（同轮兼任未确认 422）、**NC-37**（已发布再发布 409 `STAGE_CLOSED`）、**NC-38**（新建阈值 0.5 → 422 `INVALID_OPERAND`）、**NC-39**（kind=`PUBLISH_TASK`：发布生成 2 个 `PENDING_CUT` 工作项、阶段一锁定、T01 迁移、`PUBLISH_TASK` 审计）、**NC-40**（kind=`PUBLISH_REPLAY`：同键同摘要重放原回执无副作用）、**NC-41**（`relationStaffRequired` 工作项关系轮未补齐冻结 409）、**NC-42**（kind=`FREEZE`：补齐后冻结 200 生成新 pRev、T06、审计），共 **42 条**；全部 platform JSON 升 v1.8。
  ② 实现：`Task`（配置、状态、`workIds`、可见性）、`TaskConfigCodec`（从 `contracts/input/task-config.schema.json` 读取 15 码/阈值 [0.05,0.30]/容差 [0,10]/文书上限 50；结构取值非法 422 `INVALID_OPERAND`，取消 SM-C 未确认与同轮兼任未确认 422 `VALIDATION_FAILED`；`apply` 整份替换；`missingForPublish` 一次列出全部缺项）、`PlatformStore.tasks` 与快照、`PlatformKernel.visibleTask/requireRoleScope/requireTaskConfigureScope/saveTask/saveWork`、`PlatformCommandController` createTask/updateTask/publishTask、`PlatformReadController.getTask`、`WorkItem.relationStaffRequired` 与 T06 守卫（发布生成的工作项冻结前须关系轮 ≥2 标注员 + 1 裁定者）；`pom.xml` 把 `contracts/input/task-config.schema.json` 作为只读资源打入 classpath。
  ③ 测试：`PlatformNegativeCasesTest` 42/42（新增 PUBLISH_TASK / PUBLISH_REPLAY / FREEZE 断言与任务状态/工作项数保持）；新增 `PlatformTaskFlowTest` 4 条（草稿→整份更新→发布生成每案工作项与分配→同键重放→已发布锁定→任务可见性 404；缺项一次列出全部；非法编码/阈值与 SM-C/兼任未确认；权限与版本顺序 400/403/404/412/428）；platform **61 条全绿**，根 `mvn -o -B test` BUILD SUCCESS（core 3 + input 26 + proposition 32 + platform 61 = **122**）。
  ④ 文档：`contracts/platform/README.md`（v1.8 状态、文件清单、速查第 10 条、契约约定新行、签收记录、变更记录 v1.8）、`contracts/README.md`、`contracts/SIGNOFF.md` §7、`features/platform/README.md`、本文件；issue #2 通知丙复核 v1.8。
- 待：丙复核 platform v1.8；丁开工 relation-render 19 条契约测试；乙同步 input README 并接 HTTP 路由；甲随后补平台其余能力（审计导出、人员变更审计、两库隔离、PostgreSQL 迁移）与四域端到端联调。

## 上次进展（2026-12-20 续二：甲复核合并 5 个 PR + platform v1.10）

- **甲复核并合并 5 个开放 PR（均先合并到 main 临时 worktree 独立复跑全仓测试，再 APPROVE + merge）**：
  - **PR #8（丙，proposition v1.2，merge `b101ca8`）**：关系确定性配对（完全一致→同操作数集合→同类型且交集：最大化配对数、再最大化交并比总和，按签名/relationId 定序）与多方 presence 严格多数/平票（1:1、2:2 → `majorityPresent=null`）；7 份 JSON 升 v1.2、样例 `algorithmVersion=consistency-v1.2`；3 个配对算例双向交换顺序 + 多方投票测试；**甲签收 proposition v1.2**。合并后 140 条全绿（proposition 37）。
  - **PR #9（丙，报告组装 + 冻结入口，merge `75a527e`）**：`ConsistencyReportAssembler`（排除数/不可比明细/空维 null/UTC 生成时间）、`PropositionWorkspace.freezeForPlatform`（新鲜事实、失败/重放零副作用）与 `findFrozenVersion(workId,pRev)`（精确复合键、历史版本状态派生、不可变元素）；样例关系 `excluded=2` 修正与 `consistency.json` 例注一致。合并后 142 条；与 #8 叠加 147 条（proposition 44）全绿。
  - **PR #10（乙，input 文档 + m=0 文案，merge `a993f8d`）**：input README 补登 v1.3 确认记录；`CutConsistencyEvaluator.ZERO_DENOMINATOR_NOTE` 与 `cut-consistency.json`/`states.json` T04 逐字一致。
  - **PR #13（乙，F1–F3 领域能力，merge `a90b406`）**：`GuideParser`（版本号优先级、PARSED/MANUAL/TEMPLATE_PASTE、GM-C 冲突待确认不阻断）、`DocumentExtractor`（三类文书锚点、caseNo 必备/去重、边界留痕）、`CutRevisionEditor`（拆分/合并/边界/四项原则/只读/预警）+ `InputCapabilitiesTest` 11；与 #10 叠加 158 条全绿（input 37）。
  - **PR #11（丁，relation-render F6，merge `887ac89`）**：`RelationValidator`（模板/环/旧成员引用 → 422 `INVALID_OPERAND` 定位原操作数；深度按关系节点计层、合法模板最长 5 层 A→S→J→M→J；6 层仅算法层验证并给 NESTING_TOO_DEEP 非阻断提示）+ 87 条测试；**NC-R-11「六层合法保存」样例在当前模板无合法可构造输入，登记待丁在 `contracts/relation-render/negative-cases.json` 澄清**；合并后 222 条、最终 main 全量 245 条（加 platform v1.10 前）/ 248 条（含 v1.10 77）。
- **platform v1.10（甲，按丙 2026-12-20 对 v1.9 的复核意见——评论 7884605884）**：
  - 丙确认 v1.8 原 4 项边界已验证闭环（135 条全绿），新提 3 项实现边界：① 任务级可见性仍用发布配置（换裁定者后 ra2 GET task 404、旧 ra 仍 200，rounds 仍旧）；② AUTO 进入待裁定后追加人员再补交写第二条 T05/T07（from=to 自环）；③ `requireWriteScope` 用 `assigned(role)` 的 computeIfAbsent 在 403 拒绝路径写空集合致快照变化，`PERSONNEL_CHANGE` 审计 before 缺 `coAssignmentAcknowledged`。
  - 契约 v1.10（全部 platform JSON 升 v1.10；NC 仍 49 条）：`api-conventions` `GET /tasks/{id}` 任务可见性派生 + works 过滤 + `currentAssignments`；assignments 更新兼任标记/裁定阶段置 PENDING_RECHECK；`states.json` T05/T07 仅待标注阶段写迁移、裁定阶段补交只改集合/计数并置 PENDING_RECHECK；stateMachineRules 增裁定阶段追加人员与任务可见性；`data-model` 增 INV-15 与 `roundCoAssignmentAck`/`beforeCoAssignmentAcknowledged`；`permissions` 补口径。
  - 实现：`PlatformKernel.visibleTask/taskVisibleTo`（DRAFT 按配置、PUBLISHED 按创建者 + 当前可见工作项）、`requireWriteScope` 用 `hasAssignment` 只读查询；`WorkItem.assignedIds/hasAssignment/roundCoAssignmentAck`；`PersonnelChange.beforeCoAssignmentAcknowledged` + 快照；`PlatformCommandController` 发布时初始化 roundAck、提交时裁定阶段只置 PENDING_RECHECK 不自环、changeAssignment 更新 ack + before/after 审计 + 裁定阶段置 PENDING_RECHECK；`PlatformReadController.getTask` 过滤可见工作项 + `currentAssignments`。
  - 测试：`PlatformPersonnelFlowTest` 由 5 增至 **8**（单案/多案可见性与明细过滤、裁定阶段补交无 T05/T07 自环、越权 finalize 403 快照不变、兼任 before=true→false 审计）；platform **77 条全绿**；root **248 条全绿**（core 3 + input 37 + proposition 44 + relation-render 87 + platform 77）。
  - 文档：`contracts/platform/README.md`（v1.10 头、速查第 12 条、契约约定新行、签收记录、变更记录 v1.10）、`contracts/README.md`、`contracts/SIGNOFF.md` §7、`features/platform/README.md`、本文件；待丙复核 v1.10。

## 上次进展（2026-12-20 续）

- **甲：platform v1.9 契约 + 实现 + 测试（按丙 v1.8 复核意见 1–4 修订），待丙复核。**
  ① 丙复核 v1.8（2026-12-20 评论 7881435507）：静态核对 42 条与 61 条全绿通过；暂缓完整通过并复现 4 项实现边界——① T01 关系轮暂缺 `requiredRelation=0`，补齐人员后应提交人数仍为 0 → AUTO 第一人即推进 T07、MANUAL 0/0 可确认；② T01 未注册/无角色用户可配置、双有效关系裁定者 T06 仍 200；③ `cutToleranceChars=4294967298` 被 `asInt()` 截断为 2 返回 200；④ T01 未持久化 taskId/docId，T06 应接入真实冻结结果。
  ② **契约 v1.9**（全部 platform JSON 升 v1.9）：`api-conventions.json` 增 `POST /works/{w}/assignments`（人员变更/补齐：本任务配置者、If-Match + Idempotency-Key、body `{round, annotatorIds[], adjudicatorId?, coAssignmentAcknowledged?, reason?}` 整份替换该轮；有效人员须已注册且持对应角色；轮次未开始可增可减、已开始只可增不可减；兼任须确认；每轮有效裁定者恰 1；成功重算应提交人数、追加 PersonnelChange、写 `PERSONNEL_CHANGE` 审计）；`states.json` T01/T05/T06/T07 与 stateMachineRules 明确每次推进按事务中当前有效分配（已分配 ∩ 已注册主体且持对应角色）计算应提交人数与提交条件、有效标注员 ≥2 且有效裁定者恰 1、0/0 不得推进、T06 成功冻结重算并清零关系轮计数；`data-model.json` 增 `PersonnelChange`、WorkItem `taskId`/`docId` 外键、INV-14；`permissions.json` CONFIGURE_ASSIGNMENT 补人员变更口径；`negative-cases.json` 增 **NC-43**（容差 4294967298 → 422 `INVALID_OPERAND`）、**NC-44**（未注册人员配置 → 422 `VALIDATION_FAILED` 列出）、**NC-45**（双关系裁定者冻结 → 409 `STAGE_CLOSED`）、**NC-46**（非配置者人员变更 403）、**NC-47**（已开始命题轮移除已提交标注员 409）、**NC-48**（人员变更未注册用户 422 列出）、**NC-49**（同轮兼任未确认 422），共 **49 条**。
  ③ **实现**：`PlatformKernel.effectiveAssigned/effectiveRequired/effectiveSubmitted/recalcStaffCounts/roundStaffProblems/relationRoundStarted/propositionRoundStarted/invalidStaffUser/requireValidTaskStaff/taskStaffProblems`（只读查询不写快照，保证被拒零副作用）、`PersonnelChange`、`WorkItem.taskId/docId/personnelChanges`、`AuditEvent` 增 `category/before/after`（FREEZE/FINALIZE/EXPORT/UNFREEZE/PERSONNEL_CHANGE 强制类别）、`PlatformCommandController`：`createTask/updateTask` 有效人员校验（字段出现即校验）、`publishTask` 再次校验 + 持久化 taskId/docId + `recalcStaffCounts`、`submitDraft`/`confirmAdvance`/`freeze`/`finalize` 按有效分配动态校验与重算、新增 `changeAssignment`（含 `parseAssignmentPayload`，字段非法 422 `INVALID_OPERAND`；无效人员/兼任/人数不足 422 `VALIDATION_FAILED`；已开始移除 409 `STAGE_CLOSED`；已定稿 409；重放原回执）；`PlatformReadController`：`GET /works/{w}` 返 taskId/docId/dRev/gRev 与有效计数、`GET /tasks/{id}` 工作项含 taskId/docId、`GET /audit-events` 支持 `category` 筛选与 before/after。
  ④ **测试**：`PlatformNegativeCasesTest` 49/49、新增 `PlatformPersonnelFlowTest` 5 条（T01 外键与视图/有效人员；AUTO 补齐→冻结→第一人 1/2 不推进、第二人 2/2 才 T07；MANUAL 零人 0/2 与 1/2 被拒、齐备确认；命题轮动态 2→3 与 PERSONNEL_CHANGE 审计/兼任标记/幂等/412/428/422；关系轮只增不减、裁定者替换）、`PlatformAuditQueryTest` 3 条、既有 `PlatformTaskFlowTest`/`PlatformSubmissionFlowTest`/`PlatformReopenFlowTest` 适配有效人员种子；platform **74 条全绿**，根 `mvn -o -B test` **BUILD SUCCESS（root 135 = core 3 + input 26 + proposition 32 + platform 74）**。
  ⑤ **文档**：`contracts/platform/README.md`（v1.9、速查第 11 条、契约约定表、签收记录、变更记录 v1.9）、`contracts/README.md`、`contracts/SIGNOFF.md` §7、`features/platform/README.md`、本文件；待丙复核 v1.9。
- 待甲复核的开放 PR：**PR #8**（proposition v1.2 关系比对确定性配对与严格多数平票，待甲签收契约）、**PR #9**（proposition 报告组装 + `freezeForPlatform`，待甲复核）、**PR #10/#13**（乙 input 文档/m=0 文案与指南解析/文书抽取/切割预警）、**PR #11**（丁 relation-render 关系文法/引用校验/嵌套深度，待甲复核）；issue #12（F6 联调：关系内容存储、graphRevision、T06 接入 `freezeForPlatform`/`findFrozenVersion`）待甲在平台侧接线。
- 待：丙复核 platform v1.9（重点：有效人员与单裁定者、人员变更路由只增不减、动态应提交人数、切点容差界限、NC-43~49 与 74 条全绿）；随后甲复核开放 PR、接入 T06 真实冻结结果与关系内容/图版本事务、审计导出、两库隔离、PostgreSQL 迁移。

## 上次进展（2026-12-20 续三：platform v1.11 按 issue #12 接线 T06 真实冻结与 F6 关系校验/内容/图版本）

- **甲：platform v1.11 契约 + 实现 + 测试（issue #12 平台侧接线，已推 main，待丙复核）。**
  ① **契约**（`contracts/platform/` 全部 JSON 升 v1.11）：
  - `api-conventions.json`：`/works/{w}/{action}` freeze 请求体 `{confirm: true[, submissionDigest, reason, guideClauses, noIssueAcknowledged]}`、事务内调命题域 `freezeForPlatform`、pRev 只取 `FreezeOutcome.result().pRev()`、`FrozenVersion` 落盘、省略 digest/理由口径与领域拒绝原码映射；
  - `/works/{w}/drafts/{d}/relations` 请求体 `{pRev, kind, operands[{role,kind,id}], relationId?, exceptionReason?, confirmationReason?}`（J/I 接受 `members` 简写）、按 `WorkItem.docId` 与 `findFrozenVersion(workId, activePRev)` 读取 ACTIVE 快照、调 `RelationValidator.validateCreate`、Rejected/Pending/需确认缺理由 422 零写入、Accepted 后同事务写关系内容/表达式/`draftRevision`/`graphRevision+1`/`graphDirty=true`/回执/审计；
  - 新增 `GET /works/{w}/drafts/{d}`（仅所有者）回读草稿修订、`boundPRev`、`graphRevision/graphDirty` 与 `relations[]`；
  - `states.json`：T06 守卫（FZ-01~12 生效、pRev 唯一来源、未绑定绑定命题工作区 409）与效果（FrozenVersion 落盘、关系轮按 `findFrozenVersion` 精确读取 ACTIVE 快照）、stateMachineRules 增跨域接线口径；`data-model.json` 增 `PropositionBinding / FrozenVersion` 实体与 **INV-16**、RelationDraft 补 `relations[]`/`graphRevision`/`graphDirty`；
  - `negative-cases.json` 增 **NC-50**（冻结携带过期提交集合摘要 FZ-10 → 409 `BASE_CHANGED`）、**NC-51**（裁定理由与已保存依据不一致 FZ-09 → 422 `VALIDATION_FAILED`）、**NC-52**（未二次确认 FZ-11 → 422）、**NC-53**（kind=`RELATION_ADD`：合法 S(p1,p2) → 200 持久化内容/表达式/图版本、GET 回读、同键重放无副作用）、**NC-54**（端点 `p_missing` 非当前快照命题 → 422 `INVALID_OPERAND` 定位操作数零写入），共 **54 条**；NC-29 重冻结补 `confirm:true` 请求体。
  ② **实现**（`features/platform/`）：新增 `kernel/PropositionBinding`（taskId/docId/dRev/gRev/cRev、文书原文、部分切割单元、启用编码、要素草稿、裁定依据、冻结历史、命题域回执与修订号）、`kernel/StoredRelation`（关系内容/表达式/告警/seq）、`kernel/PropositionBridge`（重建 `PropositionWorkspace`、成功 `applySnapshot`、`PropositionViolation` 原码映射）；`Draft` 增 `relations[]/graphRevision/graphDirty`；`PlatformStore` 增 `propositionBindings` 并纳入快照（含绑定签名与草稿关系签名）；`PlatformKernel` 增 `bindProposition/propositionBinding/submissionDigest/propositionPrerequisites`；`PlatformCommandController.freeze` 改为调 `freezeForPlatform` 并落盘快照/回执/审计（删除平台自造 pRev 的 `nextFreezePRev`）；`addRelation` 重写为请求解析 + 绑定/快照校验 + 领域校验 + 事务提交 + 表达式生成（`S(p1, p2)`、J/I 按显示序号、内层关系展开）；`PlatformReadController` 增 `GET /works/{w}/drafts/{d}`、`GET /works/{w}` 增 `submissionDigest`/`pRevHistory`。
  ③ **测试**：`PlatformNegativeCasesTest` 54/54；新增 `PlatformIntegrationFlowTest` 4 条（真实冻结 pRev-* 与 FrozenVersion 落盘/回执/重放/GET 视图；confirm/摘要/依据/KEY_REUSED 拒绝映射与零副作用；合法 S/非法端点/重复同型/S-A 冲突与例外理由/跨类型告警需确认/J 成员简写与表达式/图版本/草稿回读/他人 404/重放；缺失 ACTIVE 快照 409 不回退）；`PlatformPersonnelFlowTest` 与 `PlatformReopenFlowTest` 适配真实冻结（重冻结断言 `pRev-*`、旧 P-03 归档 SUPERSEDED、新版本 ACTIVE）；platform **86 条全绿**，根 `mvn -o -B test` **BUILD SUCCESS（core 3 + input 37 + proposition 44 + relation-render 87 + platform 86 = 257）**。
  ④ **文档**：`contracts/platform/README.md`（v1.11 头、文件清单、速查第 13 条、契约约定新行、签收记录、变更记录 v1.11）、`contracts/README.md`、`contracts/SIGNOFF.md` §7、`features/platform/README.md`、本文件；待丙复核 v1.10 与 v1.11。
- 待：丙复核 platform v1.10 与 v1.11（重点：真实冻结 pRev 与快照落盘、领域拒绝映射不泄露、关系校验/内容/图版本/回读、缺失快照不回退；`PropositionBinding` 正式建置待乙切割/原文与丙草稿/裁定依据接入）；随后甲推进审计导出、两库隔离、PostgreSQL 迁移与四域端到端联调；丁补 NC-R-11 可构造样例澄清（issue #14）。

## 上次进展（2026-12-20 续四：platform v1.12 修冻结硬门禁 + 复核合并 PR #16/#17）

- **复核并合并两个实现级 PR（独立 worktree 合并 main 后跑 `mvn -o -B test` 全绿 + `git diff --name-only` 仅本域 + 无契约/错误码/字段/枚举新增）**：
  - **PR #16（丙，`26ea626`）**：`PropositionWorkspace` 新增兼容构造重载恢复 `priorPersonalDrafts` / `priorSubmissions` + 测试/README；合并后 258 条全绿（proposition 45）。
  - **PR #17（丁，`ee75e2f`）**：`RelationNormalizer`（纯命题 J/I 按显示序号重编号、S/A/M 保持角色、内层结构展开）+ 88 条测试 + README；合并后 345 条全绿（relation-render 175）。混排 J 展示位次差异已注明由平台 v1.12 统一按「命题在前、关系在后」处理。
- **platform v1.12（甲，按丙复核 v1.11 评论 7885444395 与丁 issue #12 评论 7886933967）**：
  ① **FZ-10 硬门禁**：`freezePayload` 移除「省略 digest 用服务端当前摘要」默认值；`submissionDigest` 缺失/null/非字符串/空串/空白由命题域返回 422 `INVALID_OPERAND`（NC-55/56），非空但不符仍 409 `BASE_CHANGED`（NC-50）；
  ② **FZ-12 硬门禁**：`PlatformKernel.propositionPrerequisites(work, noIssueAcknowledged)` 由控制器从请求显式 `noIssueAcknowledged` 布尔解析（缺失/null/false 均 false，仅显式 true 生效）；全文无 IS 未显式确认 → 422 `VALIDATION_FAILED`（NC-57/58），有 IS 命题集无需该确认仍可冻结（`PlatformIntegrationFlowTest` 新增正向用例）；
  ③ **关系操作数规范顺序（回应丁 issue #12 意见 1~3）**：校验失败 details 保留请求位次（`operands[i]` 自 1 计；`members` 简写同序映射 1 起，故第 2 项缺失为 `operands[2]`/objectId=missing）；校验通过后 `canonicalizeOperands` 对 J/I 按「命题按显示序号升序在前、关系引用按 id 升序在后」重排并自 1 重编号保存/回显/生成表达式（如 `J(p1, p2)`、`J(p2, M(p1, p3))`），S/A/M 保持角色与请求位次；
  ④ 全部 platform JSON 升 v1.12；NC-29/42/51/52 请求体补 `submissionDigest: "{{current}}"`（NC-29/42 补 `noIssueAcknowledged:true`），新增 NC-55~58（共 58 条）；`ContractCaseSupport` 以 `PropositionBridge.submissionDigest(work)` 替换占位；人员/回退/集成流程测试补摘要与显式确认；
  ⑤ 文档：`contracts/platform/README.md`（v1.12、速查第 14 条、契约约定新行、签收记录、变更记录）、`contracts/README.md`、`contracts/SIGNOFF.md` §7、`features/platform/README.md`、本文件；待丙复核 v1.12。
- 其他动态：乙（徐凡）2026-12-20 在 issue #14 确认 NC-R-11「合法模板边界 + 独立深度算法」口径（保留编号与 19 项总数），待丁单独提契约 PR；丙在 issue #15 登记 v1.10 非阻断联调边界（非创建者 tasks.documents 元数据过滤、角色撤销后可见性按当前有效分配、裁定阶段同人补交置 PENDING_RECHECK、冻结/定稿等阶段转换清理子标记、GET 工作项暴露 subFlags），归入平台后续修订。
- 待：丙复核 platform v1.12；甲随后处理 issue #15 的可见性/PENDING_RECHECK 生命周期，再推进审计导出、两库隔离、PostgreSQL 迁移与四域端到端联调（命题绑定正式建置待乙切割/原文与丙草稿/裁定依据接入，PR #16 已提供个人草稿/提交历史恢复入口）。

## 上次进展（2026-12-20 续五：丙复核 platform v1.12 通过）

- **丙（修源）2026-12-20 21:57 复核 platform v1.12 通过**（issue #2 评论 `7887980210`，main `f5e5393`）：静态核对 9 份版本化 JSON 均为 v1.12、58 条 NC ID 无重复；独立复跑根 `mvnw.cmd -o -B test` **351/351**（core 3 + input 37 + proposition 45 + relation-render 175 + platform 91，含 NC 58/58、集成 5/5）。另用独立 Spring MVC 入口 + 平台绑定种子（每次比对 `PlatformStore.snapshot`）复测：缺失/null/空串/空白/数字/对象 `submissionDigest` → 422 `INVALID_OPERAND` 零写入；过期非空 → 409 `BASE_CHANGED`；全文无 IS + 缺失/null/false/字符串 `"true"`/数字 1 的 `noIssueAcknowledged` → 422 `VALIDATION_FAILED`；同键修正为显式布尔 true → 200 真实 pRev；有 IS 省略 ack → 200；纯命题 J/I 输入 `[p2,p1]` → 存储/回执/GET 均 p1@1、p2@2、表达式 `J(p1,p2)`/`I(p1,p2)`；混排 `[R-01,p2]` → `J(p2,M(p1,p3))`、`graphRevision=2`。结论：**认可 v1.12 契约与当前内存态实现，FZ-10/FZ-12 闭环**；正式绑定、真实裁定前提、PostgreSQL 与并发事务仍按四域端到端联调验收；**issue #15 四项确认按 v1.13 处理**；**PR #18（丙，`618bed3`，从比对结果组装一致率报告 FR-F12-01~05，仅改 `features/proposition/`，实现级）待甲抽查**。
- 甲已完成登记：`contracts/platform/README.md`、`contracts/README.md`、`contracts/SIGNOFF.md` §7、`features/platform/README.md`、本文件；issue #2 回复确认。
- **甲：抽查并合并 PR #18（丙，`618bed3` → merge `6798e11`，`merge(proposition): 从比对结果组装一致率报告（FR-F12-01~05，PR #18）`）**：实现级 PR（仅 `features/proposition/`：README + `ConsistencyReportAssembler.assembleFromComparisons` 31 行 + 2 条测试 60 行，未触 `contracts/**` 与共享内核）。独立 worktree `D:/review-wt/pr18` 以 main `b1cdaa8` 合入后跑 `mvn -o -B test` **BUILD SUCCESS，353 条全绿**（core 3 + input 37 + proposition 47 + relation-render 175 + platform 91）；口径抽查：要素单位 = 已配对 + 各单侧（同一配对多差异仅一个分母，仅 LABEL/BOUNDARY 均通过才计一致，ORDER/归属差异不改得分），关系复用 `RelationComparison.compare`（完全匹配/差异配对/单侧各计一次，依赖未对齐关系经 `notComparable` 排除不进分母，不可解析仍 `PropositionViolation`），与 proposition v1.2 `independentUnits` 一致，无新增错误码/字段/枚举；GitHub Review APPROVE（id `6430579204`）后合并。
- 待：甲处理 issue #15 四项（platform v1.13 契约先行：非创建者 `documents` 过滤、角色撤销后按当前有效分配判定可见性、裁定阶段同人补交置 `PENDING_RECHECK`、阶段转换清理不属于新状态的子标记、`GET /works` 暴露 `subFlags` + 补 NC 与测试）→ 审计导出、两库隔离、PostgreSQL 迁移、四域端到端联调。

## 复核触发规则（2026-12-20 起）

1. **复核范围分两类**：
   - **契约级 PR**：改动 `contracts/**` 或共享内核（路由/认证/迁移/`argument-core`）→ 必须对应域 owner 逐条复核 + 签收。
   - **实现级 PR**：只改自己 `features/<域>/`、`contracts/**` 未改、契约测试全绿、未越目录 → owner 自查 + 抽查即可合并，不逐条复核。
2. **自动门禁**（实现级 PR 满足即视同通过）：
   - `mvn -o -B test` 全绿（含该域契约测试）；
   - `git diff --name-only` 未触碰他域目录与 `contracts/`；
   - 无新增错误码/字段/枚举（有则先改契约）。
3. **争议裁决**：直接按优先级定稿，不再反复讨论——指南 v1.2 > SRS v4.0 > 设计 V5.0 > 用例 V1.1。
4. **新增发现**：非阻断项一律记 issue，不在当前 PR 内反复协商。
5. **过渡**：开放 PR（#8/#9/#10/#11/#13）按此规则重分类处理——实现级先合、契约级逐条看；已按旧流程复核完的（platform v1.9）视为已通过，不重走。

## 每人现在做的一件事（按顺序）

1. **甲（何亚伦）**：platform v1.12 已由丙复核通过（评论 7887980210，root 351 全绿），复核记录已登记；PR #16/#17 已合并。下一步：① PR #18 已抽查合并（`6798e11`，proposition 47、root 353 全绿）；② platform v1.13 = issue #15 四项（非创建者 `GET /tasks/{id}` 的 `documents` 按可见 work 过滤、角色撤销后可见性按当前有效分配、裁定阶段同人补交置 `PENDING_RECHECK`、冻结/定稿/回退等阶段转换清理不属于新状态的子标记、`GET /works/{w}` 暴露 `subFlags`），契约先行（改 `contracts/platform/**` + 补 NC）后实现；③ 随后审计导出、两库隔离、PostgreSQL 迁移、四域端到端联调（命题绑定正式建置待乙切割/原文与丙草稿/裁定依据接入）。
2. **乙（徐凡）**：`input/` 已签收归你独占；PR #4 已合并，PR #10/#13 已复核合并（input 37 条全绿）。下一步：将输入域 HTTP 路由/认证/幂等接入平台内核（对接平台 T01 生成的 `PENDING_CUT` 工作项与 `POST /works/{w}/assignments`），补指南/文书导入与切分剩余能力。
3. **丙（修源）**：① platform v1.10~v1.12 复核均已通过（v1.12 评论 7887980210，root 351）；issue #15 四项已确认按 v1.13 处理；② PR #18 已由甲抽查合并（`6798e11`，proposition 47）；③ 请配合平台 T06/命题绑定正式建置（issue #12）与页面接线。
4. **丁（王贵晨）**：① PR #11（F6 关系文法/引用校验/嵌套深度，87 条）已复核合并；请在 `contracts/relation-render/negative-cases.json` 澄清 NC-R-11「六层合法保存」样例（当前六类模板合法最长 5 层，深度算法与 NESTING_TOO_DEEP 提示保留）并补 `features/relation-render/README.md` 现状；② `relation-render/` 已归你独占：继续 F7 关系比对/差异定位、F8 图示渲染与 SVG/PNG/PDF/CSV/JSON 导出（契约 19 条测试随联调收口）。

## 顺序（硬依赖，不许颠倒）

签收契约（**4/4 已完成**）→ 骨架与一键环境（已落）→ 各域契约测试先红 → 端到端空壳 → 闸门 1（第 6 周）→ 填功能 → 闸门 2（第 10 周）。
砍需求顺序：F3 → 定稿回退 → F16 审计 → 教学模式 F9–F13（**不砍** F5 冻结、F8 导出）。
回执未齐不用干等：已签收或本域 owner 可直接在自己 `features/<域>/` 开工契约测试。

## 地图

- 契约与签收：`contracts/README.md`、`contracts/SIGNOFF.md`、issue #2
- 工程骨架与启动：`README.md`「工程骨架与本地启动」；`./mvnw -B package`（Windows cmd/PowerShell 用 `mvnw.cmd`）；测试 `./mvnw test`
- 目录归属：`AGENTS.md` §3；本域代码只写进 `features/<域>/`（前端 `frontend/src/features/<域>/`），不碰他人目录与 `contracts/`
- 基线文档：根目录四份 + 指南 + 分工方案；读取方式见 `AGENTS.md` §1（docx 用 python-docx、pdf 用 PyMuPDF）
