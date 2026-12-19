# features/proposition — 命题域（owner：丙 / 修源）

- **职责**：多份标注 → 可信结论：命题标注、比对判定表、裁定、命题集冻结校验清单、pRev 版本、一致率口径。
- **契约**：`contracts/proposition/`（v1 已落，甲视同已签，待丙认领）。
- **边界**：只依赖 `argument-core`；不导入 `features/input` / `features/relation-render`；领域层不引用 HTTP 与 SQL 实现。
- **现状**：骨架占位。实现从契约测试（`contracts/proposition/negative-cases.json` 转自动化）开始。
