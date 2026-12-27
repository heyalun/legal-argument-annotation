import { useEffect, useState, type FormEvent } from 'react'
import { apiRequest } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { AUDIT_CATEGORY_LABELS, auditActionLabel, auditCategoryLabel } from '../labels'
import { EmptyLine, ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'

type AuditEventView = {
  id: string
  actor?: string
  action?: string
  category?: string
  objectId?: string | null
  detail?: string | null
  at?: string
  before?: unknown
  after?: unknown
}

type AuditListResponse = {
  events?: AuditEventView[]
  total?: number
}

type AuditFilters = {
  actor: string
  objectId: string
  action: string
  category: string
}

const CATEGORIES = ['EXPORT', 'FREEZE', 'UNFREEZE', 'FINALIZE', 'PERSONNEL_CHANGE', 'OTHER'] as const

export function AuditPage() {
  const actorId = useActorId()
  const [filters, setFilters] = useState<AuditFilters>({
    actor: '',
    objectId: '',
    action: '',
    category: '',
  })
  const [applied, setApplied] = useState<AuditFilters>(filters)
  const [state, setState] = useState<ActorScopedLoad<{ events: AuditEventView[]; total: number }>>({
    actorId: null,
    data: { events: [], total: 0 },
    loading: false,
    error: null,
  })
  const [reloadToken, setReloadToken] = useState(0)

  useEffect(() => {
    let active = true
    const requestActor = actorId
    setState({ actorId: requestActor, data: { events: [], total: 0 }, loading: true, error: null })
    const params = new URLSearchParams()
    if (applied.actor.trim()) params.set('actor', applied.actor.trim())
    if (applied.objectId.trim()) params.set('objectId', applied.objectId.trim())
    if (applied.action.trim()) params.set('action', applied.action.trim())
    if (applied.category) params.set('category', applied.category)
    const query = params.toString()
    apiRequest<AuditListResponse>(
      `annotation/audit-events${query ? `?${query}` : ''}`,
    )
      .then((data) => {
        if (!active) {
          return
        }
        const events = data.events ?? []
        setState({
          actorId: requestActor,
          data: { events, total: data.total ?? events.length ?? 0 },
          loading: false,
          error: null,
        })
      })
      .catch((err: unknown) => {
        if (active) {
          setState({
            actorId: requestActor,
            data: { events: [], total: 0 },
            loading: false,
            error: err,
          })
        }
      })
    return () => {
      active = false
    }
  }, [applied, actorId, reloadToken])

  const view = actorScopedView(actorId, state, { events: [], total: 0 })
  const events = view.data.events
  const total = view.data.total
  const loading = view.loading
  const error = view.error

  const applyFilters = (event: FormEvent) => {
    event.preventDefault()
    setApplied({ ...filters })
  }

  return (
    <div className="page">
      <PageHeader
        title="审计日志"
        subtitle="按时间、账号和操作类型查询审计记录。"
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

      <form className="panel filter-grid" onSubmit={applyFilters}>
        <label className="field">
          <span>操作人</span>
          <input
            value={filters.actor}
            onChange={(event) => setFilters({ ...filters, actor: event.target.value })}
            placeholder="actor userId"
          />
        </label>
        <label className="field">
          <span>对象 ID</span>
          <input
            value={filters.objectId}
            onChange={(event) => setFilters({ ...filters, objectId: event.target.value })}
            placeholder="task/work/draft ID"
          />
        </label>
        <label className="field">
          <span>动作</span>
          <input
            value={filters.action}
            onChange={(event) => setFilters({ ...filters, action: event.target.value })}
            placeholder="动作编码，如 FREEZE_PROPOSITION"
          />
        </label>
        <label className="field">
          <span>分类</span>
          <select
            value={filters.category}
            onChange={(event) => setFilters({ ...filters, category: event.target.value })}
          >
            <option value="">全部</option>
            {CATEGORIES.map((category) => (
              <option key={category} value={category} title={category}>
                {AUDIT_CATEGORY_LABELS[category] ?? category}
              </option>
            ))}
          </select>
        </label>
        <div className="form-actions">
          <button type="submit" className="btn btn-primary" disabled={loading}>
            查询
          </button>
        </div>
      </form>

      <ErrorNotice error={error} />

      <section className="panel">
        <div className="section-head">
          <h2>事件列表</h2>
          <span className="muted">共 {total} 条</span>
        </div>
        {loading && <LoadingLine />}
        {!loading && !error && events.length === 0 && <EmptyLine label="没有符合条件的审计事件" />}
        {!loading && events.length > 0 && (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>时间</th>
                  <th>操作人</th>
                  <th>动作</th>
                  <th>分类</th>
                  <th>对象</th>
                  <th>说明</th>
                </tr>
              </thead>
              <tbody>
                {events.map((event) => (
                  <tr key={event.id}>
                    <td>
                      <code>{event.at || '—'}</code>
                    </td>
                    <td>{event.actor || '—'}</td>
                    <td>
                      <span title={event.action}>{auditActionLabel(event.action)}</span>
                    </td>
                    <td>
                      <span className="badge badge-muted" title={event.category}>
                        {auditCategoryLabel(event.category)}
                      </span>
                    </td>
                    <td>
                      <code>{event.objectId || '—'}</code>
                    </td>
                    <td>
                      <div>{event.detail || '—'}</div>
                      {(event.before !== null && event.before !== undefined) ||
                      (event.after !== null && event.after !== undefined) ? (
                        <JsonDetails
                          value={{ before: event.before, after: event.after }}
                          label="before / after"
                        />
                      ) : null}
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
