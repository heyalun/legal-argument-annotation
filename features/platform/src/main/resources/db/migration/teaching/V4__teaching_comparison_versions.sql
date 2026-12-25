-- 教学比对报告版本化（V4）
-- 依据：设计 V5.0 §5.5.2/§5.5.3/§7.5.3；契约 contracts/input/teaching-practice.json comparisonParameters；
-- FR-F12-06/07、FR-F13-10/15。
-- 只追加迁移，不改写 V1 脚本；旧 comparison 行保留 q_id/s_rev/params_digest 为空以兼容历史数据。
-- 报告身份扩展为 attempt + 题目 + 标准集/标准版 + 算法/版本 + 参数摘要，参数变化生成新不可变版本。

ALTER TABLE comparison
  ADD COLUMN q_id text,
  ADD COLUMN s_rev text,
  ADD COLUMN params_digest char(64)
    CHECK (params_digest IS NULL OR params_digest ~ '^[0-9a-f]{64}$');

ALTER TABLE comparison
  DROP CONSTRAINT comparison_a_id_set_rev_algorithm_algorithm_version_key;

CREATE UNIQUE INDEX comparison_version_uq
  ON comparison (a_id, q_id, s_rev, algorithm, algorithm_version, params_digest)
  NULLS NOT DISTINCT;

CREATE INDEX comparison_answer_question_idx ON comparison (a_id, q_id, created_at);
