# contracts/proposition/ — 命题域契约 v1.1（owner：丙 / 修源；v1 起草：甲 / 何亚伦）

**状态：v1 已认领（丙 修源 2026-12-19，issue #2；甲视同已签）；v1.1 已修订 Q-05，待甲复核。**本目录对所有人与所有 AI 只读；只有 owner（丙）能改，改动走 PR + 契约测试。

本域把「多份标注 → 可信结论」这一段落成机读文件：命题结构、差异判定表（正式命题三类 / 正式关系三类 / 教学四类）、裁定与冻结/定稿校验清单、pRev 与版本定义、一致率口径（6:4 可配）。

- **起草**：甲（何亚伦）统一起草四域 v1，避免公共词表对不齐
- **签收人**：按分工方案 V2.0 交叉签收——`proposition/` 的签收人是甲（何亚伦）本人（丙是 owner）；v1 由甲起草，视同甲已签，**只需丙以 owner 身份认领**（见 `../SIGNOFF.md`）
- **认领结果**：丙（修源）2026-12-19 认领（issue #2），核对 v1 与 14 条 `negative-cases.json` 无异议，确认 Q-01~Q-04；提出 1 条边界意见 Q-05（`consistency.json` 权重允许 0/1 时可能除零），由丙以 owner 身份修订 v1.1，待甲复核
- **签收后**：本域归丙独占；甲不再改本目录

## 文件清单

| 文件 | 内容 | 主要基线来源 |
|---|---|---|
| `proposition-structure.json` | 三层数据：`PROPOSITION_DRAFT`（个人草稿）/ `SUBMISSION`（个人提交快照）/ `P_REV_ELEMENT`（冻结命题要素）；Element 字段（elementId 稳定 ID、displayNo、start16/end16、typeCode、quoteHash、reason、flags、sourceRefs）；R-PROP-01~13 | 设计 表 6-2、§3.4–3.5；SRS FR-F4-02/06/08/09/10/11、FR-F3-06、GR-8、CR-05/06、GR-6/7；UC05/UC12；`input/label-dictionary.json` |
| `difference-rules.json` | 参数（对齐阈值 0.50、边界容差 ±2、未匹配提示 30%）；**命题三类**（LABEL_MISMATCH / BOUNDARY_MISMATCH / ORDER_OR_OWNERSHIP_MISMATCH）+ 未匹配 + 影响度 + 认定方式；**关系三类**（RELATION_TYPE_MISMATCH / DIRECTION_OR_TARGET_MISMATCH / RELATION_MISSING_OR_EXTRA）+ 归一化 + 上游依赖；**教学四类**（RELATION_TYPE_WRONG / DIRECTION_REVERSED / RELATION_MISSING / RELATION_EXTRA）+ 教学要素差异 | SRS FR-F5-01~06/12/13/14、FR-F7-01~07/13、FR-F12-01~04/08；设计 §7.2.1、§7.4–7.5；指南 §5.1–5.3；UC08/16/17/18/19/25 |
| `adjudication-and-freeze.json` | 命题冻结清单 FZ-01~12（各带阻断性与失败码）；关系定稿清单 FN-01~10；ADJ-01~07（认定记录、自动保存、回避、专家裁决、未匹配提示、后置只读） | SRS FR-F5-05~12、FR-F7-07~13、FR-F15-12；设计 表 3-1、§3.5.2、§3.7.2；UC17、BR04；platform T06–T08 / L1–L2 |
| `versioning.json` | 版本标识（gRev / dRev / cRev / pRev / submissionId / decisionId / rRev / finalId）；pRev 记录字段；生命周期（FREEZE / SUPERSEDE）；迁移规则 MIG-01~05 | 设计 表 6-2、§6.6.1、§3.7.3、§7.3–7.4.3；SRS FR-F5-09~11、FR-F7-09~11、CR-04、GR-4；UC17 |
| `consistency.json` | 一致率口径：互斥可比较单位（命题三类单位、关系签名）；权重默认 0.60/0.40 可配（和=1、[0,1]、报告显式呈现）；分情况公式与 8 个算例（原 3 例 + Q-05 边界 5 例）；N/A 与单维有效权重；「取最高」与班级聚合；算法输入留档 | 设计 §7.5.1–7.5.3、表 7-1、§7.4.2；SRS FR-F12-04/05/08、FR-F13-10/11/15、QR-10、Q18 |
| `negative-cases.json` | 14 条：11 负向 + 1 重放（重复冻结返回同一 pRev）+ 1 提示（未匹配 >30% → warning 不阻断）+ 1 回避（兼任未安排替代 → 403） | 见各条 `sources` |
| `samples/*.json` | `pRev.sample.json`（冻结命题集样例）、`consistency-report.sample.json`（65% 报告样例） | 设计 §7.5.2 |

## 速查（实现时先看这六条）

1. **标签只引用不复制**：命题/要素的 `typeCode` 一律取 `contracts/input/label-dictionary.json` 的 15 个编码；本目录不复制编码表。非命题要素不参与关系、不得作端点。
2. **稳定 ID 与显示序号分离**：`elementId` 跨修订延续（拆分/合并/换身份建新 ID + `sourceRefs` 记录旧 ID）；`displayNo` 按原文顺序自动重排、连续、同版唯一。
3. **差异三类一组**：命题层 = 标签 / 边界（超容差）/ 序号或归属；关系层 = 类型 / 指向或方向 / 缺失或多余；教学关系四类 = 类型误判 / 方向标反 / 漏标 / 多标（与正式同源，不得两套逻辑）。未匹配（重叠度 < 0.50）单列、不混入三类。
4. **冻结/定稿是门禁**：FZ/FN 清单任一阻断项不过即拒——门禁/前置条件未满足用 `409 STAGE_CLOSED`，基准变化用 `409 BASE_CHANGED`，内容完整性校验用 `422 VALIDATION_FAILED`；通过后同事务写 pRev（或 rRev+FinalSnapshot）与审计；幂等重放返回同一版本。
5. **pRev 生命周期**：一个工作项同时至多一个 `ACTIVE` pRev；旧 ACTIVE 在解冻/回退或新冻结时转 `SUPERSEDED` 并保留历史；解冻后重新冻结 `sequence + 1`，关系按 MIG-01~05 迁移（可映射继承 / 受影响待复核 / 无法引用作废）。
6. **一致率**：默认要素 60% / 关系 40%，权重可配（和=1）。两维可比时按配置加权平均；仅一维可比时直接取该维一致率（有效权重为 1，即使其配置权重为 0），另一维标 N/A；两维均不可比时 `overallRate = null`，显示「无可比数据」。报告保存原配置权重。切割差异率（input，d/m）采用独立口径。

## 契约约定（基线未写死，由本契约补，签收确认）

| 项 | 内容 |
|---|---|
| 域内字段命名 | `pRev` 记录字段、`Element` 字段（`elementId/displayNo/start16/end16/typeCode/quoteHash/flags/sourceRefs`）、`pRevRecord.sequence`、`schemaVersion` 为本契约新定 |
| 校验失败归类（冻结/定稿） | 前置/门禁（未全部提交、关系人员未补齐）→ `409 STAGE_CLOSED`；基准/集合摘要变化 → `409 BASE_CHANGED`；内容完整性（序号、类型、覆盖、理由、嵌套）→ `422 VALIDATION_FAILED`；参数非法 → `422 INVALID_OPERAND` |
| 提示类结果的表达 | 未匹配 >30% 用 `warningCode: UPSTREAM_CUT_TOO_LARGE`（HTTP 200 不阻断），不新造错误码 |
| 一致率权重约束 | 两项 ∈ [0,1] 且和为 1；仅一维可比时有效权重为 1；两维均不可比时总一致率为空值；报告保存原配置权重；显示保留 4 位小数（百分数两位），复算以原始分子分母为准 |
| 教学「多标要素」 | 由 FR-F12-01/02 的对称对齐口径推导为教学要素差异 `EXTRA_ELEMENT`（见 Q-04） |
| 算法参数留档 | 每次报告保存 alignmentScoreThreshold / boundaryToleranceChars / weights / algorithmVersion（设计 §7.5.3） |

## 待确认（Q 编号；不改基线，只登记）

| 编号 | 事项 | 处理口径 | 状态 |
|---|---|---|---|
| Q-01 | `pRev` 序列化格式：设计 §6.5 示例用 `"pRev": "P-03"`，与命题稳定 ID 形态（如 `P-07`）邻近易混 | v1 不锁死格式，以字段名区分（`pRev` vs 元素 `elementId`）；是否统一改为 `pRev-03` 前缀待签收定，改动不影响逻辑 | 已确认（丙 2026-12-19：不锁死前缀，按不透明标识处理，保留样例兼容，`pRev` 与 `elementId` 字段区分） |
| Q-02 | FR-F7-01 把 J、M、I 并列为对称关系、操作数按序号升序；指南 §5.1.3 / 表 7 的 M 是**有序对**（个别→一般，方向固定） | 按 GR-1 取指南：仅 J、I 对称升序规范化，M 保留「个别→一般」角色方向，不按升序重排 | 已确认（丙 2026-12-19：按指南 v1.2 §5.1.3、表 7，仅 J/I 升序，M 保留个别→一般；与 relation-render 一致） |
| Q-03 | FR-F5-02「序号或要素归属不一致」中「归属」的判定边界（是否跨切割单元、跨段标记）未写明 | v1：对齐后比较 `displayNo` 与所覆盖/所属切割单元（含 `crossParagraph` 标记）；具体边界判定待确认 | 已确认（丙 2026-12-19：按同一统一切割版所覆盖的切割单元 ID 集合、归并范围及跨段标记判断；已配对要素显示序号或归属有差异计入 `ORDER_OR_OWNERSHIP_MISMATCH`；细化口径由丙在命题域修订中落实） |
| Q-04 | 教学要素差异是否把「多标要素」单列：FR-F12-02 只点名「漏标要素」 | v1 按对称对齐口径补 `EXTRA_ELEMENT`（多标要素），计入 element 维度分母；若不加，则多标要素仅在差异清单列示 | 已确认（丙 2026-12-19：单列 `EXTRA_ELEMENT`，仅作答侧出现的要素按一个单位计入要素维度分母，依设计 §7.5.1） |
| Q-05 | `consistency.json` 权重取 [0,1] 且和为 1：若唯一可比较维度权重为 0（如 weights = {element: 0, relation: 1} 且仅要素可比），有效权重和为 0，公式除零 | v1.1：两维可比按配置加权；仅一维可比时直接取该维一致率（有效权重为 1）；两维均不可比时 `overallRate = null`、显示「无可比数据」；保留原配置权重，并补 5 个边界算例（设计 §7.5.2、FR-F12-04） | 已按甲在 issue #2 确认的口径修订，待甲复核 v1.1（丙 2026-12-19） |

## 签收记录

| 域（owner） | 版本 | 起草 | 签收人 | 签收日期 | 结论 / 备注 |
|---|---|---|---|---|---|
| proposition/（丙） | v1 | 甲（何亚伦） | 甲（何亚伦） | 2026-12-19（视同已签） | 已认领（丙 2026-12-19，issue #2）：Q-01~Q-04 已确认；Q-05 登记待修订 |
| proposition/（丙） | v1.1 | 丙（修源） | 甲（何亚伦） | 待复核 | Q-05 已修订；增加 5 个一致率边界算例 |

## 变更记录

| 版本 | 日期 | 修改人 | 变更 | 影响 FR / UC |
|---|---|---|---|---|
| v1 | 2026-12-19 | 甲（何亚伦） | 首版：命题结构（3 层 13 规则）、差异判定表（命题 3 类 / 关系 3 类 / 教学 4 类）、冻结与定稿校验清单（FZ-01~12、FN-01~10、ADJ-01~07）、pRev 生命周期与迁移、一致率口径（6:4 可配 + 3 算例）、14 条用例、2 个样例 | F3–F5、F7、F12、F13、F15-12、CR-04、GR-4/8、Q18、QR-10 |
| v1.1 | 2026-12-19 | 丙（修源） | Q-05：一致率按可比维度数分支计算，单维有效权重归一为 1，两维均不可比返回空值；保留原配置权重，增加 5 个边界算例，算法标识为 `consistency-v1.1`；域内契约版本统一升级 | FR-F12-04、FR-F12-05、FR-F12-08、FR-F13-15；设计 §7.5.2–7.5.3 |
