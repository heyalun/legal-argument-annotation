const PREFIX = 'la.notificationsRead:'
export const NOTIFICATION_READ_EVENT = 'la:notifications-read'

function storageKey(actorId: string): string {
  return `${PREFIX}${encodeURIComponent(actorId)}`
}

function notify(): void {
  try {
    if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function') {
      window.dispatchEvent(new Event(NOTIFICATION_READ_EVENT))
    }
  } catch {
    // 测试或受限环境缺少事件构造器时忽略
  }
}

export function readNotificationIds(actorId: string): Set<string> {
  const actor = actorId.trim()
  if (!actor) return new Set()
  try {
    const raw = window.localStorage.getItem(storageKey(actor))
    if (!raw) return new Set()
    const parsed = JSON.parse(raw) as unknown
    if (!Array.isArray(parsed)) return new Set()
    return new Set(parsed.filter((item): item is string => typeof item === 'string'))
  } catch {
    return new Set()
  }
}

export function markNotificationRead(actorId: string, id: string): void {
  if (!actorId.trim() || !id) return
  const ids = readNotificationIds(actorId)
  if (ids.has(id)) return
  ids.add(id)
  try {
    window.localStorage.setItem(storageKey(actorId), JSON.stringify([...ids]))
  } catch {
    return
  }
  notify()
}

export function markNotificationsRead(actorId: string, idsToMark: string[]): void {
  if (!actorId.trim() || idsToMark.length === 0) return
  const ids = readNotificationIds(actorId)
  let changed = false
  for (const id of idsToMark) {
    if (id && !ids.has(id)) {
      ids.add(id)
      changed = true
    }
  }
  if (!changed) return
  try {
    window.localStorage.setItem(storageKey(actorId), JSON.stringify([...ids]))
  } catch {
    return
  }
  notify()
}

export function unreadCount(actorId: string, notifications: { notificationId: string }[]): number {
  const read = readNotificationIds(actorId)
  return notifications.filter((item) => !read.has(item.notificationId)).length
}
