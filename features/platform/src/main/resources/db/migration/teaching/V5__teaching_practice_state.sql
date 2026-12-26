-- 教学练习运行态持久化（V5）：F10/F11 的标准集、发布练习、布置与作答快照。
-- 教学库独立存储；按完整快照恢复原 ID、修订号与生成序号，供 F12/F13 重启后授权回读。
CREATE TABLE teaching_practice_state (
  side text PRIMARY KEY CHECK (side = 'TEACHING'),
  state json NOT NULL,
  revision bigint NOT NULL DEFAULT 1 CHECK (revision >= 1),
  updated_at timestamptz NOT NULL DEFAULT now()
);
