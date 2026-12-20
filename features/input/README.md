# features/input — 输入域（owner：乙 / 徐凡）

- **职责**：原始材料 → 可标注输入：指南导入与三章节结构、唯一标签字典、裁判理由抽取范围、切分输出结构、任务配置。
- **契约**：`contracts/input/`（v1.3 已由丁复核确认并随 PR #4 `0819b48` 生效，归乙独占）。
- **边界**：只依赖 `argument-core` 的值对象与纯计算；不导入 `features/proposition` / `features/relation-render`；领域层不引用 HTTP 与 SQL 实现。
- **现状**：已完成 18 条负向契约测试（先红→变绿）、7 条正向/初切/一致率测试（共 26 条全绿）与核心领域实现（`LabelDictionary`、`DefaultInputDomainService`、`InitialCutter`、`CutConsistencyEvaluator`）；`CutReport.note` 的 `m=0` 文案已与 `contracts/input/cut-consistency.json` / `platform/states.json` T04 统一。下一步：接平台 HTTP 路由 / 认证 / 幂等，补指南/文书导入与切分剩余能力。
