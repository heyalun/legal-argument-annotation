import { useActionTarget } from '../ActionFeedback'
import { useEffect, useState, type FormEvent } from 'react'
import { ApiError, apiRequest } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { useAccount } from '../access'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { AUDIT_ACTION_LABELS, AUDIT_CATEGORY_LABELS, auditActionLabel, auditCategoryLabel } from '../labels'
import { ErrorNotice, JsonDetails, LoadingLine, LocalTime, PageHeader } from '../ui'
import { formatLocalDateTimeLabel, fromLocalDateTimeValue } from '../time'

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
  from: string
  to: string
}

const CATEGORIES = ['EXPORT', 'FREEZE', 'UNFREEZE', 'FINALIZE', 'PERSONNEL_CHANGE', 'OTHER'] as const
const PAGE_SIZE = 50
const EMPTY_FILTERS: AuditFilters = {
  actor: '',
  objectId: '',
  action: '',
  category: '',
  from: '',
  to: '',
}

function categoryBadgeClass(category?: string) {
  switch (category) {
    case 'FREEZE':
    case 'UNFREEZE':
      return 'badge badge-warn'
    case 'FINALIZE':
    case 'EXPORT':
      return 'badge badge-ok'
    default:
      return 'badge badge-muted'
  }
}

export function AuditPage() {
  const actorId = useActorId()
  const me = useAccount()
  const [filters, setFilters] = useState<AuditFilters>(EMPTY_FILTERS)
  const [applied, setApplied] = useState<AuditFilters>(filters)
  const [page, setPage] = useState(0)
  const actionTarget = useActionTarget()
  const [filterError, setFilterError] = useState<string | null>(null)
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
    const fromIso = fromLocalDateTimeValue(applied.from)
    const toIso = fromLocalDateTimeValue(applied.to)
    if (fromIso) params.set('from', fromIso)
    if (toIso) params.set('to', toIso)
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

  const forbidden = error instanceof ApiError && error.status === 403
  if (forbidden || (!!me && !(me.systemPermissions ?? []).includes('AUDIT_READ'))) {
    return (
      <div className="page">
        <PageHeader title="审计日志" subtitle="按操作人、动作、分类与时间查询只读审计记录。" />
        <section className="panel">
          <div className="notice notice-warn" role="alert">
            <strong>当前账号没有审计日志读取权限</strong>
            <p>访问此页面需要系统权限「审计日志读取与导出」（AUDIT_READ）。业务角色不会自动获得该权限，如需开通请联系管理员。</p>
          </div>
          <div className="form-actions">
            <Link to="/platform" className="btn btn-secondary" data-back>返回系统首页</Link>
            <button
              type="button"
              className="btn btn-ghost"
              onClick={() => setReloadToken((value) => value + 1)}
              disabled={loading}
            >
              重新检查权限
            </button>
          </div>
        </section>
      </div>
    )
  }

  const totalPages = Math.max(1, Math.ceil(events.length / PAGE_SIZE))
  const safePage = Math.min(page, totalPages - 1)
  const pagedEvents = events.slice(safePage * PAGE_SIZE, (safePage + 1) * PAGE_SIZE)
  const hasAppliedFilters = !!(applied.actor.trim() || applied.objectId.trim() || applied.action.trim()
    || applied.category || applied.from || applied.to)
  const activeFilterCount = [
    applied.actor,
    applied.objectId,
    applied.action,
    applied.category,
    applied.from,
    applied.to,
  ].filter((value) => value.trim()).length

  const applyFilters = (event: FormEvent) => {
    event.preventDefault()
    const fromIso = fromLocalDateTimeValue(filters.from)
    const toIso = fromLocalDateTimeValue(filters.to)
    if (filters.from && !fromIso) {
      setFilterError('起始时间格式无法识别，请重新选择。')
      return
    }
    if (filters.to && !toIso) {
      setFilterError('结束时间格式无法识别，请重新选择。')
      return
    }
    if (fromIso && toIso && fromIso > toIso) {
      setFilterError('起始时间不能晚于结束时间。')
      return
    }
    setFilterError(null)
    setPage(0)
    setApplied({ ...filters })
  }

  const clearFilters = () => {
    setFilterError(null)
    setFilters(EMPTY_FILTERS)
    setApplied(EMPTY_FILTERS)
    setPage(0)
  }

  const reload = () => setReloadToken((value) => value + 1)

  return (
    <div className="page">
      <PageHeader
        title="审计日志"
        subtitle="按操作人、动作、分类与时间查询只读审计记录。"
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={loading}
            onClickCapture={actionTarget.capture} onClick={reload}
          >
            {loading ? '刷新中…' : '刷新'}
          </button>
        }
      />

      <form className="panel" onSubmitCapture={actionTarget.capture} onSubmit={applyFilters} aria-busy={loading}>
        <div className="filter-grid">
          <label className="field">
            <span>操作人</span>
            <input
              value={filters.actor}
              onChange={(event) => setFilters({ ...filters, actor: event.target.value })}
              placeholder="例如 u_adj"
            />
          </label>
          <label className="field">
            <span>动作</span>
            <select
              value={filters.action}
              onChange={(event) => setFilters({ ...filters, action: event.target.value })}
            >
              <option value="">全部动作</option>
              {Object.entries(AUDIT_ACTION_LABELS).map(([code, label]) => (
                <option key={code} value={code}>{label}</option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>分类</span>
            <select
              value={filters.category}
              onChange={(event) => setFilters({ ...filters, category: event.target.value })}
            >
              <option value="">全部分类</option>
              {CATEGORIES.map((category) => (
                <option key={category} value={category} title={category}>
                  {AUDIT_CATEGORY_LABELS[category] ?? category}
                </option>
              ))}
            </select>
          </label>
        </div>

        <details className="utility-details">
          <summary>
            <h2>更多筛选条件（对象 ID、时间区间）</h2>
          </summary>
          <div className="filter-grid">
            <label className="field">
              <span>对象 ID</span>
              <input
                value={filters.objectId}
                onChange={(event) => setFilters({ ...filters, objectId: event.target.value })}
                placeholder="任务 / 工作项 / 草稿 ID"
              />
            </label>
            <label className="field">
              <span>起始时间（{formatLocalDateTimeLabel()}）</span>
              <input
                type="datetime-local"
                value={filters.from}
                onChange={(event) => setFilters({ ...filters, from: event.target.value })}
              />
            </label>
            <label className="field">
              <span>结束时间（{formatLocalDateTimeLabel()}）</span>
              <input
                type="datetime-local"
                value={filters.to}
                onChange={(event) => setFilters({ ...filters, to: event.target.value })}
              />
            </label>
          </div>
        </details>



        <div className="form-actions">
          <button type="submit" className="btn btn-primary" disabled={loading}>
            {loading ? '查询中…' : '查询'}
          </button>
          <button type="button" className="btn btn-secondary" onClick={clearFilters} disabled={loading}>
            清空筛选
          </button>
          {activeFilterCount > 0 && (
            <span className="muted" role="status">已应用 {activeFilterCount} 项筛选</span>
          )}
        </div>
        <ErrorNotice error={filterError} inline />
      </form>

      <section className="panel">
        <div className="section-head">
          <h2>事件列表</h2>
          <span className="muted" role="status" aria-live="polite">
            共 {total} 条{hasAppliedFilters ? ` · 已应用 ${activeFilterCount} 项筛选` : ''}
            {events.length > PAGE_SIZE ? ` · 第 ${safePage + 1} / ${totalPages} 页` : ''}
          </span>
        </div>

        {loading && <LoadingLine label="正在查询审计记录…" />}

        {!loading && !!error && (
          <>
            <ErrorNotice target={actionTarget} error={error} />
            <div className="form-actions">
              <button type="button" className="btn btn-secondary" onClickCapture={actionTarget.capture} onClick={reload}>
                重新加载
              </button>
            </div>
          </>
        )}

        {!loading && !error && events.length === 0 && (
          <div className="empty-next-step">
            <div>
              <p><strong>{hasAppliedFilters ? '没有符合条件的审计事件' : '暂无审计事件'}</strong></p>
              <p className="muted" style={{ marginTop: 4 }}>
                {hasAppliedFilters
                  ? '可放宽时间范围、更换筛选条件，或清空后重新查询。'
                  : '系统写操作与门禁操作会按时间记录在这里。'}
              </p>
            </div>
            {hasAppliedFilters && (
              <button type="button" className="btn btn-secondary" onClick={clearFilters}>
                清空筛选
              </button>
            )}
          </div>
        )}

        {!loading && !error && events.length > 0 && (
          <>
            <style>{'@media (min-width: 981px) { .audit-scroll-hint { display: none; } }'}</style>
            <p className="hint audit-scroll-hint" style={{ margin: 0 }}>
              屏幕较窄时可左右滑动表格，查看分类、对象与说明。
            </p>
            <div className="table-wrap" tabIndex={0} aria-label="审计事件列表，可横向滚动">
            <table className="data-table" style={{ minWidth: 1000 }}>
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
                {pagedEvents.map((event) => {
                  const hasDiff = (event.before !== null && event.before !== undefined)
                    || (event.after !== null && event.after !== undefined)
                  return (
                    <tr key={event.id}>
                      <td style={{ whiteSpace: 'nowrap' }}>
                        <LocalTime value={event.at} />
                      </td>
                      <td style={{ whiteSpace: 'nowrap' }}>{event.actor || '—'}</td>
                      <td style={{ whiteSpace: 'nowrap' }}>
                        <span title={event.action}>{auditActionLabel(event.action)}</span>
                      </td>
                      <td style={{ whiteSpace: 'nowrap' }}>
                        <span className={categoryBadgeClass(event.category)} title={event.category || undefined}>
                          {auditCategoryLabel(event.category)}
                        </span>
                      </td>
                      <td>
                        <code>{event.objectId || '—'}</code>
                      </td>
                      <td>
                        <div>{event.detail || '—'}</div>
                        {hasDiff ? (
                          <JsonDetails
                            value={{ before: event.before, after: event.after }}
                            label="查看变更前后值"
                          />
                        ) : null}
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
          </>
        )}

        {!loading && !error && events.length > PAGE_SIZE && (
          <div className="pagination" aria-label="审计日志分页">
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              disabled={safePage === 0}
              onClick={() => setPage(safePage - 1)}
            >
              上一页
            </button>
            <span className="muted">
              第 {safePage + 1} / {totalPages} 页（每页 {PAGE_SIZE} 条）
            </span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              disabled={safePage >= totalPages - 1}
              onClick={() => setPage(safePage + 1)}
            >
              下一页
            </button>
          </div>
        )}
      </section>
    </div>
  )
}
