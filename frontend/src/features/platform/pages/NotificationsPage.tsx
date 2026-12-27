import { LocalTime } from '../ui'
import { useEffect, useState } from 'react'
import { apiRequest } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { notificationKindLabel } from '../labels'
import { EmptyLine, ErrorNotice, LoadingLine, PageHeader } from '../ui'

type NotificationView = {
  notificationId: string
  recipientId?: string
  kind?: string
  taskId?: string | null
  workId?: string | null
  transitionId?: string | null
  message?: string
  createdAt?: string
}

type NotificationListResponse = {
  notifications?: NotificationView[]
  total?: number
}

const KINDS = [
  { value: '', label: '全部类型' },
  { value: 'TASK_ASSIGNED', label: '任务分配' },
  { value: 'STAGE_ADVANCED', label: '阶段推进' },
  { value: 'DEADLINE_APPROACHING', label: '临近截止' },
]

export function NotificationsPage() {
  const actorId = useActorId()
  const [kind, setKind] = useState('')
  const [state, setState] = useState<ActorScopedLoad<{ items: NotificationView[]; total: number }>>({
    actorId: null,
    data: { items: [], total: 0 },
    loading: false,
    error: null,
  })
  const [reloadToken, setReloadToken] = useState(0)

  useEffect(() => {
    let active = true
    const requestActor = actorId
    setState({ actorId: requestActor, data: { items: [], total: 0 }, loading: true, error: null })
    const query = kind ? `?kind=${encodeURIComponent(kind)}` : ''
    apiRequest<NotificationListResponse>(`annotation/notifications${query}`)
      .then((data) => {
        if (!active) {
          return
        }
        const items = data.notifications ?? []
        setState({
          actorId: requestActor,
          data: { items, total: data.total ?? items.length ?? 0 },
          loading: false,
          error: null,
        })
      })
      .catch((err: unknown) => {
        if (active) {
          setState({
            actorId: requestActor,
            data: { items: [], total: 0 },
            loading: false,
            error: err,
          })
        }
      })
    return () => {
      active = false
    }
  }, [kind, actorId, reloadToken])

  const view = actorScopedView(actorId, state, { items: [], total: 0 })
  const items = view.data.items
  const total = view.data.total
  const loading = view.loading
  const error = view.error

  return (
    <div className="page">
      <PageHeader
        title="站内通知"
        subtitle="仅列出当前操作人收到的任务分配、阶段推进与临近截止提醒。"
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

      <div className="panel filter-grid">
        <label className="field">
          <span>通知类型</span>
          <select value={kind} onChange={(event) => setKind(event.target.value)}>
            {KINDS.map((item) => (
              <option key={item.value} value={item.value}>
                {item.label}
              </option>
            ))}
          </select>
        </label>
      </div>

      <ErrorNotice error={error} />

      <section className="panel">
        <div className="section-head">
          <h2>通知列表</h2>
          <span className="muted">共 {total} 条</span>
        </div>
        {loading && <LoadingLine />}
        {!loading && !error && items.length === 0 && <EmptyLine label="暂无通知" />}
        {!loading && items.length > 0 && (
          <ul className="notification-list">
            {items.map((item) => (
              <li key={item.notificationId} className="notification-card">
                <div className="notification-head">
                  <span className="badge badge-muted" title={item.kind}>
                    {notificationKindLabel(item.kind)}
                  </span>
                  <span className="muted"><LocalTime value={item.createdAt}/></span>
                </div>
                <p>{item.message || '—'}</p>
                <div className="notification-links">
                  {item.taskId && (
                    <Link
                      to={`/platform/tasks/${encodeURIComponent(item.taskId)}`}
                      className="text-link"
                    >
                      任务 {item.taskId} →
                    </Link>
                  )}
                  {item.workId && (
                    <Link
                      to={`/platform/works/${encodeURIComponent(item.workId)}`}
                      className="text-link"
                    >
                      工作项 {item.workId} →
                    </Link>
                  )}
                </div>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  )
}
