# 数据库迁移目录

两库为独立 PostgreSQL 实例（见仓库根 `compose.yaml`：`db-formal` 5432 / `db-teaching` 5433，独立卷与健康检查），迁移脚本按侧别分开存放，**不得混用**（`contracts/platform/isolation.json`）：

- `formal/` — 正式库（标注模式）迁移脚本
- `teaching/` — 教学库（教学模式）迁移脚本，独立实例、独立凭据，不得持有正式库连接凭据

## 当前脚本

| 侧别 | 脚本 | 内容 |
|---|---|---|
| FORMAL | `formal/V1__formal_core.sql` | 设计 V5.0 §6.1.2 正式逻辑模式：文书/切分/要素/角色分配/冻结版本/关系草稿与关系/裁定/定稿快照、审计与回执/出件盒/导出/通知；复合外键、唯一约束、只追加触发器、快照只读触发器；截止提醒部分唯一索引 `notification_deadline_dedupe_uq` on `notification(recipient_id, task_id, kind) WHERE kind='DEADLINE_APPROACHING'` |
| FORMAL | `formal/V2__platform_store_state.sql` | 平台运行态快照表 `platform_store_state`（按侧别单行，`state` 使用 `json` 保留键序，`revision` 原子递增）；`PlatformStatePersistence` 启动时恢复、成功写请求后由 `PlatformStatePersistenceFilter` 落库 |
| TEACHING | `teaching/V1__teaching_core.sql` | 设计 V5.0 §6.2 教学逻辑模式：班级/成员/教材与指南副本/内容版本/知识点/题目/标准与标准集/发布批次/分配/作答与提交锁定/比对差异/评阅与已发布反馈/审计与回执/出件盒；跨域外键不建立，标准与作答结构约束、提交后锁定触发器、不可变记录只追加触发器 |
| TEACHING | `teaching/V2__platform_store_state.sql` | 教学侧平台运行态快照表，结构与 `formal/V2__platform_store_state.sql` 一致但仅允许 `side = 'TEACHING'` |

## 执行方式

- `MigrationCatalog` 显式登记每侧脚本（版本号、描述、classpath 路径）并在加载时计算 SHA-256；`MigrationRunner.migrate(side, connection)` 在单个事务内取固定 `pg_advisory_xact_lock`、创建元数据表、校验侧别与已应用记录、执行待应用脚本并写入 `platform_schema_migration` / `platform_database_meta`。
- `PlatformDatabaseBootstrap` 在应用启动时读取本侧凭据：三项全空则跳过（状态 `NOT_CONFIGURED`，不连接）；配齐则只读本侧三个键（`FORMAL_DB_URL/USER/PASSWORD` 或 `TEACHING_DB_URL/USER/PASSWORD`，按 `la.deployment.side` / `LA_DEPLOYMENT_SIDE` 选择）、连接并迁移（状态 `CONNECTED`）。`/api/v1/health` 的 `formalDatabase` / `teachingDatabase` 只反映本侧状态。
- 失败即拒绝启动（fail closed）：配了一半的凭据；跨侧错连（目标库 `platform_database_meta.side` 与本次启动侧别不符，报 `ISO-01`/`ISO-02` 口径且只列键名不回显值）；已应用脚本校验和与目录不一致（禁止改历史脚本）；库内已应用版本高于当前目录（禁止降级运行）。
- 运行态持久化：本侧数据库已连接时，`PlatformStatePersistence` 在启动阶段读取 `platform_store_state` 对应侧别快照并恢复 `PlatformStore`（无记录则沿用初始内存态）；`PlatformStatePersistenceFilter` 仅在非 GET/HEAD/OPTIONS 且 HTTP 状态 `< 400` 的请求完成后整体落库并递增 `revision`，失败即抛错。未配置凭据时 `active()` 为 false，保持纯内存模式不变。

## 增量规则

1. 新脚本按侧别追加 `V<n>__<描述>.sql`，同时在 `MigrationCatalog` 登记；**不得修改已发布的旧脚本**（校验和会阻断启动）。
2. 迁移只追加、不跨侧引用；不得将正式库模式或凭据带入 `teaching/`，反之亦然。
3. 契约冻结（`contract-v2` tag）后契约只追加；数据库模式变更跟随对应域契约与设计 §6.8 约束，不改既有字段语义。
4. 测试用 `io.zonky.test:embedded-postgres` 的真实 PostgreSQL 16（`PlatformPostgresMigrationTest`、`PlatformDatabaseSettingsTest`），不依赖 Docker；离线门禁 `mvn -o -B test` 可直接运行。
