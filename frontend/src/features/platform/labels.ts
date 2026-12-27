export const NOTIFICATION_KIND_LABELS: Record<string, string> = {
  TASK_ASSIGNED: '任务分配',
  STAGE_ADVANCED: '阶段推进',
  DEADLINE_APPROACHING: '临近截止',
}

export const AUDIT_CATEGORY_LABELS: Record<string, string> = {
  EXPORT: '导出',
  FREEZE: '冻结',
  UNFREEZE: '解冻',
  FINALIZE: '定稿',
  PERSONNEL_CHANGE: '人员变更',
  OTHER: '其他',
}

export const AUDIT_ACTION_LABELS: Record<string, string> = {
  ADD_RELATION: '新增关系',
  DELETE_RELATION: '删除关系',
  SAVE_DRAFT: '保存草稿',
  SUBMIT_DRAFT: '提交草稿',
  OPEN_DRAFT: '打开草稿',
  REVIEW_DRAFT_GRAPH: '复核草稿图示',
  REFRESH_DRAFT_GRAPH: '刷新草稿图示',
  SAVE_ADJUDICATION_RECORD: '保存关系认定记录',
  CUT_INIT: '初始化切割版',
  CUT_SPLIT: '拆分切割段',
  CUT_MERGE: '合并切割段',
  CUT_SUBMIT: '提交个人切割版',
  BUILD_UNIFIED_CUT: '生成统一切割版',
  START_CUT_VERIFY: '发起切割校验',
  CUT_VERIFY_PASS: '切割校验通过',
  CUT_VERIFY_FAIL: '切割校验未通过',
  FREEZE_PROPOSITION: '冻结命题集',
  UNFREEZE: '解冻命题集',
  REFREEZE: '重新冻结命题集',
  FINALIZE_RELATION: '关系定稿',
  EXPORT: '发起导出',
  IMPORT_DOCUMENT: '导入裁判文书',
  IMPORT_GUIDE: '导入指南版本',
  CONFIRM_GUIDE: '确认绑定指南版本',
  CREATE_TASK: '创建任务草稿',
  UPDATE_TASK: '更新任务草稿',
  PUBLISH_TASK: '发布任务',
  ARCHIVE_TASK: '归档任务',
  UNARCHIVE_TASK: '取消归档任务',
  CHANGE_ASSIGNMENT: '调整人员分工',
  CONFIGURE_ASSIGNMENT: '配置人员分工',
  ADVANCE_CONFIRM: '确认阶段推进',
  ALL_PROPOSITION_SUBMISSIONS_IN: '命题提交齐备',
  ALL_RELATION_SUBMISSIONS_IN: '关系提交齐备',
  REOPEN_REQUEST: '提交重开申请',
  APPROVE_ROLLBACK: '批准回退',
  EXECUTE_ROLLBACK: '执行回退',
  CREATE_ACCOUNT: '创建账号',
  UPDATE_ACCOUNT: '更新账号',
  RESET_ACCOUNT_PASSWORD: '重置账号密码',
  GRANT: '授予权限',
  REVOKE: '撤销权限',
  GRANT_CLASS_MEMBER: '授予班级成员',
  REVOKE_CLASS_MEMBER: '撤销班级成员',
  GRANT_LEARNING_OBJECT: '授予教学对象',
  REVOKE_LEARNING_OBJECT: '撤销教学对象',
  NOTIFY_PUBLISH: '发送发布通知',
  NOTIFY_STAGE: '发送阶段推进通知',
  SYSTEM_RESTORE: '系统备份恢复',
  TEACHING_CLAIM_ASSIGNMENT: '领取教学任务',
  TEACHING_CREATE_STANDARD_SET: '创建教学标准集',
  TEACHING_PUBLISH_STANDARD_SET: '发布教学标准集',
  TEACHING_PUBLISH_RELEASE: '发布教学版本',
  TEACHING_OPEN_ATTEMPT: '开始练习',
  TEACHING_SAVE_ANSWER: '保存练习答案',
  TEACHING_SUBMIT_ATTEMPT: '提交练习',
}

export function notificationKindLabel(kind?: string) {
  if (!kind) return '通知'
  return NOTIFICATION_KIND_LABELS[kind] ?? kind
}

export function auditCategoryLabel(category?: string) {
  if (!category) return '—'
  return AUDIT_CATEGORY_LABELS[category] ?? category
}

export function auditActionLabel(action?: string) {
  if (!action) return '—'
  return AUDIT_ACTION_LABELS[action] ?? action
}
