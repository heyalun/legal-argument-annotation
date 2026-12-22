export type RecentTask = {
  taskId: string
  name: string
  openedAt: string
}

const RECENT_TASKS_KEY = 'la.recentTasks'
const MAX_RECENT_TASKS = 12

export function listRecentTasks(): RecentTask[] {
  try {
    const raw = window.localStorage.getItem(RECENT_TASKS_KEY)
    if (!raw) {
      return []
    }
    const parsed = JSON.parse(raw) as unknown
    if (!Array.isArray(parsed)) {
      return []
    }
    return parsed.filter(
      (item): item is RecentTask =>
        !!item &&
        typeof item === 'object' &&
        typeof (item as RecentTask).taskId === 'string' &&
        typeof (item as RecentTask).name === 'string',
    )
  } catch {
    return []
  }
}

export function rememberTask(taskId: string, name?: string): void {
  if (!taskId) {
    return
  }
  const current = listRecentTasks().filter((item) => item.taskId !== taskId)
  current.unshift({
    taskId,
    name: name?.trim() || taskId,
    openedAt: new Date().toISOString(),
  })
  try {
    window.localStorage.setItem(RECENT_TASKS_KEY, JSON.stringify(current.slice(0, MAX_RECENT_TASKS)))
  } catch {
    // 本地存储不可用时忽略记录
  }
}
