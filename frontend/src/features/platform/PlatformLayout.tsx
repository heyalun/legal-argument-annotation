import { useWorkNavigation, WorkContext } from './workNavigation'
import { AccountContext, hasRole, showEntry, type MeView } from './access'
import { usePaperMotion } from '../relation-render/paper/usePaperMotion'
import { useEffect, useLayoutEffect, useState, type ReactNode } from 'react'
import { apiRequest, clearSession } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link, useRouter } from '../../router'

type Health = { status: string; components?: Record<string, string> }


const PLATFORM_NAV = [
  { to: '/platform', label: '平台总览', exact: true },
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
}: {
  to: string
  label: string
  exact: boolean
}) {
  const { location } = useRouter()
  const active = exact ? location.path === to : location.path === to || location.path.startsWith(`${to}/`)
  return (
    <Link to={to} className={active ? 'nav-link active' : 'nav-link'}>
      {label}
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
    ? health.status.toLowerCase() === 'ok' || health.status.toUpperCase() === 'up'
    : false
  return (
    <footer className="health-footer">
      {error && <span className="bad">服务暂时无法连接，请稍后重试</span>}
      {!error && !health && <span className="muted">正在检查服务状态…</span>}
      {health && (
        <span>
          {healthy ? '服务运行正常' : `服务状态：${health.status}`}
          <details className="json-details" style={{ display: 'inline-block', marginLeft: 8 }}>
            <summary>技术详情</summary>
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
  const teaching = showEntry(me, '/teaching')
  const tasks = showEntry(me, '/platform/tasks')
  const [accessFailed, setAccessFailed] = useState(false)
  const [retry, setRetry] = useState(0)
  const [loggingOut, setLoggingOut] = useState(false)

  useEffect(() => {
    if (!actorId) {
      setMe(null)
      return
    }
    let active = true
    let sequence = 0
    const refresh = () => {
      const current = ++sequence
      apiRequest<MeView>('auth/me').then(value => {
        if (active && sequence === current) { setMe(value); setAccessFailed(false) }
      }).catch(() => {
        if (active && sequence === current) { setMe(null); setAccessFailed(true) }
      })
    }
    refresh()
    window.addEventListener('focus', refresh)
    return () => {
      active = false
      window.removeEventListener('focus', refresh)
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
    if (!canLeave()) return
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
    ? [...(me.roles ?? []), ...(me.systemPermissions ?? [])].map(roleLabel).join(' / ')
    : ''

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

        <nav className="mode-switch" aria-label="模式切换">
          <Link to="/platform" className={teachingMode ? 'mode-tab' : 'mode-tab active'}>
            标注模式
          </Link>
          {(teaching || teachingMode) && <Link to="/teaching" className={teachingMode ? 'mode-tab active' : 'mode-tab'}>
            教学支持
          </Link>}
        </nav>

        <div className="session-box">
          <div className="session-ident">
            <span className="session-user">当前用户：{actorId || '未登录'}</span>
            <span className="session-roles">{roleSummary || '已登录'}</span>
          </div>
          <button
            type="button"
            className="btn btn-secondary"
            onClick={logout}
            disabled={loggingOut}
          >
            {loggingOut ? '正在退出…' : '退出登录'}
          </button>
        </div>
      </header>

      <div className="app-body">
        <aside className="sidebar">
          <div className="nav-group">
            <span className="nav-title">平台支撑</span>
            {PLATFORM_NAV.filter(item => showEntry(me, item.to)).map((item) => (
              <ActiveLink key={item.to} {...item} />
            ))}
          </div>

          {tasks && <div className="nav-group">
            <Link to="/platform/tasks" className="nav-link nav-link-accent">
              {hasRole(me, 'TASK_CREATOR') ? '建任务 / 打开工作项' : '打开工作项'}
            </Link>
          </div>}

          {workId && (
            <div className="nav-group">
              <span className="nav-title">当前工作项</span>
              <p className="work-id-chip" title={workId}>
                {workId}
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
        </aside>

        <div className="main-column">
          <main className="main-content">
            {accessFailed && <div role="alert" className="notice notice-error">
              暂时无法读取账号权限，部分入口已隐藏。
              <button type="button" className="btn btn-secondary" onClick={()=>setRetry(value=>value+1)}>重试</button>
            </div>}
            <AccountContext.Provider value={me}>
              <WorkContext.Provider value={workNav}>{children}</WorkContext.Provider>
            </AccountContext.Provider>
          </main>
          <HealthFooter />
        </div>
      </div>
    </div>
  )
}
