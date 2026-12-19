# STATUS — 当前状态与下一步（每次进展由甲更新）

> **读的顺序**：`AGENTS.md`（规则）→ 本文件（现状与你的动作）→ 你域的 `features/<域>/README.md` 与 `contracts/<域>/README.md`。
> 更新：2026-12-19，甲（何亚伦）。所有动态信息以本文件为准；本文件没写的不要自己脑补。

## 当前阶段

第 1 周：**纯契约 + 骨架已就位；签收进度 1/4（`relation-render/` 已签收），等其余 3 项回执**。业务实现按域陆续开工。

| 事项 | 状态 |
|---|---|
| 四域契约 v1（`contracts/`） | 已入 `main`；签收回执见 **issue #2**：**`relation-render/` 已签收（乙 徐凡 2026-12-19，RR-01~RR-03、D-04 同意按 v1）**；`platform/` 待丙签、`input/` 待丁签、`proposition/` 待丙认领 |
| 工程骨架（`argument-core` + `features/*` + `frontend/` + `compose.yaml` + `mvnw`） | PR #1 已并入 `main`；启动见 `README.md`「工程骨架与本地启动」 |
| 各域契约测试（`negative-cases.json` → 自动化） | 未开始（各 owner 在自己 `features/<域>/` 第一件事，先红再实现） |
| 端到端空壳（导入→切分→标注→裁定→冻结→关系→定稿→导出） | 未开始 |
| 闸门 1（第 6 周：文书→两人标注→裁定→冻结） | 未到 |
| 闸门 2（第 10 周：建任务→导出图示） | 未到 |

## 上次进展（2026-12-19）

- 乙（徐凡）在 issue #2 签收 `relation-render/`：「签收：徐凡 2026-12-19」，已核对 v1 与 19 条 `negative-cases.json`，无异议；同意 RR-01（A→A 按 422 拒绝）、RR-02（简称 ≤20 字符）、RR-03（默认投影）、D-04（JPG/XLSX 不阻断）。
- 甲已登记：`contracts/README.md` 签收表、`contracts/relation-render/README.md`、`contracts/SIGNOFF.md` §7、本文件。`relation-render/` 即归丁独占，甲不再改该目录。

## 每人现在做的一件事（按顺序）

1. **丙（修源）**：在 **issue #2** 评论「签收：修源 日期」签 `platform/`（顺带表态 P-02、P-05），并评论「认领：修源 日期」认领 `proposition/`（顺带确认 Q-01~Q-04）——对照 `contracts/<域>/README.md`「主要来源」回查基线 + 逐条看本域 `negative-cases.json`。签完即该域 owner，随后在 `features/proposition/` 先写契约测试。
2. **丁（王贵晨）**：在 **issue #2** 评论「签收：王贵晨 日期」签 `input/`（顺带表态 I-01~I-04）；同时 `relation-render/` 已由乙签收归你独占，可在 `features/relation-render/` 先写 19 条 `negative-cases.json` 的契约测试（先红）再实现关系文法 / 渲染 / 导出。
3. **甲（何亚伦）**：签收登记已完成（本次提交）；现在开工平台域——在 `features/platform/` 先写 `contracts/platform/negative-cases.json`（14 条）的契约测试（先红），再实现认证 + 7 类角色 + 权限矩阵（`contracts/platform/permissions.json`）+ `Idempotency-Key` / `If-Match` 校验 + 判定顺序与状态门禁（`contracts/platform/gates.json`）；Docker 就绪后验证 `compose.yaml`。
4. **乙（徐凡）**：`relation-render/` 已签收不用再动；在 `features/input/` 先写 `contracts/input/negative-cases.json`（17 条）的契约测试（先红），再实现指南导入 / 文书导入 / 切分。

## 顺序（硬依赖，不许颠倒）

签收契约 → 骨架与一键环境（已落）→ 各域契约测试先红 → 端到端空壳 → 闸门 1（第 6 周）→ 填功能 → 闸门 2（第 10 周）。
砍需求顺序：F3 → 定稿回退 → F16 审计 → 教学模式 F9–F13（**不砍** F5 冻结、F8 导出）。
回执未齐不用干等：已签收或本域 owner 可直接在自己 `features/<域>/` 开工契约测试。

## 地图

- 契约与签收：`contracts/README.md`、`contracts/SIGNOFF.md`、issue #2
- 工程骨架与启动：`README.md`「工程骨架与本地启动」；`./mvnw -B package`（Windows cmd/PowerShell 用 `mvnw.cmd`）；测试 `./mvnw test`
- 目录归属：`AGENTS.md` §3；本域代码只写进 `features/<域>/`（前端 `frontend/src/features/<域>/`），不碰他人目录与 `contracts/`
- 基线文档：根目录四份 + 指南 + 分工方案；读取方式见 `AGENTS.md` §1（docx 用 python-docx、pdf 用 PyMuPDF）
