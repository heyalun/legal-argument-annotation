import type { ReactNode } from 'react'
import { matchRoute, Redirect, RouterProvider, useRouter } from './router'
import { useSessionToken } from './api/useActor'
import { PlatformLayout } from './features/platform/PlatformLayout'
import { AccountsPage } from './features/platform/pages/AccountsPage'
import { AuditPage } from './features/platform/pages/AuditPage'
import { BackupPage } from './features/platform/pages/BackupPage'
import { DashboardPage } from './features/platform/pages/DashboardPage'
import { InputPrepPage } from './features/input'
import { LoginPage } from './features/platform/pages/LoginPage'
import { NotFoundPage } from './features/platform/pages/NotFoundPage'
import { NotificationsPage } from './features/platform/pages/NotificationsPage'
import { TaskDetailPage } from './features/platform/pages/TaskDetailPage'
import { TasksPage } from './features/platform/pages/TasksPage'
import { TeachingPage } from './features/platform/pages/TeachingPage'
import { WorkDetailPage } from './features/platform/pages/WorkDetailPage'
import { WorkSectionPage } from './features/platform/pages/WorkSectionPage'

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
      <AppRoutes />
    </PlatformLayout>
  )
}

export default function App() {
  return (
    <RouterProvider>
      <AppShell />
    </RouterProvider>
  )
}
