# features/proposition — 命题域（owner：丙 / 修源）

- **职责**：多份标注 → 可信结论：命题标注、比对判定表、裁定、命题集冻结校验清单、pRev 版本、一致率口径。
- **契约**：`contracts/proposition/`（v1.2 已由甲复核签收，Q-05 已通过 v1.1 复核）。
- **边界**：只依赖 `argument-core`；不导入 `features/input` / `features/relation-render`；领域层不引用 HTTP 与 SQL 实现。
- **现状**：命题域契约测试先红后绿，已落地领域服务第一版（内存态、纯 Java）。

## 运行契约测试

在仓库根目录运行 `./mvnw -B -pl features/proposition -am test`（Windows 使用 `mvnw.cmd`）。

- `PropositionNegativeCasesTest`：直接读取 `negative-cases.json`，运行 NC-P-01~14，核对错误码、提示、无持久化副作用及原回执重放。
- `ConsistencyExamplesTest`：直接读取 `consistency.json` 的 8 个算例，核对总一致率、各维度、配置权重保存、N/A 与 Q-05 边界。
- `PropositionDomainPositiveTest`：补充冻结成功与重放、草稿重排与个人提交隔离、首份提交可起草、回退后新 pRev、命题匹配及关系差异的正向验收。
- `FreezeDigestValidationTest`（PR #6）：冻结请求缺失 / null / 空串 / 空白 `submissionDigest` → 422 `INVALID_OPERAND`（details 定位 `submissionDigest`）、无副作用，且同一幂等键可用修正请求成功冻结。

当前 proposition 共 49 条测试全绿（14 契约 + 9 正向/对齐校验 + 8 一致率算例 + 4 冻结摘要参数化 + 3 关系配对算例 + 2 多方存在性测试 + 5 报告组装/计数 + 4 平台冻结联调）。

## 领域服务边界

| 入口 | 用途 |
|---|---|
| `PropositionWorkspace` | 个人命题草稿与独立修订号、提交快照与提交后只读、裁定草稿保存、冻结清单、版本快照、幂等回执及审计；接收平台授权后的状态、当前有效提交与固定切割、指南参数。 |
| `PropositionComparison` | 按区间交并比做确定性最大权重一对一匹配，返回标签、边界、序号/归属差异和未匹配提示。 |
| `RelationComparison` | 比较关系域提供的规范化签名，按确定性规则配对并提供多方存在/缺失与严格多数统计；拒绝未成功解析的表达式。关系文法由关系域负责。 |
| `ConsistencyCalculator` / `ConsistencySettings` | Q-05 一致率纯计算与独立教学权重配置，保留原配置权重。 |

`PropositionDomainTestDriver` 连接上述真实领域服务，按 `platform/errors.json` 将领域错误映射成契约响应并用完整存储快照检查副作用。它是测试适配器，未在生产 HTTP 路由中注册。正式端到端空壳需由甲接入平台命令调用这些领域服务，并统一平台事务、认证、回执与 PostgreSQL 持久化；有效提交人数归集、AUTO/MANUAL 轮次推进由平台域负责，关系签名解析由丁接入。

## F7 关系公共键与跨版对齐（Issue #12）

正式关系轮的多份提交使用平台核验的同一 workId / pRev，直接以同一冻结快照中的命题稳定 ID 作为公共键，旧 pRev 的提交不能混入新轮。教学等需要跨版本对齐时，平台先核验文书字符轴、题目范围和指南版本，丙域执行 `PropositionComparison.compare`，保留 Match 原要素、overlap、差异标签和未匹配项。

`Result.relationAlignment()` 直接从该结果生成 `RelationAlignment`：leftKeys、rightKeys 分别由各自 elementId 映射到参考（左）侧稳定 ID；commonDisplayNos 提供该公共键在参考侧的显示号。仅为两侧均是合法命题的已匹配对生成键，按比较结果保留一对一关系及来源；未配对、非命题对应项不生成键。同一侧重复/空 ID 拒绝，两个不同版本的同名 ID 不自动对齐。返回映射不可修改，使用范围限于该次比对。丁域按公共键、共同显示顺序及内层结构归一 J/I，S/A/M 保留角色，不能依赖个人序号或 R 编号。

合法关系若存在未对齐端点（含子关系中的依赖），丁域保留原关系与上游原因，平台只将成功归一的可比关系传给 `assembleFromComparisons`，不可比明细按 `NotComparable` 汇总一次排除。表达式本身无法解析、引用无效时仍按 NC-P-11 / FR-F7-04 阻断比较，不能静默过滤。历史仅表达式的记录须得到其原冻结版本对应的稳定 ID 映射才能可靠解析，具体导入范围与词法由平台/丁域按契约确认。

## 一致率报告组装

`ConsistencyReportAssembler.assemble` 接收平台分配的 reportId、标准集及 sRev、作答/尝试标识、原始可比/一致数量、配置权重、比对参数和已排除的诊断项；复用 `ConsistencyCalculator` 计算得分。以注入 Clock 固定生成时间，保存算法版本、原配置权重、原始计数、各维度排除数与 notComparable 明细。空维度 score 为 null，两维均不可比 overallRate 为 null。不可比诊断项的计数不重复进入分母。报告身份与生成结果由教学平台在权限、幂等和事务内持久化；后续差异定位、逐项对照、页面与 PDF 沿用既有契约。

`ConsistencyReportAssembler.assembleFromComparisons` 接收同一参数集下的 `PropositionComparison.Result`、已在公共对齐键上归一化的标准与作答可比关系、权重及不可比诊断，再复用 `assemble` 生成原报告结构。每个已配对要素只计一个单位，类别和边界均通过才计一致；单独的序号/归属差异不改变这两个得分条件。关系沿用 `RelationComparison.compare` 的确定性配对：每个完全匹配、差异配对或单侧关系只计一个单位。平台与丁域需先隔离依赖未对齐命题的关系并传入诊断清单，不能把它们放入两侧可比关系列表；无法解析的表达式仍按既有错误处理。报告身份、权限、参数与比对基准一致性、持久化和页面路由由平台接线。

`ConsistencyReportAssemblerTest` 覆盖契约样例、单维零配置权重、两维不可比、诊断参数校验及真实比对计数（同一要素多差异仅一个分母、关系精确/差异/单侧单位、不可比排除）。

## 平台草稿、提交与裁定依据接线（Issue #12）

平台在工作项事务内按当前权限、阶段和版本恢复工作区。原有构造入口适用于无个人草稿和提交历史的绑定；新增重载在时钟参数前接收 `Map<String, PersonalDraft> priorPersonalDrafts`（按 ownerId）和 `List<Submission> priorSubmissions`（不可变提交历史），保留已有草稿 ID、rowVersion、submitted 状态、要素和提交来源。平台仍提供当前 state、activePRev、Prerequisites 及统一裁定草稿、冻结历史与回执。

- 个人标注调用 `saveDraft(actor, expectedDraftRevision, elements)`，保存后读取 `personalDraft(actor)` 的个人修订，个人草稿不覆盖统一裁定草稿。
- 提交调用 `submitPersonalDraft(actor, expectedDraftRevision)`，用返回的 Submission（含 submissionId、basedOnDraftRev、elements）落盘；有效人数归集与 T05 由平台处理。
- 裁定阶段调用 `saveDraft(actor, expectedWorkspaceRevision, elements)` 保存统一草稿，`saveDecision(actor, expectedWorkspaceRevision, reason, guideClauses)` 保存裁定依据。首份可靠提交后允许先保存裁定依据。
- 成功后从 `snapshot()` 读取草稿、个人草稿、提交历史、裁定依据及命题域 revision，并在平台事务内保存变更和新增审计。下一次请求必须恢复这些事实；领域快照中的本次审计/迁移由平台统一追加。失败不提交快照，成功的幂等重放由平台原回执处理。

`PropositionDomainPositiveTest` 新增跨请求恢复回归，覆盖两人草稿隔离、个人修订延续、不可重复提交、首份提交后裁定依据保存与不可变历史。

## 平台冻结联调入口

平台 HTTP 命令在工作项事务内完成认证、可见性、幂等回执、写权限、阶段与 If-Match 校验后，从当前有效提交、关系轮人员、裁定草稿和输入域版本构造 `PropositionWorkspace`（Document、当前状态、修订号、历史冻结版本及回执）与新鲜 `Prerequisites`。调用 `freezeForPlatform(actor, command, current)`，其中 command 传入幂等键、平台修订号和冻结二次确认字段（submissionDigest、reason、guideClauses、confirmed）。领域在同一入口完成事实校验并返回 FreezeOutcome（原 FreezeResult、冻结版本及 replayed），拒绝及重放均不改写领域快照。

甲将成功结果中的 pRev 和冻结版本作为唯一冻结输出，同一平台事务写入版本、活跃指针、T06 迁移、审计和幂等回执；replayed=true 时只返回原回执。不得另生成平台 pRev 或重复写审计。领域异常 `PropositionViolation.code/details` 按 platform/errors.json 及 gates 顺序转换。此入口无需 HTTP、SQL 或教学库依赖，正式路由和事务持久化由平台 owner 接线。旧版历史回读应同时载入对应冻结版本和回执。

`PropositionPlatformFreezeTest` 验证新鲜基准、齐备门禁、失败快照、原回执与冻结版本一致、跨状态重放及同键异载荷拒绝。

### F6 关系校验读取基准（Issue #12）

- T06 将 `FreezeOutcome.result().pRev()` 与 `FreezeOutcome.version()` 同事务保存；关系轮的 activePRev 直接取此领域结果。
- 平台在认证、对象可见性与既有门禁/幂等/版本检查后，通过 `findFrozenVersion(workId, pRev)` 按精确复合键读取内存冻结快照；持久化层按同一键加载，禁止退回其他工作项或最新版本。该查询保留历史，返回的 status 由活跃指针派生；新增关系只能使用工作项当前 activePRev 对应的 ACTIVE 快照。
- docId 由服务端 WorkItem 的文书关联及冻结版本 dRev 指向的 DocumentRevision.docId 校核取得（设计表 6-2）。关系校验 Scope 使用该 docId 与 pRev；workId、dRev、docId 含义各不相同。FrozenVersion 保留 workId 和 dRev，命题域不另造 docId。
- FrozenVersion.elements 中 elementId 在同一冻结版本内唯一，跨修订可沿用（拆分、合并、换身份按来源映射生成新 ID）；持久化按 (pRev, elementId) 并校验 workId、文书归属。将各元素的 elementId、typeCode、displayNo 配上服务端 Scope 交给丁域校验；非命题端点、跨版和悬空引用由关系域校验器拒绝。
- 关系内容、首次绑定、修订、图版本、成功回执、审计及人工确认由平台事务统一写入；校验失败不写业务数据。领域读取不引入关系域或平台依赖。
