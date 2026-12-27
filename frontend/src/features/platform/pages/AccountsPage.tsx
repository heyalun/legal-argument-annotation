import { useEffect, useState, type FormEvent } from 'react'
import { apiRequest } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { EmptyLine, ErrorNotice, LoadingLine, PageHeader } from '../ui'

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

function AccountChoices({ title, hint, options, selected, onChange }: {
  title: string
  hint: string
  options: { code: string; label: string }[]
  selected: string[]
  onChange: (values: string[]) => void
}) {
  return (
    <fieldset className="account-choices">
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

function formatCodes(codes: string[], labels: Record<string, string>): string {
  if (codes.length === 0) return '—'
  return codes.map((code) => labels[code] ?? code).join('、')
}

const ROLE_LABELS = Object.fromEntries(ROLE_OPTIONS.map((item) => [item.code, item.label]))
const PERMISSION_LABELS = Object.fromEntries(PERMISSION_OPTIONS.map((item) => [item.code, item.label]))

export function AccountsPage() {
  const actorId = useActorId()
  const [state, setState] = useState<ActorScopedLoad<{ accounts: AccountView[]; total: number }>>({
    actorId: null,
    data: { accounts: [], total: 0 },
    loading: false,
    error: null,
  })
  const [reloadToken, setReloadToken] = useState(0)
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
  const [resetFor, setResetFor] = useState<AccountView | null>(null)
  const [newPassword, setNewPassword] = useState('')
  const [query, setQuery] = useState('')
  const [roleFilter, setRoleFilter] = useState('')
  const [statusFilter, setStatusFilter] = useState<'all' | 'active' | 'inactive'>('all')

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
      ...account.systemPermissions,
    ].join(' ').toLowerCase()
    return haystack.includes(keyword)
  })
  const hasFilters = !!keyword || !!roleFilter || statusFilter !== 'all'

  const beginCreate = () => {
    setEditing(null)
    setUserId('')
    setPassword('')
    setRoles([])
    setClassId('')
    setSystemPermissions([])
    setActive(true)
    setFormError(null)
    setMessage(null)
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
    setMessage(null)
    setResetFor(null)
  }

  const submitAccount = async (event: FormEvent) => {
    event.preventDefault()
    setFormError(null)
    setMessage(null)
    if (!editing) {
      if (!userId.trim()) {
        setFormError(new Error('请填写账号'))
        return
      }
      const length = Array.from(password).length
      if (password.trim().length === 0 || length < 8 || length > 128) {
        setFormError(new Error('请输入 8–128 个字符，密码不能全为空格。'))
        return
      }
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
        setEditing(updated)
        setUserId(updated.userId)
        setPassword('')
        setRoles(updated.roles)
        setClassId(updated.classId ?? '')
        setSystemPermissions(updated.systemPermissions)
        setActive(updated.active)
        setMessage(`已保存账号 ${updated.userId}（修订 ${updated.revision}）`)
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
    if (!resetFor) return
    setFormError(null)
    setMessage(null)
    const length = Array.from(newPassword).length
    if (newPassword.trim().length === 0 || length < 8 || length > 128) {
      setFormError(new Error('请输入 8–128 个字符，密码不能全为空格。'))
      return
    }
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
      setMessage(`已重置账号 ${updated.userId} 的密码（修订 ${updated.revision}）`)
      setReloadToken((value) => value + 1)
    } catch (err) {
      setFormError(err)
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div className="page">
      <PageHeader
        title="账号管理"
        subtitle="创建或维护账号，分配角色和权限，或重置密码。"
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={loading}
            onClick={() => setReloadToken((value) => value + 1)}
          >
            刷新
          </button>
        }
      />

      <ErrorNotice error={error} />
      {message && (
        <div className="notice notice-ok" role="status">
          {message}
        </div>
      )}

      <section className="panel">
        <div className="section-head">
          <h2>{editing ? `维护账号：${editing.userId}` : '创建账号'}</h2>
          {editing && (
            <button type="button" className="btn btn-secondary" onClick={beginCreate}>
              改为创建新账号
            </button>
          )}
        </div>
        <form className="account-form" onSubmit={submitAccount}>
          <div className="filter-grid">
            <label className="field">
              <span>账号</span>
              <input
                required value={userId}
                readOnly={Boolean(editing)}
                onChange={(event) => setUserId(event.target.value)}
                placeholder="例如 u_teacher_01"
                autoComplete="off"
              />
            </label>
            {!editing && (
              <label className="field">
                <span>初始密码（8–128 个字符）</span>
                <input
                  required type="password"
                  value={password}
                  onChange={(event) => setPassword(event.target.value)}
                  autoComplete="new-password"
                />
              </label>
            )}
            <label className="field">
              <span>班级 ID（可选）</span>
              <input
                value={classId}
                onChange={(event) => setClassId(event.target.value)}
                placeholder="学生/教师所属班级"
              />
            </label>
          </div>

          <AccountChoices title="业务角色" hint="可多选" options={ROLE_OPTIONS}
            selected={roles} onChange={setRoles} />
          <AccountChoices title="系统权限" hint="独立授权，不计入业务角色" options={PERMISSION_OPTIONS}
            selected={systemPermissions} onChange={setSystemPermissions} />

          <label className="account-status">
            <input type="checkbox" checked={active} onChange={event => setActive(event.target.checked)} />
            <span><strong>账号启用</strong>
              <small>停用后，下次登录将被拒绝（401）。角色和权限变更立即生效。</small>
            </span>
          </label>

          <ErrorNotice error={formError} />

          <div className="form-actions">
            <button type="submit" className="btn btn-primary" disabled={submitting}>
              {submitting ? '提交中…' : editing ? '保存整份维护' : '创建账号'}
            </button>
            {editing && (
              <button
                type="button"
                className="btn btn-secondary"
                onClick={() => {
                  setResetFor(editing)
                  setNewPassword('')
                  setFormError(null)
                }}
              >
                重置该账号密码
              </button>
            )}
          </div>
        </form>
      </section>

      {resetFor && (
        <section className="panel">
          <div className="section-head">
            <h2>重置密码：{resetFor.userId}</h2>
            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => setResetFor(null)}
            >
              取消
            </button>
          </div>
          <form onSubmit={submitReset} className="form-actions">
            <label className="field">
              <span>新密码（8–128 个字符）</span>
              <input
                required type="password"
                value={newPassword}
                onChange={(event) => setNewPassword(event.target.value)}
                autoComplete="new-password"
              />
            </label>
            <button type="submit" className="btn btn-primary" disabled={submitting}>
              确认重置
            </button>
          </form>
        </section>
      )}

      <section className="panel">
        <div className="section-head">
          <h2>账号列表</h2>
          <span className="muted">
            共 {view.data.total} 个账号{hasFilters ? ` · 筛选后 ${filtered.length} 个` : ''}
          </span>
        </div>
        <div className="filter-grid">
          <label className="field">
            <span>搜索账号 / 班级 / 角色</span>
            <input
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              placeholder="输入账号、班级或角色关键字"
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
              <button
                type="button"
                className="btn btn-secondary"
                onClick={() => { setQuery(''); setRoleFilter(''); setStatusFilter('all') }}
              >
                清空筛选
              </button>
            </div>
          )}
        </div>
        {loading && <LoadingLine />}
        {!loading && !error && accounts.length === 0 && <EmptyLine label="暂无账号" />}
        {!loading && !error && accounts.length > 0 && filtered.length === 0 && (
          <EmptyLine label="没有符合筛选条件的账号" />
        )}
        {!loading && accounts.length > 0 && filtered.length > 0 && (
          <div className="table-wrap">
            <table className="data-table">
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
                {filtered.map((account) => (
                  <tr key={account.userId}>
                    <td>
                      <code>{account.userId}</code>
                    </td>
                    <td>{formatCodes(account.roles, ROLE_LABELS)}</td>
                    <td>{account.classId || '—'}</td>
                    <td>{formatCodes(account.systemPermissions, PERMISSION_LABELS)}</td>
                    <td>
                      <span className={account.active ? 'badge badge-ok' : 'badge badge-muted'}>
                        {account.active ? '启用' : '停用'}
                      </span>
                    </td>
                    <td>
                      <div>{account.updatedAt}</div>
                      <span className="muted">
                        {account.updatedBy} · 修订 {account.revision}
                      </span>
                    </td>
                    <td>
                      <div className="form-actions">
                        <button
                          type="button"
                          className="btn btn-secondary"
                          onClick={() => beginEdit(account)}
                        >
                          维护
                        </button>
                        <button
                          type="button"
                          className="btn btn-ghost"
                          onClick={() => {
                            setResetFor(account)
                            setNewPassword('')
                            setFormError(null)
                          }}
                        >
                          重置密码
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  )
}
