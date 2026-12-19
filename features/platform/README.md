# features/platform — 平台域与骨架（owner：甲 / 何亚伦）

- **职责**：公共支撑与唯一可执行制品：`/api/v1` 路由壳、`X-Correlation-Id`、统一错误外壳（读 `contracts/platform/errors.json`）、健康检查、认证 / 权限 / 门禁 / 审计 / 两库隔离的接入点。
- **契约**：`contracts/platform/`（v1 已签收，丙 2026-12-19；v1.1 复核通过；v1.2 按复核提出的 T03 跨域冲突修订 2026-12-19，待丙复核）。
- **边界**：其他域只在自己的 `features/<域>` 目录写代码；共享内核（路由、认证、迁移、`contracts/`）只有甲能合并（`AGENTS.md` §3）。
- **现状**：骨架已含可运行 Spring Boot 应用 + 冒烟测试；下一步先写 `contracts/platform/negative-cases.json`（17 条，含 NC-17 跨域守卫）契约测试（先红），再按 `gates.json` v1.2 的 7 步判定顺序与 `states.json` T03 三条放行 routes 实现认证、幂等回执查询、权限 / 门禁 / 版本校验、审计与迁移。
