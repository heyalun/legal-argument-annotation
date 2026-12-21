-- 教学库核心模式（V1）
-- 依据：设计 V5.0 §6.2 表 6-3、§6.6.2、§6.8.1 表 6-7；契约 contracts/platform/{data-model,isolation}.json。
-- 教学库为独立 PostgreSQL 实例：不引用正式库表或编号外键，正式成果只以复制快照 + 来源编号 + 内容哈希保存（ISO-01/ISO-04）。
-- 共享结构验证（成员数、模板、类型）由 argument-core / 领域服务执行；数据库负责归属、复合外键、唯一约束与提交后锁定。

CREATE FUNCTION reject_append_only_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'append-only table % rejects %', TG_TABLE_NAME, TG_OP;
END;
$$;

CREATE FUNCTION guard_attempt_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP IN ('UPDATE', 'DELETE') AND OLD.submitted_at IS NOT NULL THEN
    RAISE EXCEPTION 'submitted attempt % rejects %', OLD.a_id, TG_OP;
  END IF;
  IF TG_OP = 'DELETE' THEN
    RETURN OLD;
  END IF;
  RETURN NEW;
END;
$$;

CREATE FUNCTION guard_answer_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE locked timestamptz;
BEGIN
  IF TG_OP IN ('UPDATE', 'DELETE') THEN
    SELECT submitted_at INTO locked FROM attempt WHERE a_id = OLD.a_id;
    IF locked IS NOT NULL THEN
      RAISE EXCEPTION 'submitted attempt % locks its answers (%)', OLD.a_id, TG_OP;
    END IF;
  END IF;
  IF TG_OP IN ('INSERT', 'UPDATE') THEN
    SELECT submitted_at INTO locked FROM attempt WHERE a_id = NEW.a_id;
    IF locked IS NOT NULL THEN
      RAISE EXCEPTION 'submitted attempt % locks its answers (%)', NEW.a_id, TG_OP;
    END IF;
  END IF;
  IF TG_OP = 'DELETE' THEN
    RETURN OLD;
  END IF;
  RETURN NEW;
END;
$$;

CREATE TABLE class_group (
  group_id text PRIMARY KEY,
  name text NOT NULL,
  teacher_id text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE class_member (
  group_id text NOT NULL REFERENCES class_group(group_id),
  user_id text NOT NULL,
  active boolean NOT NULL DEFAULT true,
  joined_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (group_id, user_id)
);
CREATE INDEX class_member_user_idx ON class_member (user_id, group_id);

-- MaterialCopy / GuideCopy：独立快照、哈希与来源；正式编号仅作普通文本来源，不建跨库外键。
CREATE TABLE material_copy (
  copy_id text PRIMARY KEY,
  material_kind text NOT NULL,
  source_ref text,
  content_hash char(64) NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  snapshot jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE guide_copy (
  g_rev text PRIMARY KEY,
  copy_id text NOT NULL REFERENCES material_copy(copy_id),
  source_g_rev text,
  content_hash char(64) NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  snapshot jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE content_revision (
  t_rev text PRIMARY KEY,
  copy_id text NOT NULL REFERENCES material_copy(copy_id),
  g_rev text REFERENCES guide_copy(g_rev),
  published boolean NOT NULL DEFAULT false,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE knowledge_point (
  k_id text PRIMARY KEY,
  name text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE question (
  t_rev text NOT NULL REFERENCES content_revision(t_rev),
  q_id text NOT NULL,
  copy_id text NOT NULL REFERENCES material_copy(copy_id),
  g_rev text NOT NULL REFERENCES guide_copy(g_rev),
  start_u16 integer NOT NULL CHECK (start_u16 >= 0),
  end_u16 integer NOT NULL CHECK (end_u16 > start_u16),
  prompt text,
  PRIMARY KEY (t_rev, q_id)
);

CREATE TABLE question_knowledge (
  t_rev text NOT NULL,
  q_id text NOT NULL,
  k_id text NOT NULL REFERENCES knowledge_point(k_id),
  PRIMARY KEY (t_rev, q_id, k_id),
  FOREIGN KEY (t_rev, q_id) REFERENCES question(t_rev, q_id)
);

CREATE TABLE standard (
  s_rev text PRIMARY KEY,
  t_rev text NOT NULL,
  q_id text NOT NULL,
  content_hash char(64) CHECK (content_hash IS NULL OR content_hash ~ '^[0-9a-f]{64}$'),
  created_by text,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (s_rev, q_id),
  FOREIGN KEY (t_rev, q_id) REFERENCES question(t_rev, q_id)
);

CREATE TABLE standard_element (
  s_rev text NOT NULL REFERENCES standard(s_rev),
  element_id text NOT NULL,
  display_no integer NOT NULL CHECK (display_no >= 1),
  start_u16 integer NOT NULL CHECK (start_u16 >= 0),
  end_u16 integer NOT NULL CHECK (end_u16 > start_u16),
  type_code text NOT NULL CHECK (type_code IN (
    'IS', 'AS', 'SS', 'JG', 'JD', 'Non-O',
    'SF', 'GF', 'SM', 'SM-C', 'GM-L', 'GM-I', 'GM-U', 'GM-M', 'GM-O'
  )),
  quote_hash char(64) NOT NULL CHECK (quote_hash ~ '^[0-9a-f]{64}$'),
  reason text,
  PRIMARY KEY (s_rev, element_id),
  UNIQUE (s_rev, display_no)
);

CREATE TABLE standard_relation (
  s_rev text NOT NULL REFERENCES standard(s_rev),
  relation_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('S', 'A', 'J', 'M', 'I')),
  seq integer NOT NULL CHECK (seq >= 1),
  signature text NOT NULL,
  expression text NOT NULL DEFAULT '',
  PRIMARY KEY (s_rev, relation_id),
  UNIQUE (s_rev, seq)
);

CREATE TABLE standard_operand (
  s_rev text NOT NULL,
  relation_id text NOT NULL,
  ordinal integer NOT NULL CHECK (ordinal >= 1),
  role text NOT NULL CHECK (role IN ('SOURCE', 'TARGET', 'MEMBER')),
  element_id text,
  child_relation_id text,
  PRIMARY KEY (s_rev, relation_id, ordinal),
  CHECK ((element_id IS NOT NULL) <> (child_relation_id IS NOT NULL)),
  FOREIGN KEY (s_rev, relation_id) REFERENCES standard_relation(s_rev, relation_id),
  FOREIGN KEY (s_rev, element_id) REFERENCES standard_element(s_rev, element_id),
  FOREIGN KEY (s_rev, child_relation_id) REFERENCES standard_relation(s_rev, relation_id)
);

CREATE TABLE standard_set (
  set_rev text PRIMARY KEY,
  group_id text REFERENCES class_group(group_id),
  created_by text,
  created_at timestamptz NOT NULL DEFAULT now(),
  published_at timestamptz
);

CREATE TABLE standard_binding (
  set_rev text NOT NULL REFERENCES standard_set(set_rev),
  q_id text NOT NULL,
  s_rev text NOT NULL,
  PRIMARY KEY (set_rev, q_id),
  FOREIGN KEY (s_rev, q_id) REFERENCES standard(s_rev, q_id)
);

-- Release(lId)：引用不可变 tRev，保存发布时间、次数政策版本、受众与唯一生效标准集版本。
CREATE TABLE release_batch (
  l_id text PRIMARY KEY,
  t_rev text NOT NULL REFERENCES content_revision(t_rev),
  published_at timestamptz,
  attempt_policy_version text NOT NULL,
  audience jsonb NOT NULL DEFAULT '{}'::jsonb,
  standard_set_rev text REFERENCES standard_set(set_rev),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE assignment (
  d_id text PRIMARY KEY,
  l_id text NOT NULL REFERENCES release_batch(l_id),
  student_id text NOT NULL,
  active boolean NOT NULL DEFAULT true,
  assigned_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (l_id, student_id)
);
CREATE INDEX assignment_student_idx ON assignment (student_id, l_id);

CREATE TABLE attempt (
  a_id text PRIMARY KEY,
  d_id text NOT NULL REFERENCES assignment(d_id),
  ordinal integer NOT NULL CHECK (ordinal >= 1),
  draft boolean NOT NULL DEFAULT true,
  submitted_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (d_id, ordinal),
  CHECK (NOT draft OR submitted_at IS NULL)
);
CREATE UNIQUE INDEX attempt_active_draft_uq ON attempt (d_id) WHERE draft;

CREATE TABLE answer (
  a_id text NOT NULL REFERENCES attempt(a_id),
  q_id text NOT NULL,
  content jsonb NOT NULL DEFAULT '{}'::jsonb,
  answer_hash char(64) CHECK (answer_hash IS NULL OR answer_hash ~ '^[0-9a-f]{64}$'),
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (a_id, q_id)
);

CREATE TABLE answer_element (
  a_id text NOT NULL,
  q_id text NOT NULL,
  element_id text NOT NULL,
  display_no integer NOT NULL CHECK (display_no >= 1),
  start_u16 integer NOT NULL CHECK (start_u16 >= 0),
  end_u16 integer NOT NULL CHECK (end_u16 > start_u16),
  type_code text NOT NULL CHECK (type_code IN (
    'IS', 'AS', 'SS', 'JG', 'JD', 'Non-O',
    'SF', 'GF', 'SM', 'SM-C', 'GM-L', 'GM-I', 'GM-U', 'GM-M', 'GM-O'
  )),
  quote_hash char(64) NOT NULL CHECK (quote_hash ~ '^[0-9a-f]{64}$'),
  reason text,
  PRIMARY KEY (a_id, q_id, element_id),
  UNIQUE (a_id, q_id, display_no),
  FOREIGN KEY (a_id, q_id) REFERENCES answer(a_id, q_id)
);

CREATE TABLE answer_relation (
  a_id text NOT NULL,
  q_id text NOT NULL,
  relation_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('S', 'A', 'J', 'M', 'I')),
  seq integer NOT NULL CHECK (seq >= 1),
  signature text NOT NULL,
  expression text NOT NULL DEFAULT '',
  PRIMARY KEY (a_id, q_id, relation_id),
  UNIQUE (a_id, q_id, seq),
  FOREIGN KEY (a_id, q_id) REFERENCES answer(a_id, q_id)
);

CREATE TABLE answer_operand (
  a_id text NOT NULL,
  q_id text NOT NULL,
  relation_id text NOT NULL,
  ordinal integer NOT NULL CHECK (ordinal >= 1),
  role text NOT NULL CHECK (role IN ('SOURCE', 'TARGET', 'MEMBER')),
  element_id text,
  child_relation_id text,
  PRIMARY KEY (a_id, q_id, relation_id, ordinal),
  CHECK ((element_id IS NOT NULL) <> (child_relation_id IS NOT NULL)),
  FOREIGN KEY (a_id, q_id, relation_id) REFERENCES answer_relation(a_id, q_id, relation_id),
  FOREIGN KEY (a_id, q_id, element_id) REFERENCES answer_element(a_id, q_id, element_id),
  FOREIGN KEY (a_id, q_id, child_relation_id) REFERENCES answer_relation(a_id, q_id, relation_id)
);

CREATE TRIGGER attempt_lock_guard
  BEFORE UPDATE OR DELETE ON attempt
  FOR EACH ROW EXECUTE FUNCTION guard_attempt_mutation();
CREATE TRIGGER answer_lock_guard
  BEFORE INSERT OR UPDATE OR DELETE ON answer
  FOR EACH ROW EXECUTE FUNCTION guard_answer_mutation();
CREATE TRIGGER answer_element_lock_guard
  BEFORE INSERT OR UPDATE OR DELETE ON answer_element
  FOR EACH ROW EXECUTE FUNCTION guard_answer_mutation();
CREATE TRIGGER answer_relation_lock_guard
  BEFORE INSERT OR UPDATE OR DELETE ON answer_relation
  FOR EACH ROW EXECUTE FUNCTION guard_answer_mutation();
CREATE TRIGGER answer_operand_lock_guard
  BEFORE INSERT OR UPDATE OR DELETE ON answer_operand
  FOR EACH ROW EXECUTE FUNCTION guard_answer_mutation();

CREATE TABLE comparison (
  report_id text PRIMARY KEY,
  a_id text NOT NULL REFERENCES attempt(a_id),
  set_rev text NOT NULL REFERENCES standard_set(set_rev),
  standard_bindings jsonb NOT NULL DEFAULT '{}'::jsonb,
  algorithm text NOT NULL,
  algorithm_version text NOT NULL,
  params jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (a_id, set_rev, algorithm, algorithm_version)
);

CREATE TABLE diff (
  diff_id text PRIMARY KEY,
  report_id text NOT NULL REFERENCES comparison(report_id),
  q_id text NOT NULL,
  diff_type text NOT NULL,
  detail jsonb NOT NULL DEFAULT '{}'::jsonb
);

CREATE TABLE diff_locator (
  diff_id text NOT NULL REFERENCES diff(diff_id),
  locator_seq integer NOT NULL CHECK (locator_seq >= 1),
  side text NOT NULL CHECK (side IN ('ANSWER', 'STANDARD')),
  locator_kind text NOT NULL CHECK (locator_kind IN ('INTERVAL', 'NODE')),
  start_u16 integer,
  end_u16 integer,
  node_id text,
  PRIMARY KEY (diff_id, locator_seq),
  CHECK (
    (locator_kind = 'INTERVAL' AND start_u16 IS NOT NULL AND start_u16 >= 0
      AND end_u16 IS NOT NULL AND end_u16 > start_u16)
    OR (locator_kind = 'NODE' AND node_id IS NOT NULL)
  )
);
CREATE INDEX diff_report_idx ON diff (report_id, q_id);

CREATE TABLE evaluation (
  e_id text PRIMARY KEY,
  a_id text NOT NULL,
  q_id text NOT NULL,
  is_current boolean NOT NULL DEFAULT true,
  score numeric,
  evaluator_id text,
  created_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (a_id, q_id) REFERENCES answer(a_id, q_id)
);
CREATE UNIQUE INDEX evaluation_current_uq ON evaluation (a_id, q_id) WHERE is_current;

CREATE TABLE evaluation_item (
  e_id text NOT NULL REFERENCES evaluation(e_id),
  k_id text NOT NULL REFERENCES knowledge_point(k_id),
  detail jsonb NOT NULL DEFAULT '{}'::jsonb,
  PRIMARY KEY (e_id, k_id)
);

CREATE TABLE released_feedback (
  feedback_id text PRIMARY KEY,
  e_id text NOT NULL,
  k_id text NOT NULL,
  version integer NOT NULL DEFAULT 1 CHECK (version >= 1),
  content jsonb NOT NULL,
  published_by text NOT NULL,
  published_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (e_id, k_id),
  FOREIGN KEY (e_id, k_id) REFERENCES evaluation_item(e_id, k_id)
);

CREATE TABLE audit_event (
  event_id text PRIMARY KEY,
  occurred_at timestamptz NOT NULL,
  actor_id text,
  actor_role text,
  action text NOT NULL,
  target_type text,
  target_scope text,
  target_id text,
  group_id text,
  l_id text,
  d_id text,
  before_value jsonb,
  after_value jsonb,
  correlation_id text,
  details jsonb
);
CREATE INDEX teaching_audit_event_target_idx ON audit_event (target_id, occurred_at);
CREATE INDEX teaching_audit_event_actor_idx ON audit_event (actor_id, occurred_at);

CREATE TABLE receipt (
  actor_id text NOT NULL,
  target_scope text NOT NULL,
  action text NOT NULL,
  idempotency_key text NOT NULL,
  request_hash text NOT NULL,
  response_status integer,
  response_body jsonb,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (actor_id, target_scope, action, idempotency_key)
);

CREATE TABLE outbox (
  event_id text PRIMARY KEY,
  kind text NOT NULL,
  payload jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  published_at timestamptz
);

CREATE TRIGGER material_copy_append_only
  BEFORE UPDATE OR DELETE ON material_copy
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER guide_copy_append_only
  BEFORE UPDATE OR DELETE ON guide_copy
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER content_revision_append_only
  BEFORE UPDATE OR DELETE ON content_revision
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER question_append_only
  BEFORE UPDATE OR DELETE ON question
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER question_knowledge_append_only
  BEFORE UPDATE OR DELETE ON question_knowledge
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER standard_append_only
  BEFORE UPDATE OR DELETE ON standard
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER standard_element_append_only
  BEFORE UPDATE OR DELETE ON standard_element
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER standard_relation_append_only
  BEFORE UPDATE OR DELETE ON standard_relation
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER standard_operand_append_only
  BEFORE UPDATE OR DELETE ON standard_operand
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER comparison_append_only
  BEFORE UPDATE OR DELETE ON comparison
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER diff_append_only
  BEFORE UPDATE OR DELETE ON diff
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER diff_locator_append_only
  BEFORE UPDATE OR DELETE ON diff_locator
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER released_feedback_append_only
  BEFORE UPDATE OR DELETE ON released_feedback
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER audit_event_append_only
  BEFORE UPDATE OR DELETE ON audit_event
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER receipt_append_only
  BEFORE UPDATE OR DELETE ON receipt
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
