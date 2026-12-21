-- 正式标注库核心模式（V1）
-- 依据：设计 V5.0 §6.1.2 表 6-2、§6.6.2、§6.8.1 表 6-7；契约 contracts/platform/{data-model,states,isolation}.json。
-- 约束分工：数据库负责复合外键、唯一约束、只追加与快照只读、操作数恰填一项；
-- 成员数、模板结构、阶段/时间门禁与指南专业规则由应用服务在事务内校验（设计 §6.8.2）。
-- 本脚本只由 FORMAL 侧迁移执行器应用，与 teaching 库为独立实例，跨域不建数据库外键（ISO-01/ISO-04）。

CREATE FUNCTION reject_append_only_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'append-only table % rejects %', TG_TABLE_NAME, TG_OP;
END;
$$;

CREATE FUNCTION reject_snapshot_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.is_snapshot THEN
      RAISE EXCEPTION 'snapshot % rejects DELETE', TG_TABLE_NAME;
    END IF;
    RETURN OLD;
  END IF;
  IF OLD.is_snapshot THEN
    RAISE EXCEPTION 'snapshot % rejects UPDATE', TG_TABLE_NAME;
  END IF;
  RETURN NEW;
END;
$$;

CREATE FUNCTION guard_cut_segment_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE snap boolean;
BEGIN
  IF TG_OP IN ('UPDATE', 'DELETE') THEN
    SELECT is_snapshot INTO snap FROM cut_revision WHERE c_rev = OLD.c_rev;
    IF snap THEN
      RAISE EXCEPTION 'snapshot cut revision % rejects %', OLD.c_rev, TG_OP;
    END IF;
  END IF;
  IF TG_OP IN ('INSERT', 'UPDATE') THEN
    SELECT is_snapshot INTO snap FROM cut_revision WHERE c_rev = NEW.c_rev;
    IF snap THEN
      RAISE EXCEPTION 'snapshot cut revision % rejects %', NEW.c_rev, TG_OP;
    END IF;
  END IF;
  IF TG_OP = 'DELETE' THEN
    RETURN OLD;
  END IF;
  RETURN NEW;
END;
$$;

CREATE FUNCTION guard_element_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE snap boolean;
BEGIN
  IF TG_OP IN ('UPDATE', 'DELETE') THEN
    SELECT is_snapshot INTO snap FROM element_revision WHERE p_or_draft_rev = OLD.p_or_draft_rev;
    IF snap THEN
      RAISE EXCEPTION 'snapshot element revision % rejects %', OLD.p_or_draft_rev, TG_OP;
    END IF;
  END IF;
  IF TG_OP IN ('INSERT', 'UPDATE') THEN
    SELECT is_snapshot INTO snap FROM element_revision WHERE p_or_draft_rev = NEW.p_or_draft_rev;
    IF snap THEN
      RAISE EXCEPTION 'snapshot element revision % rejects %', NEW.p_or_draft_rev, TG_OP;
    END IF;
  END IF;
  IF TG_OP = 'DELETE' THEN
    RETURN OLD;
  END IF;
  RETURN NEW;
END;
$$;

CREATE TABLE file_blob (
  hash char(64) PRIMARY KEY CHECK (hash ~ '^[0-9a-f]{64}$'),
  size_bytes bigint NOT NULL CHECK (size_bytes >= 0),
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE guide_revision (
  g_rev text PRIMARY KEY,
  status text NOT NULL,
  content_hash char(64) NOT NULL REFERENCES file_blob(hash),
  rule_config jsonb NOT NULL DEFAULT '{}'::jsonb,
  corrections jsonb NOT NULL DEFAULT '[]'::jsonb,
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE guide_label_type (
  g_rev text NOT NULL REFERENCES guide_revision(g_rev),
  type_code text NOT NULL CHECK (type_code IN (
    'IS', 'AS', 'SS', 'JG', 'JD', 'Non-O',
    'SF', 'GF', 'SM', 'SM-C', 'GM-L', 'GM-I', 'GM-U', 'GM-M', 'GM-O'
  )),
  enabled boolean NOT NULL DEFAULT true,
  PRIMARY KEY (g_rev, type_code)
);

CREATE TABLE document (
  doc_id text PRIMARY KEY,
  case_no text NOT NULL UNIQUE,
  title text,
  active_d_rev text,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE document_revision (
  d_rev text PRIMARY KEY,
  doc_id text NOT NULL REFERENCES document(doc_id),
  content_hash char(64) NOT NULL REFERENCES file_blob(hash),
  paragraphs jsonb NOT NULL DEFAULT '[]'::jsonb,
  reasoning_start_u16 integer,
  reasoning_end_u16 integer,
  source_meta jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_by text,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (doc_id, d_rev),
  CHECK ((reasoning_start_u16 IS NULL) = (reasoning_end_u16 IS NULL)),
  CHECK (reasoning_start_u16 IS NULL OR (reasoning_start_u16 >= 0 AND reasoning_end_u16 > reasoning_start_u16))
);

ALTER TABLE document ADD CONSTRAINT document_active_rev_fk
  FOREIGN KEY (doc_id, active_d_rev) REFERENCES document_revision(doc_id, d_rev);

CREATE TABLE task (
  task_id text PRIMARY KEY,
  name text NOT NULL,
  description text,
  course text,
  guide_revision_id text REFERENCES guide_revision(g_rev),
  documents jsonb NOT NULL DEFAULT '[]'::jsonb,
  enabled_label_codes jsonb NOT NULL DEFAULT '[]'::jsonb,
  cancel_required_subclass_acknowledged boolean NOT NULL DEFAULT false,
  diff_threshold numeric(5,4) NOT NULL DEFAULT 0.10 CHECK (diff_threshold BETWEEN 0.05 AND 0.30),
  cut_tolerance_chars integer NOT NULL DEFAULT 2 CHECK (cut_tolerance_chars BETWEEN 0 AND 10),
  advance_mode text NOT NULL DEFAULT 'MANUAL' CHECK (advance_mode IN ('AUTO', 'MANUAL')),
  rounds jsonb NOT NULL DEFAULT '{}'::jsonb,
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED')),
  published_at timestamptz,
  config_locked boolean NOT NULL DEFAULT false,
  created_by text NOT NULL,
  revision integer NOT NULL DEFAULT 1 CHECK (revision >= 1),
  archived boolean NOT NULL DEFAULT false,
  archived_at timestamptz,
  archived_by text,
  deadline_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CHECK (status <> 'PUBLISHED' OR published_at IS NOT NULL),
  CHECK (NOT archived OR archived_at IS NOT NULL),
  CHECK (deadline_at IS NULL OR published_at IS NULL OR deadline_at > published_at)
);

CREATE TABLE work_item (
  work_id text PRIMARY KEY,
  task_id text NOT NULL REFERENCES task(task_id),
  doc_id text NOT NULL REFERENCES document(doc_id),
  d_rev text NOT NULL,
  g_rev text NOT NULL REFERENCES guide_revision(g_rev),
  status text NOT NULL CHECK (status IN (
    'PENDING_CUT', 'CUT_VERIFYING', 'CUT_ALIGNING', 'PENDING_ELEMENT_ANNOTATION',
    'PENDING_PROPOSITION_ADJUDICATION', 'PENDING_RELATION_ANNOTATION',
    'PENDING_RELATION_ADJUDICATION', 'FINALIZED'
  )),
  revision integer NOT NULL DEFAULT 1 CHECK (revision >= 1),
  active_p_rev text,
  final_id text,
  round_co_assignment_ack jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (task_id, doc_id),
  UNIQUE (work_id, doc_id),
  UNIQUE (work_id, doc_id, d_rev, g_rev),
  UNIQUE (work_id, d_rev, g_rev),
  FOREIGN KEY (doc_id, d_rev) REFERENCES document_revision(doc_id, d_rev)
);
CREATE INDEX work_item_task_status_idx ON work_item (task_id, status);
CREATE INDEX work_item_doc_idx ON work_item (doc_id);

CREATE TABLE role_assignment (
  assignment_id text PRIMARY KEY,
  work_id text NOT NULL REFERENCES work_item(work_id),
  round_code text NOT NULL CHECK (round_code IN ('PROPOSITION', 'RELATION')),
  duty text NOT NULL CHECK (duty IN ('ANNOTATOR', 'ADJUDICATOR')),
  user_id text NOT NULL,
  grant_id text,
  valid_from timestamptz NOT NULL DEFAULT now(),
  valid_to timestamptz,
  active boolean NOT NULL DEFAULT true,
  created_at timestamptz NOT NULL DEFAULT now(),
  CHECK (valid_to IS NULL OR valid_to > valid_from)
);
CREATE UNIQUE INDEX role_assignment_active_uq
  ON role_assignment (work_id, round_code, duty, user_id) WHERE active;
CREATE UNIQUE INDEX role_assignment_single_adjudicator_uq
  ON role_assignment (work_id, round_code) WHERE active AND duty = 'ADJUDICATOR';
CREATE INDEX role_assignment_user_work_idx ON role_assignment (user_id, work_id);

CREATE TABLE personnel_change (
  change_id text PRIMARY KEY,
  task_id text NOT NULL REFERENCES task(task_id),
  work_id text NOT NULL REFERENCES work_item(work_id),
  round_code text NOT NULL CHECK (round_code IN ('PROPOSITION', 'RELATION')),
  before_state jsonb NOT NULL,
  after_state jsonb NOT NULL,
  before_co_assignment_acknowledged boolean,
  co_assignment_acknowledged boolean,
  actor_id text NOT NULL,
  occurred_at timestamptz NOT NULL DEFAULT now(),
  reason text
);

CREATE TABLE cut_revision (
  c_rev text PRIMARY KEY,
  work_id text NOT NULL,
  d_rev text NOT NULL,
  g_rev text NOT NULL,
  owner_id text NOT NULL,
  purpose text NOT NULL,
  is_snapshot boolean NOT NULL DEFAULT false,
  row_version integer NOT NULL DEFAULT 1 CHECK (row_version >= 1),
  created_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (work_id, d_rev, g_rev) REFERENCES work_item(work_id, d_rev, g_rev)
);

CREATE TABLE cut_segment (
  c_rev text NOT NULL REFERENCES cut_revision(c_rev),
  ordinal integer NOT NULL CHECK (ordinal >= 0),
  start_u16 integer NOT NULL CHECK (start_u16 >= 0),
  end_u16 integer NOT NULL CHECK (end_u16 > start_u16),
  PRIMARY KEY (c_rev, ordinal)
);
CREATE TRIGGER cut_revision_snapshot_guard
  BEFORE UPDATE OR DELETE ON cut_revision
  FOR EACH ROW EXECUTE FUNCTION reject_snapshot_mutation();
CREATE TRIGGER cut_segment_guard
  BEFORE INSERT OR UPDATE OR DELETE ON cut_segment
  FOR EACH ROW EXECUTE FUNCTION guard_cut_segment_mutation();

CREATE TABLE element_revision (
  p_or_draft_rev text PRIMARY KEY,
  work_id text NOT NULL,
  d_rev text NOT NULL,
  g_rev text NOT NULL,
  owner_id text NOT NULL,
  purpose text NOT NULL,
  is_snapshot boolean NOT NULL DEFAULT false,
  row_version integer NOT NULL DEFAULT 1 CHECK (row_version >= 1),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (p_or_draft_rev, g_rev),
  FOREIGN KEY (work_id, d_rev, g_rev) REFERENCES work_item(work_id, d_rev, g_rev)
);

CREATE TABLE element (
  p_or_draft_rev text NOT NULL,
  element_id text NOT NULL,
  g_rev text NOT NULL,
  start_u16 integer NOT NULL CHECK (start_u16 >= 0),
  end_u16 integer NOT NULL CHECK (end_u16 > start_u16),
  display_no integer NOT NULL CHECK (display_no >= 1),
  type_code text NOT NULL,
  quote_hash char(64) NOT NULL CHECK (quote_hash ~ '^[0-9a-f]{64}$'),
  reason text,
  PRIMARY KEY (p_or_draft_rev, element_id),
  UNIQUE (p_or_draft_rev, display_no),
  UNIQUE (p_or_draft_rev, element_id, g_rev),
  FOREIGN KEY (p_or_draft_rev, g_rev) REFERENCES element_revision(p_or_draft_rev, g_rev),
  FOREIGN KEY (g_rev, type_code) REFERENCES guide_label_type(g_rev, type_code)
);
CREATE TRIGGER element_revision_snapshot_guard
  BEFORE UPDATE OR DELETE ON element_revision
  FOR EACH ROW EXECUTE FUNCTION reject_snapshot_mutation();
CREATE TRIGGER element_guard
  BEFORE INSERT OR UPDATE OR DELETE ON element
  FOR EACH ROW EXECUTE FUNCTION guard_element_mutation();

CREATE TABLE proposition_binding (
  work_id text PRIMARY KEY REFERENCES work_item(work_id),
  task_id text NOT NULL REFERENCES task(task_id),
  doc_id text NOT NULL,
  d_rev text NOT NULL,
  g_rev text NOT NULL,
  c_rev text NOT NULL REFERENCES cut_revision(c_rev),
  revision integer NOT NULL DEFAULT 1 CHECK (revision >= 1),
  decision_draft jsonb,
  draft_elements jsonb NOT NULL DEFAULT '[]'::jsonb,
  updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (work_id, doc_id, d_rev, g_rev) REFERENCES work_item(work_id, doc_id, d_rev, g_rev)
);

CREATE TABLE frozen_version (
  p_rev text PRIMARY KEY,
  work_id text NOT NULL,
  task_id text NOT NULL REFERENCES task(task_id),
  doc_id text NOT NULL,
  d_rev text NOT NULL,
  g_rev text NOT NULL,
  c_rev text NOT NULL REFERENCES cut_revision(c_rev),
  sequence integer NOT NULL CHECK (sequence >= 1),
  status text NOT NULL CHECK (status IN ('ACTIVE', 'SUPERSEDED')),
  frozen_at timestamptz NOT NULL,
  adjudicator_id text NOT NULL,
  participant_ids jsonb NOT NULL,
  source_submission_ids jsonb NOT NULL,
  decision_id text,
  reason text,
  guide_clauses jsonb NOT NULL DEFAULT '[]'::jsonb,
  label_counts jsonb NOT NULL DEFAULT '{}'::jsonb,
  unmatched_rate numeric,
  schema_version text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (work_id, p_rev),
  UNIQUE (work_id, sequence),
  UNIQUE (p_rev, g_rev),
  UNIQUE (p_rev, doc_id, d_rev, g_rev),
  FOREIGN KEY (work_id, doc_id, d_rev, g_rev) REFERENCES work_item(work_id, doc_id, d_rev, g_rev)
);
CREATE UNIQUE INDEX frozen_version_active_uq
  ON frozen_version (work_id) WHERE status = 'ACTIVE';

CREATE TABLE frozen_element (
  p_rev text NOT NULL,
  element_id text NOT NULL,
  g_rev text NOT NULL,
  start_u16 integer NOT NULL CHECK (start_u16 >= 0),
  end_u16 integer NOT NULL CHECK (end_u16 > start_u16),
  display_no integer NOT NULL CHECK (display_no >= 1),
  type_code text NOT NULL,
  quote_hash char(64) NOT NULL CHECK (quote_hash ~ '^[0-9a-f]{64}$'),
  reason text,
  PRIMARY KEY (p_rev, element_id),
  UNIQUE (p_rev, display_no),
  FOREIGN KEY (p_rev, g_rev) REFERENCES frozen_version(p_rev, g_rev),
  FOREIGN KEY (g_rev, type_code) REFERENCES guide_label_type(g_rev, type_code)
);

CREATE TABLE relation_draft (
  draft_id text PRIMARY KEY,
  work_id text NOT NULL REFERENCES work_item(work_id),
  owner_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('PROPOSITION', 'RELATION')),
  operation text,
  bound_p_rev text NOT NULL,
  etag text,
  draft_revision integer NOT NULL DEFAULT 1 CHECK (draft_revision >= 1),
  graph_revision integer NOT NULL DEFAULT 0 CHECK (graph_revision >= 0),
  graph_dirty boolean NOT NULL DEFAULT false,
  relations jsonb NOT NULL DEFAULT '[]'::jsonb,
  submitted boolean NOT NULL DEFAULT false,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (work_id, bound_p_rev) REFERENCES frozen_version(work_id, p_rev)
);

CREATE TABLE draft_change (
  draft_id text NOT NULL REFERENCES relation_draft(draft_id),
  seq integer NOT NULL CHECK (seq >= 1),
  graph_revision integer,
  change jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (draft_id, seq)
);

CREATE TABLE relation_revision (
  r_rev text PRIMARY KEY,
  work_id text NOT NULL,
  p_rev text NOT NULL,
  d_rev text NOT NULL,
  g_rev text NOT NULL,
  snapshot_signature text,
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  layout jsonb NOT NULL DEFAULT '{}'::jsonb,
  UNIQUE (r_rev, p_rev),
  UNIQUE (work_id, p_rev, snapshot_signature),
  FOREIGN KEY (work_id, p_rev) REFERENCES frozen_version(work_id, p_rev),
  FOREIGN KEY (work_id, d_rev, g_rev) REFERENCES work_item(work_id, d_rev, g_rev)
);

CREATE TABLE relation (
  r_rev text NOT NULL REFERENCES relation_revision(r_rev),
  relation_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('S', 'A', 'J', 'M', 'I')),
  seq integer NOT NULL CHECK (seq >= 1),
  signature text NOT NULL,
  expression text NOT NULL DEFAULT '',
  warnings jsonb NOT NULL DEFAULT '[]'::jsonb,
  exception_reason text,
  confirmation_reason text,
  PRIMARY KEY (r_rev, relation_id),
  UNIQUE (r_rev, seq),
  UNIQUE (r_rev, signature)
);

CREATE TABLE operand (
  r_rev text NOT NULL,
  relation_id text NOT NULL,
  ordinal integer NOT NULL CHECK (ordinal >= 1),
  role text NOT NULL CHECK (role IN ('SOURCE', 'TARGET', 'MEMBER')),
  p_rev text NOT NULL,
  element_id text,
  child_relation_id text,
  PRIMARY KEY (r_rev, relation_id, ordinal),
  CHECK ((element_id IS NOT NULL) <> (child_relation_id IS NOT NULL)),
  FOREIGN KEY (r_rev, relation_id) REFERENCES relation(r_rev, relation_id),
  FOREIGN KEY (r_rev, p_rev) REFERENCES relation_revision(r_rev, p_rev),
  FOREIGN KEY (p_rev, element_id) REFERENCES frozen_element(p_rev, element_id),
  FOREIGN KEY (r_rev, child_relation_id) REFERENCES relation(r_rev, relation_id)
);
CREATE INDEX operand_element_idx ON operand (element_id) WHERE element_id IS NOT NULL;
CREATE INDEX operand_child_idx ON operand (child_relation_id) WHERE child_relation_id IS NOT NULL;

CREATE TABLE submission (
  submission_id text PRIMARY KEY,
  work_id text NOT NULL REFERENCES work_item(work_id),
  round_code text NOT NULL CHECK (round_code IN ('CUT', 'PROPOSITION', 'RELATION')),
  owner_id text NOT NULL,
  source_revision_id text NOT NULL,
  p_rev text,
  submitted_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE decision (
  decision_id text PRIMARY KEY,
  work_id text NOT NULL REFERENCES work_item(work_id),
  round_code text NOT NULL CHECK (round_code IN ('PROPOSITION', 'RELATION')),
  p_rev text,
  differences jsonb NOT NULL DEFAULT '[]'::jsonb,
  reason text NOT NULL,
  guide_clauses jsonb NOT NULL DEFAULT '[]'::jsonb,
  actor_id text NOT NULL,
  source_submission_ids jsonb NOT NULL DEFAULT '[]'::jsonb,
  decided_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE final_snapshot (
  final_id text PRIMARY KEY,
  work_id text NOT NULL,
  doc_id text NOT NULL,
  d_rev text NOT NULL,
  g_rev text NOT NULL,
  p_rev text NOT NULL,
  r_rev text NOT NULL,
  proposition_decision_chain jsonb NOT NULL,
  relation_decision_chain jsonb NOT NULL,
  relation_count integer NOT NULL DEFAULT 0 CHECK (relation_count >= 0),
  manual_confirmation boolean NOT NULL DEFAULT false,
  finalized_by text NOT NULL,
  finalized_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (work_id, final_id),
  FOREIGN KEY (work_id, p_rev) REFERENCES frozen_version(work_id, p_rev),
  FOREIGN KEY (r_rev, p_rev) REFERENCES relation_revision(r_rev, p_rev),
  FOREIGN KEY (work_id, doc_id, d_rev, g_rev) REFERENCES work_item(work_id, doc_id, d_rev, g_rev)
);

ALTER TABLE work_item ADD CONSTRAINT work_item_active_p_rev_fk
  FOREIGN KEY (work_id, active_p_rev) REFERENCES frozen_version(work_id, p_rev);
ALTER TABLE work_item ADD CONSTRAINT work_item_final_fk
  FOREIGN KEY (work_id, final_id) REFERENCES final_snapshot(work_id, final_id);

CREATE TABLE audit_event (
  event_id text PRIMARY KEY,
  occurred_at timestamptz NOT NULL,
  actor_id text,
  actor_role text,
  action text NOT NULL,
  target_type text,
  target_scope text,
  target_id text,
  task_id text,
  work_id text,
  before_value jsonb,
  after_value jsonb,
  correlation_id text,
  details jsonb
);
CREATE INDEX audit_event_target_idx ON audit_event (target_id, occurred_at);
CREATE INDEX audit_event_work_idx ON audit_event (work_id, occurred_at);
CREATE INDEX audit_event_actor_idx ON audit_event (actor_id, occurred_at);
CREATE INDEX audit_event_task_idx ON audit_event (task_id, occurred_at);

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

CREATE TABLE export_job (
  job_id text PRIMARY KEY,
  requested_by text NOT NULL,
  final_id text REFERENCES final_snapshot(final_id),
  format text NOT NULL CHECK (format IN ('SVG', 'PNG', 'PDF', 'CSV', 'JSON', 'JPG', 'XLSX')),
  status text NOT NULL,
  snapshot_hash char(64) CHECK (snapshot_hash IS NULL OR snapshot_hash ~ '^[0-9a-f]{64}$'),
  parts jsonb NOT NULL DEFAULT '[]'::jsonb,
  lease_until timestamptz,
  download_log jsonb NOT NULL DEFAULT '[]'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE notification (
  notification_id text PRIMARY KEY,
  recipient_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('TASK_ASSIGNED', 'STAGE_ADVANCED', 'DEADLINE_APPROACHING')),
  task_id text NOT NULL REFERENCES task(task_id),
  work_id text REFERENCES work_item(work_id),
  transition_id text,
  message text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
-- INV-19/INV-20：DEADLINE_APPROACHING 以 (recipientId, taskId, kind) 原子去重；其余两类仍按真实事件逐条保留。
CREATE UNIQUE INDEX notification_deadline_dedupe_uq
  ON notification (recipient_id, task_id, kind)
  WHERE kind = 'DEADLINE_APPROACHING';
CREATE INDEX notification_recipient_idx ON notification (recipient_id, created_at);
CREATE INDEX notification_task_idx ON notification (task_id, kind);

CREATE TRIGGER personnel_change_append_only
  BEFORE UPDATE OR DELETE ON personnel_change
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER frozen_version_append_only
  BEFORE UPDATE OR DELETE ON frozen_version
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER frozen_element_append_only
  BEFORE UPDATE OR DELETE ON frozen_element
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER draft_change_append_only
  BEFORE UPDATE OR DELETE ON draft_change
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER relation_revision_append_only
  BEFORE UPDATE OR DELETE ON relation_revision
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER relation_append_only
  BEFORE UPDATE OR DELETE ON relation
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER operand_append_only
  BEFORE UPDATE OR DELETE ON operand
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER submission_append_only
  BEFORE UPDATE OR DELETE ON submission
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER decision_append_only
  BEFORE UPDATE OR DELETE ON decision
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER final_snapshot_append_only
  BEFORE UPDATE OR DELETE ON final_snapshot
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER audit_event_append_only
  BEFORE UPDATE OR DELETE ON audit_event
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER receipt_append_only
  BEFORE UPDATE OR DELETE ON receipt
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
CREATE TRIGGER notification_append_only
  BEFORE UPDATE OR DELETE ON notification
  FOR EACH ROW EXECUTE FUNCTION reject_append_only_mutation();
