import { useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { apiRequest, setActorId } from '../../api/client'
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
  { to: '/platform/input', label: '输入准备（乙）', exact: true },
]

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

  return (
    <footer className="health-footer">
      {error && <span className="bad">后端未连通：{error}</span>}
      {!error && !health && <span className="muted">正在探测后端健康检查…</span>}
      {health && (
        <span>
          后端 {health.status} ·{' '}
          {Object.entries(health.components ?? {})
            .map(([name, value]) => `${name}=${value}`)
            .join(' · ') || '无组件信息'}
        </span>
      )}
    </footer>
  )
}

export function PlatformLayout({ children }: { children: ReactNode }) {
  const { location } = useRouter()
  const actorId = useActorId()
  const [draftActor, setDraftActor] = useState(actorId)

  useEffect(() => {
    setDraftActor(actorId)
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

  const applyActor = (event: FormEvent) => {
    event.preventDefault()
    setActorId(draftActor)
  }

  const teachingMode = location.path === '/teaching' || location.path.startsWith('/teaching/')

  return (
    <div className="app-shell">
      <header className="topbar">
        <Link to="/platform" className="brand">
          <span className="brand-mark">LA</span>
          <span>
            <strong>法律论证标注与教学支持系统</strong>
            <small>前端页面骨架 · 平台端路由</small>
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

        <form className="actor-switcher" onSubmit={applyActor}>
          <label htmlFor="actor-id">操作人（X-Actor-Id）</label>
          <div className="actor-inputs">
            <input
              id="actor-id"
              value={draftActor}
              onChange={(event) => setDraftActor(event.target.value)}
              placeholder="输入已注册主体 ID"
              autoComplete="off"
            />
            <button type="submit" className="btn btn-secondary">
              应用
            </button>
          </div>
          <span className={actorId ? 'actor-state ok' : 'actor-state warn'}>
            {actorId ? `当前：${actorId}` : '未设置操作人，写请求将返回 401'}
          </span>
        </form>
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
              教学支持（占位）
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
            入口按域划分：平台负责任务、通知、审计与骨架；各域页面在
            <code>frontend/src/features/&lt;域&gt;/</code> 下实现。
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
