import { SuccessNotice } from '../ActionFeedback'
import { useEffect, useRef, useState, type FormEvent } from 'react'
import { ApiError, apiRequest } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { useAccount } from '../access'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { confirmAction } from '../confirm'
import { ErrorNotice, LoadingLine, LocalTime, PageHeader } from '../ui'

type AccountView = {
  userId: string
  roles: string[]
  classId: string | null
  systemPermissions: string[]
  active: boolean
  createdAt: string
  createdBy: string
  updatedAt: string
  updatedBy: string
  passwordUpdatedAt: string
  revision: number
  etag: string
}

type AccountsResponse = {
  accounts?: AccountView[]
  total?: number
}

export const ROLE_OPTIONS = [
  { code: 'TASK_CREATOR', label: '任务创建者' },
  { code: 'PROPOSITION_ANNOTATOR', label: '命题标注员' },
  { code: 'PROPOSITION_ADJUDICATOR', label: '命题裁定者' },
  { code: 'RELATION_ANNOTATOR', label: '关系标注员' },
  { code: 'RELATION_ADJUDICATOR', label: '关系裁定者' },
  { code: 'TEACHER', label: '教师' },
  { code: 'STUDENT', label: '学生' },
]

export const PERMISSION_OPTIONS = [
  { code: 'AUDIT_READ', label: '审计日志读取与导出' },
  { code: 'BACKUP_RESTORE', label: '全场备份与恢复' },
  { code: 'ACCOUNT_MANAGE', label: '账号创建与维护' },
]

function toggle(values: string[], code: string, checked: boolean): string[] {
  if (checked) {
    return values.includes(code) ? values : [...values, code]
  }
  return values.filter((item) => item !== code)
}

function AccountChoices({ title, hint, options, selected, onChange, disabled }: {
  title: string
  hint: string
  options: { code: string; label: string }[]
  selected: string[]
  onChange: (values: string[]) => void
  disabled?: boolean
}) {
  return (
    <fieldset className="account-choices" disabled={disabled}>
      <legend>{title}<small>{hint}</small></legend>
      <div>
        {options.map(({ code, label }) => (
          <label key={code}>
            <input
              type="checkbox"
              checked={selected.includes(code)}
              onChange={event => onChange(toggle(selected, code, event.target.checked))}
            />
            <span><strong>{label}</strong><small>{code}</small></span>
          </label>
        ))}
      </div>
    </fieldset>
  )
}

const ROLE_LABELS: Record<string, string> = Object.fromEntries(ROLE_OPTIONS.map((item) => [item.code, item.label]))
const PERMISSION_LABELS: Record<string, string> = Object.fromEntries(PERMISSION_OPTIONS.map((item) => [item.code, item.label]))

export function AccountsPage() {
  const actorId = useActorId()
  const me = useAccount()
  const [state, setState] = useState<ActorScopedLoad<{ accounts: AccountView[]; total: number }>>({
    actorId: null,
    data: { accounts: [], total: 0 },
    loading: false,
    error: null,
  })
  const [reloadToken, setReloadToken] = useState(0)
  const [formOpen, setFormOpen] = useState(false)
  const [editing, setEditing] = useState<AccountView | null>(null)
  const [userId, setUserId] = useState('')
  const [password, setPassword] = useState('')
  const [roles, setRoles] = useState<string[]>([])
  const [classId, setClassId] = useState('')
  const [systemPermissions, setSystemPermissions] = useState<string[]>([])
  const [active, setActive] = useState(true)
  const [submitting, setSubmitting] = useState(false)
  const [formError, setFormError] = useState<unknown>(null)
  const [message, setMessage] = useState<string | null>(null)
  const [resetDone, setResetDone] = useState(false)
  const [resetFor, setResetFor] = useState<AccountView | null>(null)
  const [newPassword, setNewPassword] = useState('')
  const [resetError, setResetError] = useState<unknown>(null)
  const [query, setQuery] = useState('')
  const [roleFilter, setRoleFilter] = useState('')
  const [statusFilter, setStatusFilter] = useState<'all' | 'active' | 'inactive'>('all')
  const formRef = useRef<HTMLElement>(null)
  const resetRef = useRef<HTMLElement>(null)
  const firstFieldRef = useRef<HTMLInputElement>(null)
  const resetPasswordRef = useRef<HTMLInputElement>(null)

  useEffect(() => {
    let activeRequest = true
    const requestActor = actorId
    setState({ actorId: requestActor, data: { accounts: [], total: 0 }, loading: true, error: null })
    apiRequest<AccountsResponse>('annotation/system/accounts')
      .then((data) => {
        if (!activeRequest) return
        const accounts = data.accounts ?? []
        setState({
          actorId: requestActor,
          data: { accounts, total: data.total ?? accounts.length },
          loading: false,
          error: null,
        })
      })
      .catch((err: unknown) => {
        if (activeRequest) {
          setState({
            actorId: requestActor,
            data: { accounts: [], total: 0 },
            loading: false,
            error: err,
          })
        }
      })
    return () => {
      activeRequest = false
    }
  }, [actorId, reloadToken])

  const view = actorScopedView(actorId, state, { accounts: [], total: 0 })
  const accounts = view.data.accounts
  const loading = view.loading
  const error = view.error
  const refresh = () => setReloadToken((value) => value + 1)

  useEffect(() => {
    if (!formOpen) return
    formRef.current?.scrollIntoView({ block: 'nearest' })
    if (!editing) firstFieldRef.current?.focus({ preventScroll: true })
  }, [formOpen, editing])

  useEffect(() => {
    if (!resetFor) return
    resetRef.current?.scrollIntoView({ block: 'nearest' })
    resetPasswordRef.current?.focus({ preventScroll: true })
  }, [resetFor])

  const forbidden = error instanceof ApiError && error.status === 403
  if (forbidden || (!!me && !(me.systemPermissions ?? []).includes('ACCOUNT_MANAGE'))) {
    return (
      <div className="page">
        <PageHeader
          title="账号管理"
          subtitle="创建或维护账号，分配角色与系统权限，或重置密码。"
        />
        <section className="panel">
          <div className="notice notice-warn" role="alert">
            <strong>当前账号没有账号管理权限</strong>
            <p>访问此页面需要系统权限「账号创建与维护」（ACCOUNT_MANAGE）。如需开通，请联系管理员为你的账号分配该权限。</p>
          </div>
          <div className="form-actions">
            <Link to="/platform" className="btn btn-secondary" data-back>返回系统首页</Link>
            <button type="button" className="btn btn-ghost" onClick={refresh} disabled={loading}>
              重新检查权限
            </button>
          </div>
        </section>
      </div>
    )
  }

  const keyword = query.trim().toLowerCase()
  const filtered = accounts.filter((account) => {
    if (roleFilter && !account.roles.includes(roleFilter)) return false
    if (statusFilter === 'active' && !account.active) return false
    if (statusFilter === 'inactive' && account.active) return false
    if (!keyword) return true
    const haystack = [
      account.userId,
      account.classId ?? '',
      ...account.roles,
      ...account.roles.map((code) => ROLE_LABELS[code] ?? ''),
      ...account.systemPermissions,
      ...account.systemPermissions.map((code) => PERMISSION_LABELS[code] ?? ''),
    ].join(' ').toLowerCase()
    return haystack.includes(keyword)
  })
  const hasFilters = !!keyword || !!roleFilter || statusFilter !== 'all'
  const editingDirty = !!editing && (
    active !== editing.active ||
    classId.trim() !== (editing.classId ?? '') ||
    [...roles].sort().join('|') !== [...editing.roles].sort().join('|') ||
    [...systemPermissions].sort().join('|') !== [...editing.systemPermissions].sort().join('|')
  )

  const clearFilters = () => {
    setQuery('')
    setRoleFilter('')
    setStatusFilter('all')
  }

  const beginCreate = () => {
    setEditing(null)
    setUserId('')
    setPassword('')
    setRoles([])
    setClassId('')
    setSystemPermissions([])
    setActive(true)
    setFormError(null)
    setResetDone(false)
    setMessage(null)
    setFormOpen(true)
    setResetFor(null)
    setResetError(null)
  }

  const beginEdit = (account: AccountView) => {
    setEditing(account)
    setUserId(account.userId)
    setPassword('')
    setRoles(account.roles)
    setClassId(account.classId ?? '')
    setSystemPermissions(account.systemPermissions)
    setActive(account.active)
    setFormError(null)
    setResetDone(false)
    setMessage(null)
    setResetFor(null)
    setResetError(null)
    setFormOpen(true)
  }

  const confirmDiscard = async () => {
    if (!editingDirty) return true
    return confirmAction('当前账号有未保存的修改，继续操作将丢弃这些修改。', {
      title: '放弃未保存的修改',
      confirmLabel: '放弃修改',
      cancelLabel: '继续编辑',
      danger: true,
    })
  }

  const openCreate = async () => {
    if (formOpen && !editing) {
      firstFieldRef.current?.focus({ preventScroll: true })
      return
    }
    if (!(await confirmDiscard())) return
    beginCreate()
  }

  const openEdit = async (account: AccountView) => {
    if (formOpen && editing?.userId === account.userId) return
    if (!(await confirmDiscard())) return
    beginEdit(account)
  }

  const closeForm = async () => {
    if (submitting) return
    if (!(await confirmDiscard())) return
    setFormOpen(false)
    setEditing(null)
    setFormError(null)
    setUserId('')
    setPassword('')
    setRoles([])
    setClassId('')
    setSystemPermissions([])
    setActive(true)
  }

  const openReset = (account: AccountView) => {
    setResetFor(account)
    setNewPassword('')
    setResetError(null)
  }

  const closeReset = () => {
    if (submitting) return
    setResetFor(null)
    setNewPassword('')
    setResetError(null)
  }

  const submitAccount = async (event: FormEvent) => {
    event.preventDefault()
    if (submitting) return
    setFormError(null)
    setResetDone(false)
    setMessage(null)
    if (!editing) {
      if (!userId.trim()) {
        setFormError(new Error('请填写账号'))
        firstFieldRef.current?.focus()
        return
      }
      const length = Array.from(password).length
      if (password.trim().length === 0 || length < 8 || length > 128) {
        setFormError(new Error('请输入 8–128 个字符，密码不能全为空格。'))
        return
      }
    }
    if (editing && editing.active && !active) {
      const self = editing.userId === actorId
      const confirmed = await confirmAction(
        self
          ? `停用后账号 ${editing.userId} 将无法再次登录，当前会话也会失效。确定停用当前登录账号吗？`
          : `停用后账号 ${editing.userId} 下次登录将被拒绝，角色与权限变更立即生效。确定停用该账号吗？`,
        { title: '停用账号', confirmLabel: '确认停用', cancelLabel: '取消', danger: true },
      )
      if (!confirmed) return
    }
    setSubmitting(true)
    try {
      const trimmedClassId = classId.trim()
      if (editing) {
        const updated = await apiRequest<AccountView>(
          `annotation/system/accounts/${encodeURIComponent(editing.userId)}`,
          {
            method: 'PUT',
            ifMatch: editing.etag,
            autoIdempotency: true,
            body: {
              roles,
              classId: trimmedClassId ? trimmedClassId : null,
              systemPermissions,
              active,
            },
          },
        )
        const statusNote = editing.active && !updated.active
          ? '，账号已停用'
          : !editing.active && updated.active
            ? '，账号已启用'
            : ''
        setEditing(updated)
        setUserId(updated.userId)
        setPassword('')
        setRoles(updated.roles)
        setClassId(updated.classId ?? '')
        setSystemPermissions(updated.systemPermissions)
        setActive(updated.active)
        setResetFor((current) => (current && current.userId === updated.userId ? null : current))
        setMessage(`已保存账号 ${updated.userId}（修订 ${updated.revision}）${statusNote}`)
      } else {
        const created = await apiRequest<AccountView>('annotation/system/accounts', {
          method: 'POST',
          autoIdempotency: true,
          body: {
            userId: userId.trim(),
            password,
            roles,
            classId: trimmedClassId ? trimmedClassId : null,
            systemPermissions,
            active,
          },
        })
        setEditing(created)
        setUserId(created.userId)
        setPassword('')
        setRoles(created.roles)
        setClassId(created.classId ?? '')
        setSystemPermissions(created.systemPermissions)
        setActive(created.active)
        setMessage(`已创建账号 ${created.userId}`)
      }
      setReloadToken((value) => value + 1)
    } catch (err) {
      setFormError(err)
    } finally {
      setSubmitting(false)
    }
  }

  const submitReset = async (event: FormEvent) => {
    event.preventDefault()
    if (!resetFor || submitting) return
    setResetError(null)
    setResetDone(false)
    setMessage(null)
    const length = Array.from(newPassword).length
    if (newPassword.trim().length === 0 || length < 8 || length > 128) {
      setResetError(new Error('请输入 8–128 个字符，密码不能全为空格。'))
      return
    }
    const confirmed = await confirmAction(
      `将重置账号 ${resetFor.userId} 的登录密码。重置后原密码立即失效，该账号需使用新密码重新登录。`,
      { title: '重置密码', confirmLabel: '确认重置', cancelLabel: '取消', danger: true },
    )
    if (!confirmed) return
    setSubmitting(true)
    try {
      const updated = await apiRequest<AccountView>(
        `annotation/system/accounts/${encodeURIComponent(resetFor.userId)}/password-resets`,
        {
          method: 'POST',
          ifMatch: resetFor.etag,
          autoIdempotency: true,
          body: { password: newPassword },
        },
      )
      setResetFor(null)
      setNewPassword('')
      if (editing && editing.userId === updated.userId) {
        setEditing(updated)
        setRoles(updated.roles)
        setClassId(updated.classId ?? '')
        setSystemPermissions(updated.systemPermissions)
        setActive(updated.active)
      }
      setResetDone(true)
      setMessage(`已重置账号 ${updated.userId} 的密码（修订 ${updated.revision}）`)
      setReloadToken((value) => value + 1)
    } catch (err) {
      setResetError(err)
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div className="page">
      <PageHeader
        title="账号管理"
        subtitle="创建或维护账号，分配角色与系统权限，或重置密码。"
        actions={
          <>
            <button
              type="button"
              className="btn btn-ghost"
              disabled={loading}
              onClick={refresh}
            >
              {loading ? '刷新中…' : '刷新'}
            </button>
            <button
              type="button"
              className="btn btn-primary"
              onClick={openCreate}
              disabled={submitting}
            >
              创建账号
            </button>
          </>
        }
      />

      {!!error && (
        <section className="panel">
          <ErrorNotice error={error} />
          <div className="form-actions">
            <button type="button" className="btn btn-secondary" onClick={refresh} disabled={loading}>
              重新加载
            </button>
          </div>
        </section>
      )}

      <SuccessNotice>{!error && resetDone && message}</SuccessNotice>
      {!error && resetFor && (
        <section
          ref={resetRef}
          className="panel"
          style={{ scrollMarginTop: 96 }}
          aria-label={`重置 ${resetFor.userId} 的密码`}
        >
          <div className="section-head">
            <h2>重置密码：{resetFor.userId}</h2>
            <button type="button" className="btn btn-ghost" onClick={closeReset} disabled={submitting}>
              取消
            </button>
          </div>
          <p className="hint" style={{ margin: 0 }}>重置后原密码立即失效，该账号需使用新密码重新登录。</p>
          <form onSubmit={submitReset} className="form-actions" style={{ alignItems: 'flex-end' }} aria-busy={submitting}>
            <label className="field" style={{ flex: '1 1 260px' }}>
              <span>新密码（8–128 个字符）</span>
              <input
                ref={resetPasswordRef}
                required
                type="password"
                value={newPassword}
                onChange={(event) => setNewPassword(event.target.value)}
                autoComplete="new-password"
                disabled={submitting}
              />
            </label>
            <button type="submit" className="btn btn-primary" disabled={submitting}>
              {submitting ? '重置中…' : '确认重置'}
            </button>
          </form>
          <ErrorNotice inline error={resetError} />
        </section>
      )}

      {!error && (
        <>
          <section
            ref={formRef}
            className="panel"
            style={{ display: formOpen ? undefined : 'none', scrollMarginTop: 96 }}
            aria-label={editing ? `维护账号 ${editing.userId}` : '创建账号'}
          >
            <div className="section-head">
              <h2>{editing ? `维护账号：${editing.userId}` : '创建账号'}</h2>
              {editing && (
                <button type="button" className="btn btn-secondary" onClick={openCreate} disabled={submitting}>
                  改为创建新账号
                </button>
              )}
            </div>
            {editing && (
              <p className="hint" style={{ marginTop: -6 }}>
                账号不可改名；保存后角色与权限立即生效。
                {editingDirty ? <> <span className="badge badge-attention" role="status">有未保存的修改</span></> : ` 当前修订 ${editing.revision}。`}
              </p>
            )}
            <form className="account-form" onSubmit={submitAccount} aria-busy={submitting}>
              <div className="filter-grid">
                <label className="field">
                  <span>账号</span>
                  <input
                    ref={firstFieldRef}
                    required
                    value={userId}
                    readOnly={Boolean(editing)}
                    disabled={submitting}
                    onChange={(event) => setUserId(event.target.value)}
                    placeholder="例如 u_teacher_01"
                    autoComplete="off"
                    autoCapitalize="none"
                    spellCheck={false}
                  />
                </label>
                {!editing && (
                  <label className="field">
                    <span>初始密码（8–128 个字符）</span>
                    <input
                      required
                      type="password"
                      value={password}
                      disabled={submitting}
                      onChange={(event) => setPassword(event.target.value)}
                      autoComplete="new-password"
                    />
                  </label>
                )}
                <label className="field">
                  <span>班级 ID（可选）</span>
                  <input
                    value={classId}
                    disabled={submitting}
                    onChange={(event) => setClassId(event.target.value)}
                    placeholder="学生 / 教师所属班级"
                  />
                </label>
              </div>

              <AccountChoices
                title="业务角色"
                hint="可多选"
                options={ROLE_OPTIONS}
                selected={roles}
                onChange={setRoles}
                disabled={submitting}
              />
              <AccountChoices
                title="系统权限"
                hint="独立授权，不计入业务角色"
                options={PERMISSION_OPTIONS}
                selected={systemPermissions}
                onChange={setSystemPermissions}
                disabled={submitting}
              />

              <label className="account-status">
                <input
                  type="checkbox"
                  checked={active}
                  disabled={submitting}
                  onChange={event => setActive(event.target.checked)}
                />
                <span>
                  <strong>{active ? '账号启用' : '账号停用'}</strong>
                  <small>停用后，下次登录将被拒绝（401）。角色和权限变更立即生效。</small>
                </span>
              </label>



              <div className="form-actions">
                <button type="submit" className="btn btn-primary" disabled={submitting}>
                  {submitting ? '保存中…' : editing ? '保存修改' : '创建账号'}
                </button>
                <button
                  type="button"
                  className="btn btn-secondary"
                  onClick={closeForm}
                  disabled={submitting}
                >
                  取消
                </button>
                {editing && (
                  <button
                    type="button"
                    className="btn btn-ghost"
                    disabled={submitting}
                    onClick={() => openReset(editing)}
                  >
                    重置该账号密码
                  </button>
                )}
              </div>
              <ErrorNotice inline error={formError} />
              <SuccessNotice>{!resetDone && message}</SuccessNotice>
            </form>
          </section>

          <section className="panel">
            <div className="section-head">
              <h2>账号列表</h2>
              <span className="muted" role="status" aria-live="polite">
                共 {view.data.total} 个账号{hasFilters ? ` · 筛选后 ${filtered.length} 个` : ''}
              </span>
            </div>
            <div className="filter-grid">
              <label className="field">
                <span>搜索账号、班级或角色</span>
                <input
                  value={query}
                  onChange={(event) => setQuery(event.target.value)}
                  placeholder="例如 u_teacher、CLASS_A、教师"
                  aria-label="搜索账号"
                />
              </label>
              <label className="field">
                <span>按角色筛选</span>
                <select value={roleFilter} onChange={(event) => setRoleFilter(event.target.value)}>
                  <option value="">全部角色</option>
                  {ROLE_OPTIONS.map((role) => (
                    <option key={role.code} value={role.code}>{role.label}</option>
                  ))}
                </select>
              </label>
              <label className="field">
                <span>按状态筛选</span>
                <select
                  value={statusFilter}
                  onChange={(event) => setStatusFilter(event.target.value as 'all' | 'active' | 'inactive')}
                >
                  <option value="all">全部状态</option>
                  <option value="active">启用</option>
                  <option value="inactive">停用</option>
                </select>
              </label>
              {hasFilters && (
                <div className="form-actions">
                  <button type="button" className="btn btn-secondary" onClick={clearFilters}>
                    清空筛选
                  </button>
                </div>
              )}
            </div>
            {loading && <LoadingLine label="正在加载账号…" />}
            {!loading && accounts.length === 0 && (
              <div className="empty-next-step">
                <div>
                  <p><strong>还没有账号</strong></p>
                  <p className="muted" style={{ marginTop: 4 }}>创建账号并分配角色与权限后，成员即可登录系统。</p>
                </div>
                <button type="button" className="btn btn-primary" onClick={openCreate}>
                  创建账号
                </button>
              </div>
            )}
            {!loading && accounts.length > 0 && filtered.length === 0 && (
              <div className="empty-next-step">
                <p className="muted">没有符合当前筛选条件的账号。</p>
                <button type="button" className="btn btn-secondary" onClick={clearFilters}>
                  清空筛选
                </button>
              </div>
            )}
            {!loading && filtered.length > 0 && (
              <>
                <style>{'@media (min-width: 981px) { .accounts-scroll-hint { display: none; } }'}</style>
                <p className="hint accounts-scroll-hint" style={{ margin: 0 }}>
                  屏幕较窄时可左右滑动表格，查看全部列与行内操作。
                </p>
                <div className="table-wrap" tabIndex={0} aria-label="账号列表，可横向滚动">
                <table className="data-table" style={{ minWidth: 1080 }}>
                  <thead>
                    <tr>
                      <th>账号</th>
                      <th>角色</th>
                      <th>班级</th>
                      <th>系统权限</th>
                      <th>状态</th>
                      <th>最近更新</th>
                      <th>操作</th>
                    </tr>
                  </thead>
                  <tbody>
                    {filtered.map((account) => {
                      const isEditingRow = formOpen && editing?.userId === account.userId
                      return (
                        <tr
                          key={account.userId}
                          style={isEditingRow ? { background: 'var(--accent-soft)' } : undefined}
                        >
                          <td style={{ whiteSpace: 'nowrap' }}>
                            <code>{account.userId}</code>
                            {account.userId === actorId && (
                              <div className="muted" style={{ fontSize: 11 }}>当前登录账号</div>
                            )}
                          </td>
                          <td>
                            {account.roles.length > 0 ? (
                              <div className="badge-row" style={{ flexWrap: 'nowrap' }}>
                                {account.roles.map((code) => (
                                  <span key={code} className="badge badge-muted" title={code}>
                                    {ROLE_LABELS[code] ?? code}
                                  </span>
                                ))}
                              </div>
                            ) : <span className="muted">—</span>}
                          </td>
                          <td style={{ whiteSpace: 'nowrap' }}>{account.classId || '—'}</td>
                          <td>
                            {account.systemPermissions.length > 0 ? (
                              <div className="badge-row" style={{ flexWrap: 'nowrap' }}>
                                {account.systemPermissions.map((code) => (
                                  <span key={code} className="badge badge-muted" title={code}>
                                    {PERMISSION_LABELS[code] ?? code}
                                  </span>
                                ))}
                              </div>
                            ) : <span className="muted">—</span>}
                          </td>
                          <td style={{ whiteSpace: 'nowrap' }}>
                            <span className={account.active ? 'badge badge-ok' : 'badge badge-locked'}>
                              {account.active ? '启用' : '停用'}
                            </span>
                          </td>
                          <td style={{ whiteSpace: 'nowrap' }}>
                            <div><LocalTime value={account.updatedAt} /></div>
                            <span className="muted" style={{ fontSize: 11 }}>
                              {account.updatedBy} · 修订 {account.revision}
                            </span>
                          </td>
                          <td>
                            <div className="form-actions" style={{ gap: 6, flexWrap: 'nowrap' }}>
                              <button
                                type="button"
                                className="btn btn-secondary btn-sm"
                                aria-label={`维护账号 ${account.userId}`}
                                onClick={() => openEdit(account)}
                              >
                                维护
                              </button>
                              <button
                                type="button"
                                className="btn btn-ghost btn-sm"
                                aria-label={`重置账号 ${account.userId} 的密码`}
                                onClick={() => openReset(account)}
                              >
                                重置密码
                              </button>
                            </div>
                          </td>
                        </tr>
                      )
                    })}
                  </tbody>
                </table>
              </div>
              </>
            )}
          </section>
        </>
      )}
    </div>
  )
}
