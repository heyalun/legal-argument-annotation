-- 教学库班级成员授予管理（V3）
-- 依据：设计 V5.0 §6.4 授权与恢复、§6.2 表 6-3；UC V1.1 §5.3 UC04；契约 contracts/platform/{data-model,permissions,api-conventions}.json。
-- 授予记录只追加语义：撤回仅将指定授予置为非活动并留痕（revoked_by/revoked_at/revocation_reason），不删除历史；
-- class_member.externally_initialized 区分外部初始化/直接成员基线（true）与授予管理的成员状态（false）。

ALTER TABLE class_member
  ADD COLUMN externally_initialized boolean NOT NULL DEFAULT true;

CREATE TABLE class_member_grant (
  grant_id text PRIMARY KEY,
  group_id text NOT NULL REFERENCES class_group(group_id),
  user_id text NOT NULL,
  scope text NOT NULL DEFAULT 'CLASS_MEMBER' CHECK (scope = 'CLASS_MEMBER'),
  granted_by text NOT NULL,
  granted_at timestamptz NOT NULL,
  active boolean NOT NULL DEFAULT true,
  revoked_by text,
  revoked_at timestamptz,
  reason text,
  revocation_reason text,
  revision integer NOT NULL DEFAULT 1 CHECK (revision >= 1),
  CHECK (
    (active AND revoked_by IS NULL AND revoked_at IS NULL)
    OR (NOT active AND revoked_by IS NOT NULL AND revoked_at IS NOT NULL)
  )
);
CREATE INDEX class_member_grant_group_user_idx ON class_member_grant (group_id, user_id, active);
