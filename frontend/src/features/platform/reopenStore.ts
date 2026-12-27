export type ReopenStatus = 'SUBMITTED' | 'APPROVED' | 'EXECUTED'

export type ReopenRecord = {
  requestId: string
  workId: string
  reason?: string
  impact?: string
  status: ReopenStatus
  createdBy: string
  createdAt: string
  updatedAt?: string
}

export const REOPEN_STATUS_LABELS: Record<ReopenStatus, string> = {
  SUBMITTED: '待审批',
  APPROVED: '已审批，待执行',
  EXECUTED: '已执行回退',
}

const PREFIX = 'la.reopenRequests:'
const MAX_RECORDS = 20

function storageKey(workId: string): string {
  return `${PREFIX}${encodeURIComponent(workId)}`
}

export function listReopenRequests(workId: string): ReopenRecord[] {
  if (!workId) return []
  try {
    const raw = window.localStorage.getItem(storageKey(workId))
    if (!raw) return []
    const parsed = JSON.parse(raw) as unknown
    if (!Array.isArray(parsed)) return []
    return parsed.filter(
      (item): item is ReopenRecord =>
        !!item &&
        typeof item === 'object' &&
        typeof (item as ReopenRecord).requestId === 'string' &&
        typeof (item as ReopenRecord).status === 'string',
    )
  } catch {
    return []
  }
}

function write(workId: string, records: ReopenRecord[]): void {
  try {
    window.localStorage.setItem(storageKey(workId), JSON.stringify(records.slice(0, MAX_RECORDS)))
  } catch {
    // 本地存储不可用时仅保留当前页面状态
  }
}

export function rememberReopenRequest(record: ReopenRecord): ReopenRecord[] {
  const records = listReopenRequests(record.workId).filter(
    (item) => item.requestId !== record.requestId,
  )
  records.unshift(record)
  write(record.workId, records)
  return records
}

export function updateReopenStatus(
  workId: string,
  requestId: string,
  status: ReopenStatus,
  updatedAt = new Date().toISOString(),
): ReopenRecord[] {
  const records = listReopenRequests(workId).map((item) =>
    item.requestId === requestId ? { ...item, status, updatedAt } : item,
  )
  write(workId, records)
  return records
}
