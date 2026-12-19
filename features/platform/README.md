# features/platform — 平台域与骨架（owner：甲 / 何亚伦）

- **职责**：公共支撑与唯一可执行制品：`/api/v1` 路由壳、`X-Correlation-Id`、统一错误外壳（读 `contracts/platform/errors.json`）、健康检查、认证 / 权限 / 门禁 / 审计 / 两库隔离的接入点。
- **契约**：`contracts/platform/`（v1 已入 `main`，待丙签收）。
- **边界**：其他域只在自己的 `features/<域>` 目录写代码；共享内核（路由、认证、迁移、`contracts/`）只有甲能合并（`AGENTS.md` §3）。
- **现状**：骨架已含可运行 Spring Boot 应用 + 冒烟测试；认证、幂等键 / If-Match 校验、门禁判定顺序、数据库迁移待契约测试先行后填充。
