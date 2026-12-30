import { SuccessNotice } from '../ActionFeedback'
import { useActionTarget } from '../ActionFeedback'
import { LocalTime } from '../ui'
import { useEffect, useState } from 'react'
import { apiRequest } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { notificationKindLabel } from '../labels'
import { ErrorNotice, LoadingLine, PageHeader } from '../ui'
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

const SECTION_LABELS: Record<string, string> = {
  input: '切分对齐',
  proposition: '命题标注',
  compare: '比对裁定',
  relation: '关系标注',
  'relation-adjudication': '关系裁定',
  graph: '图示',
  export: '导出',
}

export function NotificationsPage() {
  const actorId = useActorId()
  const actionTarget = useActionTarget()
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
  const [taskNames, setTaskNames] = useState<Record<string, string>>({})
  const [actionMessage, setActionMessage] = useState<string | null>(null)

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
  const unreadItems = allItems.filter((item) => !readIds.has(item.notificationId))
  const unreadTotal = unreadItems.length
  const items = unreadOnly ? unreadItems : allItems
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

  const taskIdsKey = [...new Set(allItems.map((item) => item.taskId).filter((id): id is string => !!id))].sort().join('|')
  useEffect(() => {
    if (!actorId || !taskIdsKey) {
      setTaskNames({})
      return
    }
    let active = true
    apiRequest<{ tasks?: { taskId: string; name?: string }[] }>('annotation/tasks')
      .then((data) => {
        if (!active) return
        const next: Record<string, string> = {}
        for (const task of data.tasks ?? []) {
          if (task.taskId && task.name) next[task.taskId] = task.name
        }
        setTaskNames(next)
      })
      .catch(() => {
        if (active) setTaskNames({})
      })
    return () => { active = false }
  }, [actorId, taskIdsKey, reloadToken])

  const groups: { key: string; taskId: string | null; items: NotificationView[] }[] = []
  for (const item of items) {
    const key = item.taskId || '__none__'
    const existing = groups.find((group) => group.key === key)
    if (existing) existing.items.push(item)
    else groups.push({ key, taskId: item.taskId || null, items: [item] })
  }

  const refresh = () => {
    setActionMessage(null)
    setReloadToken((value) => value + 1)
  }

  const markAllRead = () => {
    if (!actorId || unreadItems.length === 0) return
    markNotificationsRead(actorId, unreadItems.map((item) => item.notificationId))
    setActionMessage(
      kind
        ? `已将当前类型下的 ${unreadItems.length} 条未读通知标为已读。`
        : `已将 ${unreadItems.length} 条未读通知标为已读。`,
    )
  }

  const emptyState = (() => {
    if (unreadOnly && allItems.length > 0) {
      return {
        title: '没有未读通知',
        hint: `当前列表中的 ${allItems.length} 条通知均已读。`,
        action: (
          <button type="button" className="btn btn-secondary" onClick={() => setUnreadOnly(false)}>
            查看全部通知
          </button>
        ),
      }
    }
    if (kind) {
      return {
        title: '该类型暂无通知',
        hint: '当前通知类型下没有记录，可切换为全部类型查看。',
        action: (
          <button type="button" className="btn btn-secondary" onClick={() => setKind('')}>
            查看全部类型
          </button>
        ),
      }
    }
    return {
      title: '暂无通知',
      hint: '收到任务分配、阶段推进或临近截止提醒时会显示在这里。',
      action: <Link to="/platform" className="btn btn-secondary" data-back>返回系统首页</Link>,
    }
  })()

  return (
    <div className="page glass-notices">
      <PageHeader
        title="站内通知"
        subtitle="任务分配、阶段推进与临近截止提醒。"
        actions={
          <>
            <button
              type="button"
              className="btn btn-secondary"
              disabled={!actorId || unreadTotal === 0}
              onClickCapture={actionTarget.capture} onClick={markAllRead}
            >
              {kind ? '当前类型标为已读' : '全部标为已读'}
            </button>
            <button
              type="button"
              className="btn btn-ghost"
              disabled={loading}
              onClickCapture={actionTarget.capture} onClick={refresh}
            >
              {loading ? '刷新中…' : '刷新'}
            </button>
          </>
        }
      />

      <SuccessNotice target={actionTarget}>{actionMessage}</SuccessNotice>

      <section className="panel">
        <h2 className="sr-only">通知列表</h2>
        <div className="filter-grid">
          <label className="field">
            <span className="sr-only">通知类型</span>
            <select
              value={kind}
              disabled={loading}
              onChange={(event) => {
                setKind(event.target.value)
                setActionMessage(null)
              }}
            >
              {KINDS.map((item) => (
                <option key={item.value} value={item.value}>
                  {item.label}
                </option>
              ))}
            </select>
          </label>
          <div className="notice-tabs">
            <button type="button" aria-pressed={!unreadOnly} onClick={() => setUnreadOnly(false)}>全部通知</button>
            <button type="button" aria-pressed={unreadOnly} onClick={() => setUnreadOnly(true)}>未读 ({unreadTotal})</button>
          </div>
          <p className="muted unread-filter" role="status" aria-live="polite" style={{ margin: 0 }}>
            共 {total} 条 · 未读 {unreadTotal} 条
          </p>
        </div>

        {loading && <LoadingLine label="正在加载通知…" />}

        {!loading && !!error && (
          <>
            <ErrorNotice target={actionTarget} error={error} />
            <div className="form-actions">
              <button type="button" className="btn btn-secondary" onClickCapture={actionTarget.capture} onClick={refresh}>
                重新加载
              </button>
            </div>
          </>
        )}

        {!loading && !error && items.length === 0 && (
          <div className="empty-next-step">
            <div>
              <p><strong>{emptyState.title}</strong></p>
              <p className="muted" style={{ marginTop: 4 }}>{emptyState.hint}</p>
            </div>
            {emptyState.action}
          </div>
        )}

        {!loading && !error && groups.map((group) => {
          const taskName = group.taskId ? taskNames[group.taskId] : ''
          return (
            <div key={group.key} className="notification-group">
              <h3 className="notification-group-title">
                {group.taskId ? taskName || `任务 ${group.taskId}` : '未关联任务'}
                {group.items.length > 1 ? <span className="muted">（{group.items.length} 条）</span> : null}
              </h3>
              <ul className="notification-list">
                {group.items.map((item) => {
                  const unread = !readIds.has(item.notificationId)
                  const section = item.workId ? workSections[item.workId] : ''
                  const workTo = item.workId
                    ? `/platform/works/${encodeURIComponent(item.workId)}${section ? `/${section}` : ''}`
                    : ''
                  const sectionLabel = section ? SECTION_LABELS[section] : ''
                  return (
                    <li key={item.notificationId} className={unread ? 'notification-card unread' : 'notification-card'}>
                      <span aria-hidden="true" className={'gem ' + (item.kind === 'DEADLINE_APPROACHING' ? 'clock' : item.kind === 'STAGE_ADVANCED' ? 'chart' : 'book green')} />
                      <div className="notification-head">
                        <div className="badge-row">
                          <span className="badge badge-muted" title={item.kind}>
                            {notificationKindLabel(item.kind)}
                          </span>
                          {unread
                            ? <span className="badge badge-warn">未读</span>
                            : <span className="badge badge-read">已读</span>}
                        </div>
                        <span className="muted"><LocalTime value={item.createdAt} /></span>
                      </div>
                      <p>{item.message || '—'}</p>
                      <div className="notification-links">
                        {item.workId && (
                          <Link
                            to={workTo}
                            className="text-link"
                            onClick={() => markNotificationRead(actorId, item.notificationId)}
                          >
                            {sectionLabel ? `前往${sectionLabel} →` : '查看工作项 →'}
                          </Link>
                        )}
                        {item.taskId && (
                          <Link
                            to={`/platform/tasks/${encodeURIComponent(item.taskId)}`}
                            className="text-link"
                            title={`任务 ${item.taskId}`}
                            onClick={() => markNotificationRead(actorId, item.notificationId)}
                          >
                            {taskName ? '查看任务 →' : `任务 ${item.taskId} →`}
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
          )
        })}
      </section>
    </div>
  )
}
