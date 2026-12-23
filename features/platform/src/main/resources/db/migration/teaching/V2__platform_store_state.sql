-- 平台运行态持久化（V2）：PlatformStore 全量状态快照（JSON），按部署侧别隔离单行。
-- 教学侧独立实例使用独立表行；不持正式库凭据、不跨侧引用。
CREATE TABLE platform_store_state (
  side text PRIMARY KEY CHECK (side = 'TEACHING'),
  state json NOT NULL,
  revision bigint NOT NULL DEFAULT 1 CHECK (revision >= 1),
  updated_at timestamptz NOT NULL DEFAULT now()
);
