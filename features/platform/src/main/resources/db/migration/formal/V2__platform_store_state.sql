-- 平台运行态持久化（V2）：PlatformStore 全量状态快照（JSON），按部署侧别隔离单行。
-- 业务实体仍遵循 V1 逻辑模式约束；本表用于运行时单制品在配置本侧 PostgreSQL 后的恢复与落库。
CREATE TABLE platform_store_state (
  side text PRIMARY KEY CHECK (side = 'FORMAL'),
  state json NOT NULL,
  revision bigint NOT NULL DEFAULT 1 CHECK (revision >= 1),
  updated_at timestamptz NOT NULL DEFAULT now()
);
