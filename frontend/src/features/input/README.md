# frontend/src/features/input — 输入域前端（owner：乙 / 徐凡）

- **契约对齐**：`contracts/input/` v1.4（直接构建时引用 `contracts/input/label-dictionary.json`，无重复硬编码字典）。
- **页面组件（对应平台预留路由，可直接替换占位）**：
  - `InputPrepPage`（`#/platform/input`）：指南导入与三章节校验（`PARSED` / `TEMPLATE_PASTE` / `MANUAL` 双降级 + 五类报告）、三类文书裁判理由定位与 `caseNo` 元数据校验、唯一 15 码标签字典速查；对接 `POST /api/v1/annotation/guides/import` 与 `POST /api/v1/annotation/documents/import`。
  - `WorkCutPage`（`#/platform/works/:workId/input`）：按当前主体隔离加载工作项摘要、个人切割编辑器（拆/合/重置/`TOO_LONG`/`TOO_SHORT`/`CROSS_PARAGRAPH` 预警与保留理由/提交锁定）以及双人切割一致性与 P-06 颗粒度争议面板；对接 `POST /api/v1/annotation/works/{w}/cut-verify-pass`。
- **纯逻辑模块**：`inputLogic.ts`（零 DOM/React 依赖，涵盖指南解析、三类文书定位、句号+分号初切与双引号保护、DP 容差一致率、单份例外 FR-F3-11、`m=0` 零分母失败出口与 P-06 升级门槛）。
- **独立预览**：在 `frontend/` 运行 `npm run dev`，打开 `/src/features/input/preview.html`。
- **自动化测试**：在 `frontend/` 运行 `node --test src/features/input/input.test.mjs`。
