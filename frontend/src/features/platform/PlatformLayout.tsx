import { useEffect, useState, type ReactNode } from 'react'
import { apiRequest, clearSession } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link, useRouter } from '../../router'

type Health = { status: string; components?: Record<string, string> }
type MeView = { userId: string; roles?: string[]; systemPermissions?: string[] }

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
  const { location, navigate } = useRouter()
  const actorId = useActorId()
  const [me, setMe] = useState<MeView | null>(null)
  const [loggingOut, setLoggingOut] = useState(false)

  useEffect(() => {
    if (!actorId) {
      setMe(null)
      return
    }
    let active = true
    apiRequest<MeView>('auth/me')
      .then((value) => {
        if (active) {
          setMe(value)
        }
      })
      .catch(() => {
        if (active) {
          setMe(null)
        }
      })
    return () => {
      active = false
    }
  }, [actorId])

  const workMatch = location.path.match(/^\/platform\/works\/([^/]+)/)
  let workId: string | null = null
  if (workMatch) {
    try {
      workId = decodeURIComponent(workMatch[1])
    } catch {
      workId = workMatch[1]
    }
  }

  const logout = async () => {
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
          <Link to="/teaching" className={teachingMode ? 'mode-tab active' : 'mode-tab'}>
            教学支持
          </Link>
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
            {PLATFORM_NAV.map((item) => (
              <ActiveLink key={item.to} {...item} />
            ))}
          </div>

          <div className="nav-group">
            <span className="nav-title">流程入口</span>
            <Link
              to="/platform/tasks"
              className="nav-link nav-link-accent"
            >
              建任务 / 打开工作项
            </Link>
            <Link
              to="/teaching"
              className={teachingMode ? 'nav-link active' : 'nav-link'}
            >
              教学支持
            </Link>
          </div>

          {workId && (
            <div className="nav-group">
              <span className="nav-title">当前工作项</span>
              <p className="work-id-chip" title={workId}>
                {workId}
              </p>
              {WORK_TABS.map((tab) => {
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
            可从左侧菜单进入平台功能，并在工作项内按阶段完成标注。
          </div>
        </aside>

        <div className="main-column">
          <main className="main-content">{children}</main>
          <HealthFooter />
        </div>
      </div>
    </div>
  )
}
