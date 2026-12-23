# 输入域金标准演示数据包（乙 / 徐凡）

本目录收录分工方案 V2.0 与 `README.md` 规定的输入域（`input/`）金标准交付物，供全组开发、联调与丁（`relation-render/`）交叉验收直接引用；全部文件已通过 `InputDemoGoldenSetTest` 自动化校验（原文 UTF-16 坐标、SHA-256 `quoteHash`、初切/编辑/一致性指标与 15 码标签字典 100% 机算对齐）。

## 文件清单

| 文件 | 类型 / 契约对齐 | 说明 |
|---|---|---|
| `demo-01-ordinary-judgment.txt` | `ORDINARY_JUDGMENT`（`extraction-range.json` v1.4） | 脱敏一审民事判决书（`(2026)苏0106民初9001号`，劳务合同纠纷），含「本院认为，」至「判决如下：」清晰锚点、唯一争议焦点 `IS`、双引号合同约定 `SM-C` 及参照指南 v1.2 §7 的多句说理结构 |
| `demo-01-gold-cut.json` | `cut-structure.json` / `cut-consistency.json` v1.4 | 文书一元数据、裁判理由全文区间 `[310, 641)`、双人个人切割版（`ann1` 16 单元 / `ann2` 15 单元，差异率 `1/14.5 ≈ 0.0690 ≤ 0.10` `PASS`，指南双人一致率 `28/29 ≈ 96.55%`）与裁定者 `UNIFIED` 金标准切割版（含末句 `TOO_SHORT` 保留理由） |
| `demo-01-frozen-pRev.json` | `contracts/proposition/versioning.json` / `proposition-structure.json` v1.2 | 文书一完整已冻结命题集样例 JSON（`P-01`，`status=ACTIVE`，19 字段齐全，16 要素覆盖 `IS`/`GM-L`/`SM-C`/`SM`/`SF`，全真实 UTF-16 半开区间与全真实 lowercase 64 位 SHA-256 `quoteHash`，与平台 `ExportBridge` EX-A5 / `PropositionWorkspace.hash` 同源） |
| `demo-02-reference-case.txt` | `REFERENCE_CASE`（`extraction-range.json` v1.4） | 脱敏参考案例（入库编号 `2026-07-2-109-001`，房屋租赁合同纠纷），含「裁判理由」→「裁判要旨」章节边界、双段说理、分号初切（R-CUT-01）、中文双引号内含句号法条不切（R-CUT-02）与过渡语词「综上所述，」 |
| `demo-02-gold-cut.json` | `cut-structure.json` / `cut-consistency.json` v1.4 | 文书二元数据、裁判理由全文区间 `[194, 437)`、正反两组切割比对（`ann1` vs `ann2` 差异率 `0.0` `PASS`；`ann1` vs `ann3` 差异率 `4/7 ≈ 0.5714 > 0.10` `FAIL_ALIGNING`）与 `UNIFIED` 金标准切割版 |
| `demo-02-frozen-pRev.json` | `contracts/proposition/versioning.json` v1.2 | 文书二完整 19 字段已冻结命题集样例 JSON（10 要素覆盖 `IS`/`GM-L`/`SM-C`/`SF`/`SM`，真实 UTF-16 与 64 位小写 SHA-256 `quoteHash`） |
| `demo-03-guidance-case.txt` | `GUIDANCE_CASE`（`extraction-range.json` v1.4） | 脱敏指导性案例（`指导案例901号`，合同解除电子送达与签收记录纠纷），补齐全部三类文书及 FR-F9-05 所需 `GF`（一般事实判断）与 `GM-I`（法律解释） |
| `demo-03-gold-cut.json` | `cut-structure.json` / `cut-consistency.json` v1.4 | 文书三元数据、裁判理由全文区间、10 单元金标准切分与 `UNIFIED` 统一切割版（显式声明 `coordinateBasis: "REASONING_LOCAL"`） |
| `demo-03-frozen-pRev.json` | `contracts/proposition/versioning.json` v1.2 | 文书三完整 19 字段已冻结命题集样例 JSON（10 要素覆盖 `IS`/`SM-C`/`GM-I`/`GF`/`GM-L`/`SF`/`SM`，全真实 UTF-16 与 64 位小写 SHA-256 `quoteHash`，供丙复核 FZ-03~07 与丁 F9 接入） |

## 本地快速验证步骤

```powershell
# 运行输入域全部契约测试、能力测试与本目录金标准回归测试
.\mvnw.cmd -B -pl features/input -am test
```

或仅运行本目录金标准回归测试：

```powershell
.\mvnw.cmd -B -pl features/input -Dtest=InputDemoGoldenSetTest test
```
