import { LocalTime } from '../ui'
import { useEffect, useState } from 'react'
import { apiRequest } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { notificationKindLabel } from '../labels'
import { EmptyLine, ErrorNotice, LoadingLine, PageHeader } from '../ui'
import {
  NOTIFICATION_READ_EVENT,
  markNotificationRead,
  markNotificationsRead,
  readNotificationIds,
} from '../notificationRead'
import { sectionForState } from '../workNext'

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
  const [unreadOnly, setUnreadOnly] = useState(false)
  const [readVersion, setReadVersion] = useState(0)
  const [workSections, setWorkSections] = useState<Record<string, string>>({})

  useEffect(() => {
    const refresh = () => setReadVersion((value) => value + 1)
    window.addEventListener(NOTIFICATION_READ_EVENT, refresh)
    return () => window.removeEventListener(NOTIFICATION_READ_EVENT, refresh)
  }, [])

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
  const allItems = view.data.items
  const readIds = readNotificationIds(actorId)
  const unreadTotal = allItems.filter((item) => !readIds.has(item.notificationId)).length
  const items = unreadOnly ? allItems.filter((item) => !readIds.has(item.notificationId)) : allItems
  const total = view.data.total
  const loading = view.loading
  const error = view.error
  void readVersion

  const workIdsKey = [...new Set(allItems.map((item) => item.workId).filter((id): id is string => !!id))].sort().join('|')
  useEffect(() => {
    if (!actorId || !workIdsKey) {
      setWorkSections({})
      return
    }
    let active = true
    const ids = workIdsKey.split('|')
    Promise.all(ids.map((id) =>
      apiRequest<{ state?: string }>(`annotation/works/${encodeURIComponent(id)}`)
        .then((data) => [id, sectionForState(data.state)] as const)
        .catch(() => [id, ''] as const),
    )).then((entries) => {
      if (active) setWorkSections(Object.fromEntries(entries))
    })
    return () => { active = false }
  }, [actorId, workIdsKey, reloadToken])

  const groups: { key: string; taskId: string | null; items: NotificationView[] }[] = []
  for (const item of items) {
    const key = item.taskId || '__none__'
    const existing = groups.find((group) => group.key === key)
    if (existing) existing.items.push(item)
    else groups.push({ key, taskId: item.taskId || null, items: [item] })
  }

  const markAllRead = () => {
    if (!actorId) return
    markNotificationsRead(actorId, allItems.map((item) => item.notificationId))
  }

  return (
    <div className="page">
      <PageHeader
        title="站内通知"
        subtitle="仅列出当前操作人收到的任务分配、阶段推进与临近截止提醒。"
        actions={
          <>
            <button
              type="button"
              className="btn btn-secondary"
              disabled={!actorId || unreadTotal === 0}
              onClick={markAllRead}
            >
              全部标为已读
            </button>
            <button
              type="button"
              className="btn btn-ghost"
              disabled={loading}
              onClick={() => setReloadToken((value) => value + 1)}
            >
              刷新
            </button>
          </>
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
        <label className="checkbox unread-filter">
          <input
            type="checkbox"
            checked={unreadOnly}
            onChange={(event) => setUnreadOnly(event.target.checked)}
          />
          <span>仅看未读（{unreadTotal} 条）</span>
        </label>
      </div>

      <ErrorNotice error={error} />

      <section className="panel">
        <div className="section-head">
          <h2>通知列表</h2>
          <span className="muted">共 {total} 条 · 未读 {unreadTotal} 条</span>
        </div>
        {loading && <LoadingLine />}
        {!loading && !error && items.length === 0 && (
          <EmptyLine label={unreadOnly && allItems.length > 0 ? '没有未读通知' : '暂无通知'} />
        )}
        {!loading && items.length > 0 && groups.map((group) => (
          <div key={group.key} className="notification-group">
            <h3 className="notification-group-title">
              {group.taskId ? `任务 ${group.taskId}` : '未关联任务'}
            </h3>
            <ul className="notification-list">
              {group.items.map((item) => {
                const unread = !readIds.has(item.notificationId)
                const section = item.workId ? workSections[item.workId] : ''
                const workTo = item.workId
                  ? `/platform/works/${encodeURIComponent(item.workId)}${section ? `/${section}` : ''}`
                  : ''
                return (
                  <li key={item.notificationId} className={unread ? 'notification-card unread' : 'notification-card'}>
                    <div className="notification-head">
                      <span className="badge badge-muted" title={item.kind}>
                        {notificationKindLabel(item.kind)}
                      </span>
                      {unread ? <span className="badge badge-warn">未读</span> : <span className="badge badge-muted">已读</span>}
                      <span className="muted"><LocalTime value={item.createdAt}/></span>
                    </div>
                    <p>{item.message || '—'}</p>
                    <div className="notification-links">
                      {item.taskId && (
                        <Link
                          to={`/platform/tasks/${encodeURIComponent(item.taskId)}`}
                          className="text-link"
                          onClick={() => markNotificationRead(actorId, item.notificationId)}
                        >
                          任务 {item.taskId} →
                        </Link>
                      )}
                      {item.workId && (
                        <Link
                          to={workTo}
                          className="text-link"
                          onClick={() => markNotificationRead(actorId, item.notificationId)}
                        >
                          前往工作项当前阶段 →
                        </Link>
                      )}
                      {unread && (
                        <button
                          type="button"
                          className="btn btn-ghost btn-sm"
                          onClick={() => markNotificationRead(actorId, item.notificationId)}
                        >
                          标为已读
                        </button>
                      )}
                    </div>
                  </li>
                )
              })}
            </ul>
          </div>
        ))}
      </section>
    </div>
  )
}
