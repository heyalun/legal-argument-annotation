import { getActorId } from '../../api/client.ts'

export type RecentTask = {
  taskId: string
  name: string
  openedAt: string
}

// 旧版全局键无 actor 归属，只清除不读取，避免跨主体泄漏历史任务名/ID。
const LEGACY_RECENT_TASKS_KEY = 'la.recentTasks'
const RECENT_TASKS_KEY_PREFIX = 'la.recentTasks:'
const MAX_RECENT_TASKS = 12

function storageKey(actorId: string): string {
  return `${RECENT_TASKS_KEY_PREFIX}${encodeURIComponent(actorId)}`
}

function clearLegacyRecentTasks(): void {
  try {
    window.localStorage.removeItem(LEGACY_RECENT_TASKS_KEY)
  } catch {
    // 本地存储不可用或测试桩未实现 removeItem 时忽略
  }
}

export function listRecentTasks(visibleTaskIds?: ReadonlySet<string>): RecentTask[] {
  clearLegacyRecentTasks()
  const actorId = getActorId().trim()
  if (!actorId) {
    return []
  }
  try {
    const raw = window.localStorage.getItem(storageKey(actorId))
    if (!raw) {
      return []
    }
    const parsed = JSON.parse(raw) as unknown
    if (!Array.isArray(parsed)) {
      return []
    }
    const items = parsed.filter(
      (item): item is RecentTask =>
        !!item &&
        typeof item === 'object' &&
        typeof (item as RecentTask).taskId === 'string' &&
        typeof (item as RecentTask).name === 'string',
    )
    if (!visibleTaskIds) {
      return items
    }
    return items.filter((item) => visibleTaskIds.has(item.taskId))
  } catch {
    return []
  }
}

export function rememberTask(taskId: string, name?: string): void {
  const actorId = getActorId().trim()
  if (!actorId || !taskId) {
    return
  }
  const current = listRecentTasks().filter((item) => item.taskId !== taskId)
  current.unshift({
    taskId,
    name: name?.trim() || taskId,
    openedAt: new Date().toISOString(),
  })
  try {
    window.localStorage.setItem(
      storageKey(actorId),
      JSON.stringify(current.slice(0, MAX_RECENT_TASKS)),
    )
  } catch {
    // 本地存储不可用时忽略记录
  }
}
