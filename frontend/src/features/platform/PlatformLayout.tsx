import { useWorkNavigation, WorkContext } from './workNavigation'
import { DiscussionButton } from './discussion/TaskDiscussion'
import { AccountContext, showEntry, type MeView } from './access'
import { shortWorkId, workLabel } from './stages'
import { usePaperMotion } from '../relation-render/paper/usePaperMotion'
import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { ApiError, apiRequest, clearSession } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link, useRouter } from '../../router'
import { NOTIFICATION_READ_EVENT, readNotificationIds } from './notificationRead'

type Health = { status: string; components?: Record<string, string> }


const PLATFORM_NAV = [
  { to: '/platform', label: '系统首页', exact: true },
  { to: '/platform/tasks', label: '任务列表', exact: false },
  { to: '/platform/notifications', label: '站内通知', exact: true },
  { to: '/platform/audit', label: '审计日志', exact: true },
  { to: '/platform/accounts', label: '账号管理', exact: true },
  { to: '/platform/backup', label: '备份恢复', exact: true },
  { to: '/platform/input', label: '输入准备', exact: true },
]

const ROLE_LABELS: Record<string, string> = {
  TASK_CREATOR: '任务创建者',
  PROPOSITION_ANNOTATOR: '命题标注员',
  PROPOSITION_ADJUDICATOR: '命题裁定者',
  RELATION_ANNOTATOR: '关系标注员',
  RELATION_ADJUDICATOR: '关系裁定者',
  TEACHER: '教师',
  STUDENT: '学生',
}

const PERMISSION_LABELS: Record<string, string> = {
  AUDIT_READ: '审计日志读取',
  ACCOUNT_MANAGE: '账号管理',
  BACKUP_RESTORE: '备份与恢复',
}

function roleLabel(code: string): string {
  return ROLE_LABELS[code] ?? PERMISSION_LABELS[code] ?? code
}

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

function todayLabel(): string {
  const now = new Date()
  return `${now.getFullYear()} 年 ${now.getMonth() + 1} 月 ${now.getDate()} 日 · ${WEEKDAYS[now.getDay()]}`
}

const WORK_TABS = [
  { suffix: '', label: '概览' },
  { suffix: '/input', label: '切分对齐' },
  { suffix: '/proposition', label: '命题标注' },
  { suffix: '/compare', label: '比对裁定' },
  { suffix: '/relation', label: '关系标注' },
  { suffix: '/relation-adjudication', label: '关系裁定' },
  { suffix: '/graph', label: '图示' },
  { suffix: '/export', label: '导出' },
]

function ActiveLink({
  to,
  label,
  exact,
  badge,
}: {
  to: string
  label: string
  exact: boolean
  badge?: number
}) {
  const { location } = useRouter()
  const active = to === '/platform/tasks' && (location.path.startsWith('/platform/works/') || location.path === '/platform/input') ? true : exact ? location.path === to : location.path === to || location.path.startsWith(`${to}/`)
  return (
    <Link to={to} className={active ? 'nav-link active' : 'nav-link'}>
      <span>{label}</span>
      {badge ? <span className="nav-badge" aria-label={`${badge} 条未读`}>{badge > 99 ? '99+' : badge}</span> : null}
    </Link>
  )
}

function HealthFooter() {
  const [health, setHealth] = useState<Health | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let active = true
    apiRequest<Health>('health')
      .then((data) => {
        if (active) {
          setHealth(data)
        }
      })
      .catch((err: unknown) => {
        if (active) {
          setError(err instanceof Error ? err.message : String(err))
        }
      })
    return () => {
      active = false
    }
  }, [])

  const healthy = health
    ? health.status.toLowerCase() === 'ok' || health.status.toUpperCase() === 'UP'
    : false
  return (
    <footer className="health-footer">
      {error && <span className="bad" role="alert">服务暂时无法连接，请稍后重试</span>}
      {!error && !health && <span className="muted">正在检查服务状态…</span>}
      {health && (
        <span className="health-status">
          {healthy
            ? <><i className="status-dot" aria-hidden="true" />服务运行正常</>
            : <strong className="bad" role="alert">服务异常 · {health.status}</strong>}
          <details className="json-details">
            <summary>{healthy ? '技术详情' : '查看异常详情'}</summary>
            <span>
              后端 {health.status}
              {Object.entries(health.components ?? {})
                .map(([name, value]) => ` · ${name}=${value}`)
                .join('')}
            </span>
          </details>
        </span>
      )}
    </footer>
  )
}

export function PlatformLayout({ children }: { children: ReactNode }) {
  const { location, navigate, canLeave } = useRouter()
  usePaperMotion(location.path)
  const actorId = useActorId()
  const [account, setMe] = useState<MeView | null>(null)
  const me = account?.userId === actorId ? account : null
  const creator = showEntry(me, '/platform/input')
  const creatorAudit = creator && showEntry(me, '/platform/audit')
  const utilities = PLATFORM_NAV.slice(3).filter(item =>
    showEntry(me, item.to) && item.to !== '/platform/input' && !(creatorAudit && item.to === '/platform/audit')
  )
  const teaching = showEntry(me, '/teaching')
  const [accessFailure, setAccessFailure] = useState('')
  const [retry, setRetry] = useState(0)
  const [loggingOut, setLoggingOut] = useState(false)
  const [unread, setUnread] = useState(0)
  const mainRef = useRef<HTMLElement | null>(null)

  useEffect(() => {
    if (!actorId) {
      setUnread(0)
      return
    }
    let active = true
    const refresh = () => {
      const read = readNotificationIds(actorId)
      apiRequest<{ notifications?: { notificationId: string }[] }>('annotation/notifications')
        .then((data) => {
          if (!active) return
          const list = data.notifications ?? []
          setUnread(list.filter((item) => !read.has(item.notificationId)).length)
        })
        .catch(() => {
          if (active) setUnread(0)
        })
    }
    refresh()
    window.addEventListener('focus', refresh)
    window.addEventListener(NOTIFICATION_READ_EVENT, refresh)
    return () => {
      active = false
      window.removeEventListener('focus', refresh)
      window.removeEventListener(NOTIFICATION_READ_EVENT, refresh)
    }
  }, [actorId, retry])

  useEffect(() => {
    mainRef.current?.focus({ preventScroll: true })
  }, [location.path])

  useEffect(() => {
    if (!actorId) {
      setMe(null)
      return
    }
    let active = true
    let sequence = 0
    let delay = 1500
    let timer: number | undefined
    const refresh = () => {
      window.clearTimeout(timer)
      const current = ++sequence
      apiRequest<MeView>('auth/me').then(value => {
        if (!active || sequence !== current) return
        delay = 1500
        setMe(value)
        setAccessFailure('')
      }).catch((error: unknown) => {
        if (!active || sequence !== current) return
        if (error instanceof ApiError && (error.status === 0 || error.status >= 500)) {
          // Retry only the session read. Keep an open editor mounted and never replay a write.
          setAccessFailure(error.code === 'WRITE_UNAVAILABLE' ? error.message : '暂时无法连接服务器，正在自动重试。')
          timer = window.setTimeout(refresh, delay)
          delay = Math.min(delay * 2, 12000)
        } else {
          setMe(null)
          setAccessFailure('暂时无法读取账号权限，请重试。')
        }
      })
    }
    refresh()
    window.addEventListener('focus', refresh)
    window.addEventListener('online', refresh)
    return () => {
      active = false
      window.clearTimeout(timer)
      window.removeEventListener('focus', refresh)
      window.removeEventListener('online', refresh)
    }
  }, [actorId,retry])

  const workMatch = location.path.match(/^\/platform\/works\/([^/]+)/)
  let workId: string | null = null
  if (workMatch) {
    try {
      workId = decodeURIComponent(workMatch[1])
    } catch {
      workId = workMatch[1]
    }
  }

  const workNav = useWorkNavigation(workId, me, !!workId && location.path === workMatch?.[0])
  // Permission checks can add the active tab after the route transition.
  const tabs = WORK_TABS.filter(tab => workNav.visible(tab.suffix.slice(1)))
  const tabKey = tabs.map(tab => tab.suffix).join('|')
  useLayoutEffect(() => {
    const link = document.querySelector<HTMLElement>('.work-id-chip ~ .nav-link.active')
    const row = link?.parentElement
    if (link && row && row.scrollWidth > row.clientWidth)
      row.scrollLeft += link.getBoundingClientRect().left - row.getBoundingClientRect().left - 8
  },[tabKey])
  const logout = async () => {
    if (!(await canLeave())) return
    setLoggingOut(true)
    try {
      await apiRequest('auth/logout', { method: 'POST' })
    } catch {
      // 会话已失效时仍清理本地登录态
    } finally {
      clearSession()
      setLoggingOut(false)
      navigate('/login')
    }
  }

  const teachingMode = location.path === '/teaching' || location.path.startsWith('/teaching/')
  const roleSummary = me
    ? [...(me.roles ?? []), ...(me.systemPermissions ?? []).filter(permission => !creatorAudit || permission !== 'AUDIT_READ')].map(roleLabel).join(' / ')
    : ''
  const avatarChar = (me?.roles?.length ? roleLabel(me.roles[0]) : actorId || '?')
    .slice(0, 1)
    .toUpperCase()

  const crumbs: { label: string; to?: string }[] = []
  if (teachingMode) {
    crumbs.push({ label: '教学支持', to: '/teaching' })
    if (location.path.startsWith('/teaching/practice')) crumbs.push({ label: location.path.match(/\/practice\/([^/]+)/)?.[1] ? '练习作答' : '学生练习' })
  } else if (location.path.startsWith('/platform/works/') && workId) {
    crumbs.push({ label: '任务列表', to: '/platform/tasks' })
    crumbs.push({ label: workLabel(workNav.work?.assignment) || shortWorkId(workId) })
    const activeTab = [...WORK_TABS].reverse().find((tab) => tab.suffix && location.path === `/platform/works/${encodeURIComponent(workId)}${tab.suffix}`)
    if (activeTab) crumbs.push({ label: activeTab.label })
  } else {
    const match = PLATFORM_NAV
      .filter((item) => (item.exact ? location.path === item.to : location.path === item.to || location.path.startsWith(`${item.to}/`)))
      .sort((a, b) => b.to.length - a.to.length)[0]
    if (match) {
      if (match.to === '/platform/input') crumbs.push({ label: '任务列表', to: '/platform/tasks' })
      crumbs.push({
        label: match.label,
        to: location.path !== match.to && !match.exact ? match.to : undefined,
      })
      if (location.path !== match.to) crumbs.push({ label: '详情' })
    }
  }

  return (
    <div className="app-shell">
      <header className="topbar">
        <Link to="/platform" className="brand">
          <span className="brand-mark">LA</span>
          <span>
            <strong>法律论证标注与教学支持系统</strong>
            <small>结构化论证标注与教学平台</small>
          </span>
        </Link>

        <nav className="page-links" aria-label="页面导航">
          {PLATFORM_NAV.slice(0, 3).filter(item => showEntry(me, item.to)).map(item =>
            <ActiveLink key={item.to} {...item} badge={item.to === '/platform/notifications' ? unread : undefined} />
          )}
          {(teaching || teachingMode) && <ActiveLink to="/teaching" label="教学支持" exact={false} />}
        </nav>
        <details className="account-menu" onBlur={e => {
          if (!e.currentTarget.contains(e.relatedTarget)) e.currentTarget.open = false
        }} onKeyDown={e => {
          if (e.key === 'Escape') {
            e.currentTarget.open = false
            e.currentTarget.querySelector('summary')?.focus()
          }
        }}>
          <summary className="session-box">
          <span className="avatar" aria-hidden="true">{avatarChar}</span>
          <div className="session-ident">
            <span className="session-user">{actorId || '未登录'}</span>
            <span className="session-roles">{roleSummary || '已登录'}</span>
          </div>
            <span aria-hidden="true">⌄</span>
          </summary>
          <div className="account-actions">
            {creatorAudit && <Link to="/platform/audit"
              aria-current={location.path === '/platform/audit' ? 'page' : undefined}
              onClick={event => { const menu = event.currentTarget.closest('details'); if (menu) menu.open = false }}>
              <svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
                <path d="M12 21H5V3h14v8M8 8h8M8 12h4"/><circle cx="16" cy="16" r="4"/><path d="m19 19 3 3"/>
              </svg>
              审计日志
            </Link>}
            <button type="button" onClick={logout} disabled={loggingOut}>
              <svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
                <path d="M12 4H4v16h8M10 12h11m-5-5 5 5-5 5"/>
              </svg>
              {loggingOut ? '正在退出…' : '退出登录'}
            </button>
          </div>
        </details>
      </header>

      <div className="app-body">
        {(utilities.length > 0 || workId) && <aside className="sidebar">
          {utilities.length > 0 && <div className="nav-group">
            <span className="nav-title">平台支撑</span>
            {utilities.map(item => <ActiveLink key={item.to} {...item} />)}
          </div>}
          {workId && (
            <div className="nav-group">
              <span className="nav-title">当前工作项</span>
              <p className="work-id-chip" title={workId}>
                {workLabel(workNav.work?.assignment) || shortWorkId(workId)}
              </p>
              {tabs.map((tab) => {
                const to = `/platform/works/${encodeURIComponent(workId)}${tab.suffix}`
                const active = location.path === to
                return (
                  <Link key={tab.suffix} to={to} className={active ? 'nav-link active' : 'nav-link'}>
                    {tab.label}
                  </Link>
                )
              })}
            </div>
          )}

          <div className="nav-note">
            选择工作项后可按阶段切换页面。
          </div>
          {workId && workNav.work?.taskId && <DiscussionButton variant="work" key={workId}
            taskId={workNav.work.taskId} workId={workId}/>}
          <span className="sidebar-date">{todayLabel()}</span>
        </aside>}

        <div className="main-column">
          <main className="main-content" ref={mainRef} tabIndex={-1}>
            {!['/', '/platform', '/platform/', '/teaching', '/platform/notifications'].includes(location.path) && crumbs.length > 0 && (
              <nav className="breadcrumb" aria-label="面包屑导航">
                <Link to="/platform" className="breadcrumb-link">系统首页</Link>
                {crumbs.map((crumb, index) => (
                  <span key={`${crumb.label}-${index}`} className="breadcrumb-item">
                    <span className="breadcrumb-sep" aria-hidden="true">/</span>
                    {crumb.to ? (
                      <Link to={crumb.to} className="breadcrumb-link">{crumb.label}</Link>
                    ) : (
                      <span aria-current="page" className="breadcrumb-current">{crumb.label}</span>
                    )}
                  </span>
                ))}
              </nav>
            )}
            <span className="sr-only" aria-live="polite">{crumbs[crumbs.length - 1]?.label ?? '系统首页'} 页面</span>
            {accessFailure && <div role="alert" className="notice notice-error session-reconnect">
              <span>{accessFailure}</span>
              <button type="button" className="btn btn-secondary" onClick={() => setRetry(value => value + 1)}>重试</button>
            </div>}
            {(!accessFailure || me) && <AccountContext.Provider value={me}>
              <WorkContext.Provider value={workNav}>{children}</WorkContext.Provider>
            </AccountContext.Provider>}
          </main>
          {!accessFailure && <HealthFooter />}
        </div>
      </div>
    </div>
  )
}
