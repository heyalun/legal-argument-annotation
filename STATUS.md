# STATUS — 当前状态与下一步（每次进展由甲更新）

> **读的顺序**：`AGENTS.md`（规则）→ 本文件（现状与你的动作）→ 你域的 `features/<域>/README.md` 与 `contracts/<域>/README.md`。
> 更新：2026-12-19，甲（何亚伦）。所有动态信息以本文件为准；本文件没写的不要自己脑补。

## 当前阶段

第 1 周：**契约签收 3/4——`relation-render/`、`platform/` 已签收，`proposition/` 已认领；`input/` 丁核对 v1 后暂缓签收，甲已按意见出 v1.1 待丁复核**。平台域 v1.1 修订已落；业务实现按域开工。

| 事项 | 状态 |
|---|---|
| 四域契约（`contracts/`） | 已入 `main`；签收回执见 **issue #2**：`relation-render/` 已签收（乙 2026-12-19）；**`platform/` 已签收（丙 2026-12-19）并按签收意见出 v1.1**（幂等回执前移、`ADJUDICATION_DRAFT` 适用状态补齐、增 NC-15/16，待丙复核）；**`proposition/` 已认领（丙 2026-12-19）**，Q-05（权重 0 除零）待丙修订；`input/` 丁核对 v1 后暂缓签收（同意 I-01~I-03；I-04 建议按文书类型定必填并明确案号来源/去重；提 5 项问题），甲已出 v1.1（18 条用例，修 R-TASK-08/13、80% 门禁、NC-IN-04/07、caseNo），待丁复核 |
| 工程骨架（`argument-core` + `features/*` + `frontend/` + `compose.yaml` + `mvnw`） | PR #1 已并入 `main`；启动见 `README.md`「工程骨架与本地启动」 |
| 各域契约测试（`negative-cases.json` → 自动化） | 未开始（各 owner 在自己 `features/<域>/` 第一件事，先红再实现）：platform 16 条、proposition 14 条、relation-render 19 条、input 18 条（v1.1 增 NC-IN-18） |
| 端到端空壳（导入→切分→标注→裁定→冻结→关系→定稿→导出） | 未开始 |
| 闸门 1（第 6 周：文书→两人标注→裁定→冻结） | 未到 |
| 闸门 2（第 10 周：建任务→导出图示） | 未到 |

## 上次进展（2026-12-19）

- 乙（徐凡）在 issue #2 签收 `relation-render/`：核对 v1 与 19 条 `negative-cases.json` 无异议；同意 RR-01（A→A 按 422 拒绝）、RR-02（简称 ≤20 字符）、RR-03（默认投影）、D-04（JPG/XLSX 不阻断）。
- **丙（修源）在 issue #2 签收 `platform/` 并认领 `proposition/`**：核对两域 v1 与各 14 条用例、样例 Schema、一致率 3 算例复算一致（65.00%、75.00%、67.50%）；P-02、P-05 同意；Q-01~Q-04 确认；附 3 条边界意见——① `gates.json` 判定顺序把幂等放太靠后（与 NC-14、NC-P-07、UC17 5d、设计 §6.7.2 冲突）；② `ADJUDICATION_DRAFT` 适用状态缺待要素标注 / 待关系标注，并补首份提交可起草、未全员不得冻结/定稿的用例；③ `consistency.json` 权重为 0 时有效权重和可能为 0 除零（归丙修订）。
- 甲确认第 1、2 项并出**平台 v1.1**：`gates.json` 判定顺序改 7 步（认证 → 可见性 → 幂等回执 → 写权限 → 门禁 → 版本 → 载荷）；`states.json` 的 `ADJUDICATION_DRAFT` appliesToStates 增 `PENDING_ELEMENT_ANNOTATION`、`PENDING_RELATION_ANNOTATION`；`negative-cases.json` 增 NC-15、NC-16（共 16 条）；全部平台 JSON `contractVersion` 升 v1.1；P-02 / P-05 标已确认；签收表 / SIGNOFF / 本文件 / proposition README（认领 + Q-01~Q-04 确认 + Q-05 登记）已同步。待丙在 issue #2 复核 v1.1。

## 上次进展（2026-12-19 续）

- **丁（王贵晨）核对 `input/` v1，暂缓签收**：同意 I-01（指南句号+分号初切）、I-02（JG/AS 例外保留、人工校正）、I-03（生成无标签初始 U 单元）；I-04 建议按文书类型分别定必填字段并明确指导性/参考案例案号来源与去重；另提 5 项问题：① R-TASK-08/13 发布条件冲突 ② 双人 80% 需与 SRS 差异率门禁统一 ③ NC-IN-04 编码冲突阻断与 SR-F1-04 不一致 ④ NC-IN-07 同号覆盖规则与错误码需统一 ⑤ 指导性/参考案例缺 caseNo 与下游渲染/导出衔接。
- **甲出 `input/` v1.1**（待丁复核）：R-TASK-13 发布只校验命题轮（关系轮允许暂缺、命题冻结前补齐，R-TASK-08）；`cut-consistency.json` 明确放行只看 SRS 差异率（设计 §10.4.2），指南 80% 仅人工核对证据，差异率超标时一致率 >80% 也不放行；NC-IN-04 改按 SR-F1-04 编码冲突待确认不阻断；NC-IN-07 统一 422 `VALIDATION_FAILED`（默认另存、原版本保留、待确认绑定），新增 NC-IN-18 已绑定版本同号覆盖 409 `STAGE_CLOSED`；`extraction-range.json` 三类文书统一必填 `caseNo`（普通=首部案号；指导性案例=指导案例编号如「指导案例1号」未载明补录；参考案例=入库编号，`databaseNo` 并入）+ `caseNoPolicy`；登记 I-06（UC03 验收句与 FR-F2-07 冲突，按 FR-F2-07）、I-07（同号覆盖口径分层）；全部 input JSON 升 v1.1。

## 每人现在做的一件事（按顺序）

1. **丁（王贵晨）**：`input/` 已按你的 5 条意见 + I-04 出 **v1.1**——请复核 `contracts/input/README.md` 变更记录与 18 条 `negative-cases.json`（重点 NC-IN-04/07/18、`cut-consistency.json` gateAuthority、`extraction-range.json` caseNoPolicy）；无异议在 **issue #2** 评论「签收：王贵晨 日期」，顺带确认 I-04/I-06/I-07。同时 `relation-render/` 已归你独占：在 `features/relation-render/` 先写 19 条 `negative-cases.json` 的契约测试（先红）再实现关系文法 / 渲染 / 导出。
2. **丙（修源）**：已签 platform、已认领 proposition。① 在 issue #2 复核平台 v1.1（`gates.json` / `states.json` / `negative-cases.json` 修订）；② 以 owner 身份修订 `contracts/proposition/consistency.json`（Q-05：仅一维可比较时有效权重归一为 1、直接取该维度一致率；两维都不可比才「无可比数据」；补边界算例）并升 v1.1；③ 在 `features/proposition/` 先写 14 条契约测试（先红）再实现命题标注 / 比对裁定 / 冻结。
3. **甲（何亚伦）**：平台 v1.1 已落；开工平台域实现——在 `features/platform/` 先写 `contracts/platform/negative-cases.json`（16 条）的契约测试（先红），再按 v1.1 的 7 步判定顺序实现认证 + 7 类角色 + 权限矩阵（`contracts/platform/permissions.json`）+ `Idempotency-Key` / `If-Match` 校验 + 状态门禁（`contracts/platform/gates.json`）；Docker 就绪后验证 `compose.yaml`。
4. **乙（徐凡）**：`relation-render/` 已签收不用再动；`input/` v1.1 待丁复核（勿改 `contracts/input/`）；可在 `features/input/` 先写 `contracts/input/negative-cases.json`（18 条）的契约测试（先红），再实现指南导入 / 文书导入 / 切分（含 caseNo 统一主键）。

## 顺序（硬依赖，不许颠倒）

签收契约 → 骨架与一键环境（已落）→ 各域契约测试先红 → 端到端空壳 → 闸门 1（第 6 周）→ 填功能 → 闸门 2（第 10 周）。
砍需求顺序：F3 → 定稿回退 → F16 审计 → 教学模式 F9–F13（**不砍** F5 冻结、F8 导出）。
回执未齐不用干等：已签收或本域 owner 可直接在自己 `features/<域>/` 开工契约测试。

## 地图

- 契约与签收：`contracts/README.md`、`contracts/SIGNOFF.md`、issue #2
- 工程骨架与启动：`README.md`「工程骨架与本地启动」；`./mvnw -B package`（Windows cmd/PowerShell 用 `mvnw.cmd`）；测试 `./mvnw test`
- 目录归属：`AGENTS.md` §3；本域代码只写进 `features/<域>/`（前端 `frontend/src/features/<域>/`），不碰他人目录与 `contracts/`
- 基线文档：根目录四份 + 指南 + 分工方案；读取方式见 `AGENTS.md` §1（docx 用 python-docx、pdf 用 PyMuPDF）
