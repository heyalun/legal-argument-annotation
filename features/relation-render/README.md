# features/relation-render — 关系与渲染域（owner：丁 / 王贵晨）

- **职责**：结论 → 结构正确的图：五类关系文法与嵌套、关系标注、关系集定稿、渲染输入投影、布局规则、导出规范（SVG / PNG / PDF / CSV / JSON 基线）。
- **契约**：`contracts/relation-render/`（v1 已落，待乙签收）。
- **边界**：只依赖 `argument-core`；不导入 `features/input` / `features/proposition`；领域层不引用 HTTP 与 SQL 实现。
- **现状**：骨架占位。实现从契约测试（`contracts/relation-render/negative-cases.json` 转自动化）开始。
