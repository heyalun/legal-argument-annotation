# 数据库迁移目录（占位）

骨架阶段未接入数据库。后续迁移脚本按两库分开存放，**不得混用**（`contracts/platform/isolation.json`）：

- `formal/` — 正式库（标注模式）迁移脚本
- `teaching/` — 教学库（教学模式）迁移脚本，独立实例、独立凭据，不得持有正式库连接凭据

两库为独立 PostgreSQL 实例（见仓库根 `compose.yaml`：`db-formal` 5432 / `db-teaching` 5433）。
