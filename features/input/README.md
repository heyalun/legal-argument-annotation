# features/input — 输入域（owner：乙 / 徐凡）

- **职责**：原始材料 → 可标注输入：指南导入与三章节结构、唯一标签字典、裁判理由抽取范围、切分输出结构、任务配置。
- **契约**：`contracts/input/`（v1 已落，待签收；签收前以 owner 与 PR 合作为准）。
- **边界**：只依赖 `argument-core` 的值对象与纯计算；不导入 `features/proposition` / `features/relation-render`；领域层不引用 HTTP 与 SQL 实现。
- **现状**：骨架占位（仅 `package-info.java` + 本文件）。实现从契约测试（`contracts/input/negative-cases.json` 转自动化）开始。
