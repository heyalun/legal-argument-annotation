-- 教学 F9 学习中心运行态（V6）：已发布教学示例快照、对象授予与本人进度的教学库持久化。
-- 仅教学库加载；不读取正式库。状态按 side='TEACHING' 单行 JSON 保存，重启后原样恢复。
CREATE TABLE teaching_learning_state (
  side text PRIMARY KEY CHECK (side = 'TEACHING'),
  state json NOT NULL,
  revision bigint NOT NULL DEFAULT 1 CHECK (revision >= 1),
  updated_at timestamptz NOT NULL DEFAULT now()
);
