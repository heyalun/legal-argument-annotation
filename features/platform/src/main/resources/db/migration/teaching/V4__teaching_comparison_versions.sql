-- 教学比对报告版本化（V4）
-- 依据：设计 V5.0 §5.5.2/§5.5.3/§7.5.3；契约 contracts/input/teaching-practice.json comparisonParameters；
-- FR-F12-06/07、FR-F13-10/15。
-- 只追加迁移，不改写 V1 脚本；旧 comparison 行保留 q_id/s_rev/params_digest 为空以兼容历史数据。
-- 报告身份扩展为 attempt + 题目 + 标准集/标准版 + 算法/版本 + 参数摘要，参数变化生成新不可变版本。

ALTER TABLE comparison
  ADD COLUMN q_id text,
  ADD COLUMN s_rev text,
  ADD COLUMN params_digest char(64)
    CHECK (params_digest IS NULL OR params_digest ~ '^[0-9a-f]{64}$'),
  ADD COLUMN payload jsonb;

ALTER TABLE comparison
  DROP CONSTRAINT comparison_a_id_set_rev_algorithm_algorithm_version_key;

-- 教学练习运行态（作答/标准）由内存门面及其快照保存，关系型 attempt/standard_set 表不承载运行态行；
-- 比对版本仅以稳定标识关联来源，避免跨表外键阻断同一教学库下的报告与作业状态落库。
ALTER TABLE comparison
  DROP CONSTRAINT IF EXISTS comparison_a_id_fkey,
  DROP CONSTRAINT IF EXISTS comparison_set_rev_fkey;

CREATE UNIQUE INDEX comparison_version_uq
  ON comparison (a_id, set_rev, q_id, s_rev, algorithm, algorithm_version, params_digest)
  NULLS NOT DISTINCT;

CREATE INDEX comparison_answer_question_idx ON comparison (a_id, q_id, created_at);

-- 报告生成状态（可变作业表）：成功报告本体写入不可变的 comparison（append-only），
-- 排队/运行/失败等状态与输入指纹单独记录，重启后由服务按同一教学库恢复。
CREATE TABLE comparison_job (
  a_id text NOT NULL,
  q_id text NOT NULL,
  set_rev text NOT NULL,
  s_rev text NOT NULL,
  algorithm text NOT NULL,
  algorithm_version text NOT NULL,
  params_digest char(64) NOT NULL CHECK (params_digest ~ '^[0-9a-f]{64}$'),
  report_id text NOT NULL,
  status text NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED')),
  failure_reason text,
  fingerprint char(64) CHECK (fingerprint IS NULL OR fingerprint ~ '^[0-9a-f]{64}$'),
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (a_id, q_id, set_rev, s_rev, algorithm, algorithm_version, params_digest)
);

CREATE INDEX comparison_job_answer_question_idx ON comparison_job (a_id, q_id, updated_at);

-- 已发布的差异讲解（按作答/题目/报告版本保存，报告版本不可变故讲解随报告版本回读）。
CREATE TABLE comparison_feedback (
  attempt_id text NOT NULL,
  q_id text NOT NULL,
  report_id text NOT NULL REFERENCES comparison(report_id),
  explanations jsonb NOT NULL,
  published_at text NOT NULL,
  PRIMARY KEY (attempt_id, q_id, report_id)
);
