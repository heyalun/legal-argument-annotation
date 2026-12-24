# features/input — 输入域（owner：乙 / 徐凡）

- **职责**：原始材料 → 可标注输入：指南导入与三章节结构、唯一标签字典、裁判理由抽取范围、切分输出结构、任务配置。
- **契约**：`contracts/input/`（`v1.4` 已由丁复核确认并随 PR #27 `72450c9` 合并生效，归乙独占）。
- **边界**：只依赖 `argument-core` 的值对象与纯计算；不导入 `features/proposition` / `features/relation-render`；领域层不引用 HTTP 与 SQL 实现。
- **现状**：
  - 契约与领域实现：已完成负向契约测试（`InputNegativeCasesContractTest` 20/20，含清单守卫）、正向与切割一致性测试（`InputDomainPositiveAndCuttingTest` 7/7）、指南解析降级/三类文书抽取去重/切割版编辑预警（`InputCapabilitiesTest` 11/11）以及平台适配层门面 `InputPlatformFacade` / `InMemoryInputPlatformFacade`（`InputPlatformFacadeTest` 5/5），核心类包含 `LabelDictionary`、`DefaultInputDomainService`、`GuideParser`、`DocumentExtractor`、`InitialCutter`、`CutRevisionEditor`、`CutConsistencyEvaluator`、`InputPlatformFacade`、`InMemoryInputPlatformFacade`（PR #4/#10/#13/#27/#46/#47/#48 均已合并）。
  - 金标准演示数据包（`src/test/resources/demo/`）：已交付 3 份完全脱敏演示文书（普通民事判决书 `demo-01-ordinary-judgment.txt` + 参考案例 `demo-02-reference-case.txt` + 指导性案例 `demo-03-guidance-case.txt`）、对应金标准切分（`demo-01/02/03-gold-cut.json`）与 3 份真实 UTF-16 坐标及真实 SHA-256 `quoteHash` 的已冻结命题集样例 JSON（`demo-01/02/03-frozen-pRev.json`），由 `InputDemoGoldenSetTest` 7 条自动化回归测试全量校验（`features/input` 共 **50/50** 全绿）。
  - 前端与平台联调：已完成 `frontend/src/features/input/` 逻辑与页面接入（PR #63 已合并）；输入域 HTTP 路由与前端真实接口联调已合并 main `0b26ebe`（PR #100）。
- **下一步**：参与整站端到端走查，完成 `relation-render` 交叉验收与交付文档收尾；教学模块 F10/F11 按组内最终优先级确认后推进。
