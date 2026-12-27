import { Component, lazy, Suspense, type ReactNode } from 'react'
import { LoadingLine } from './features/platform/ui'
import { matchRoute, Redirect, RouterProvider, useRouter } from './router'
import { useSessionToken } from './api/useActor'
import { PlatformLayout } from './features/platform/PlatformLayout'
import { ConfirmHost } from './features/platform/confirm'
import { DashboardPage } from './features/platform/pages/DashboardPage'
import { LoginPage } from './features/platform/pages/LoginPage'
import { NotFoundPage } from './features/platform/pages/NotFoundPage'

const AccountsPage = lazy(() => import('./features/platform/pages/AccountsPage').then(m => ({ default: m.AccountsPage })))
const AuditPage = lazy(() => import('./features/platform/pages/AuditPage').then(m => ({ default: m.AuditPage })))
const BackupPage = lazy(() => import('./features/platform/pages/BackupPage').then(m => ({ default: m.BackupPage })))
const InputPrepPage = lazy(() => import('./features/input/InputPrepPage').then(m => ({ default: m.InputPrepPage })))
const NotificationsPage = lazy(() => import('./features/platform/pages/NotificationsPage').then(m => ({ default: m.NotificationsPage })))
const TaskDetailPage = lazy(() => import('./features/platform/pages/TaskDetailPage').then(m => ({ default: m.TaskDetailPage })))
const TasksPage = lazy(() => import('./features/platform/pages/TasksPage').then(m => ({ default: m.TasksPage })))
const TeachingPage = lazy(() => import('./features/platform/pages/TeachingPage').then(m => ({ default: m.TeachingPage })))
const WorkDetailPage = lazy(() => import('./features/platform/pages/WorkDetailPage').then(m => ({ default: m.WorkDetailPage })))
const WorkSectionPage = lazy(() => import('./features/platform/pages/WorkSectionPage').then(m => ({ default: m.WorkSectionPage })))

class PageBoundary extends Component<{children: ReactNode}> {
  state = { failed: false }
  static getDerivedStateFromError() { return { failed: true } }
  render() {
    if (!this.state.failed) return this.props.children
    return <section className="panel" role="alert">
      <h2>页面加载失败</h2>
      <p>请检查网络连接后重新加载。刷新可能丢失未保存的内容。</p>
      <button className="btn btn-secondary" onClick={() => window.location.reload()}>重新加载</button>
    </section>
  }
}

type RouteDef = {
  pattern: string
  render: (params: Record<string, string>) => ReactNode
}

const ROUTES: RouteDef[] = [
  { pattern: '/', render: () => <Redirect to="/platform" /> },
  { pattern: '/platform', render: () => <DashboardPage /> },
  { pattern: '/platform/tasks', render: () => <TasksPage /> },
  {
    pattern: '/platform/tasks/:taskId',
    render: (params) => <TaskDetailPage taskId={params.taskId} />,
  },
  {
    pattern: '/platform/works/:workId',
    render: (params) => <WorkDetailPage workId={params.workId} />,
  },
  {
    pattern: '/platform/works/:workId/:section',
    render: (params) => <WorkSectionPage workId={params.workId} section={params.section} />,
  },
  { pattern: '/platform/notifications', render: () => <NotificationsPage /> },
  { pattern: '/platform/audit', render: () => <AuditPage /> },
  { pattern: '/platform/accounts', render: () => <AccountsPage /> },
  { pattern: '/platform/backup', render: () => <BackupPage /> },
  { pattern: '/platform/input', render: () => <InputPrepPage /> },
  { pattern: '/teaching', render: () => <TeachingPage /> },
  { pattern: '/teaching/*', render: () => <TeachingPage /> },
]

function AppRoutes() {
  const { location } = useRouter()
  for (const route of ROUTES) {
    const params = matchRoute(route.pattern, location.path)
    if (params) {
      return <>{route.render(params)}</>
    }
  }
  return <NotFoundPage />
}

function AppShell() {
  const { location } = useRouter()
  const token = useSessionToken()

  if (location.path === '/login') {
    return token ? <Redirect to="/platform" /> : <LoginPage />
  }
  if (!token) {
    return <Redirect to="/login" />
  }
  return (
    <PlatformLayout>
      <PageBoundary key={location.path}>
        <Suspense fallback={<LoadingLine label="正在打开页面…" />}>
          <AppRoutes />
        </Suspense>
      </PageBoundary>
    </PlatformLayout>
  )
}

export default function App() {
  return (
    <>
      <RouterProvider>
        <AppShell />
      </RouterProvider>
      <ConfirmHost />
    </>
  )
}
