# STATUS — 当前状态与下一步（每次进展由甲更新）

> **读的顺序**：`AGENTS.md`（规则）→ 本文件（现状与你的动作）→ 你域的 `features/<域>/README.md` 与 `contracts/<域>/README.md`。
> 更新：2026-12-19，甲（何亚伦）。所有动态信息以本文件为准；本文件没写的不要自己脑补。

## 当前阶段

第 1 周：**纯契约 + 骨架已就位，等签收回执**。业务实现尚未开始。

| 事项 | 状态 |
|---|---|
| 四域契约 v1（`contracts/`） | 已入 `main`；签收回执见 **issue #2**（丙/丁/乙 签收，丙 认领） |
| 工程骨架（`argument-core` + `features/*` + `frontend/` + `compose.yaml` + `mvnw`） | PR #1 已并入 `main`；启动见 `README.md`「工程骨架与本地启动」 |
| 各域契约测试（`negative-cases.json` → 自动化） | 未开始（签收后各 owner 第一件事） |
| 端到端空壳（导入→切分→标注→裁定→冻结→关系→定稿→导出） | 未开始 |
| 闸门 1（第 6 周：文书→两人标注→裁定→冻结） | 未到 |
| 闸门 2（第 10 周：建任务→导出图示） | 未到 |

## 每人现在做的一件事（按顺序）

1. **全员**：在 **issue #2** 回签收/认领（每域 1–2 小时）——对照本域 `contracts/<域>/README.md`「主要来源」逐条回查基线 + 逐条看本域 `negative-cases.json`；顺带对本域待确认项表态（丙 P-02/P-05、丁 I-01~I-04、乙 RR-01~RR-03 + D-04）。签收步骤见 `contracts/SIGNOFF.md`。
2. **甲（何亚伦）**：回执齐后更新 `contracts/README.md` 签收表与 `contracts/SIGNOFF.md`；随后实现认证与 7 类角色 + `Idempotency-Key` / `If-Match` 校验 + 状态门禁判定顺序（`contracts/platform/gates.json`）；Docker 就绪后验证 `compose.yaml`。
3. **乙（徐凡）**：`features/input/` 内先写契约测试（`contracts/input/negative-cases.json`，17 条）再实现指南导入 / 文书导入 / 切分。
4. **丙（修源）**：`features/proposition/` 内先写契约测试（`contracts/proposition/negative-cases.json`）再实现命题标注 / 比对裁定 / 冻结。
5. **丁（王贵晨）**：`features/relation-render/` 内先写契约测试（`contracts/relation-render/negative-cases.json`，19 条）再实现关系文法 / 渲染 / 导出。

## 顺序（硬依赖，不许颠倒）

签收契约 → 骨架与一键环境（已落）→ 各域契约测试先红 → 端到端空壳 → 闸门 1（第 6 周）→ 填功能 → 闸门 2（第 10 周）。
砍需求顺序：F3 → 定稿回退 → F16 审计 → 教学模式 F9–F13（**不砍** F5 冻结、F8 导出）。

## 地图

- 契约与签收：`contracts/README.md`、`contracts/SIGNOFF.md`、issue #2
- 工程骨架与启动：`README.md`「工程骨架与本地启动」；`./mvnw -B package`（Windows cmd/PowerShell 用 `mvnw.cmd`）；测试 `./mvnw test`
- 目录归属：`AGENTS.md` §3；本域代码只写进 `features/<域>/`（前端 `frontend/src/features/<域>/`），不碰他人目录与 `contracts/`
- 基线文档：根目录四份 + 指南 + 分工方案；读取方式见 `AGENTS.md` §1（docx 用 python-docx、pdf 用 PyMuPDF）
