import { ApiError, apiRequest } from '../../../api/client.ts'

export const topicLabels = {
  NOTICE: '任务公告', FEEDBACK: '事务反馈', CUT: '切分对齐',
  PROPOSITION: '命题裁定', RELATION: '关系裁定', REVIEW: '定稿复盘',
}
export type Kind = keyof typeof topicLabels
export type FreeKind = Exclude<Kind, 'NOTICE' | 'FEEDBACK'>
export type Span = { start16: number; end16: number }
export type Quote = Span & { dRev: string; text: string }
export type Source = { workId: string; dRev: string; text: string; units: Span[] }
export type Message = { id: string; author: string; role: string; text: string; at: string }
export type Topic = {
  id: string
  kind: Kind
  workId: string | null
  title: string
  first: Message
  quote: Quote | null
  replies: Message[]
  resolution: Message | null
  acceptedReplyId: string | null
}
export type TopicView = {
  topic: Topic
  etag: string
  status: 'OPEN' | 'RESOLVED' | 'CLOSED' | 'NOTICE'
  canReply: boolean
  canResolve: boolean
}
export type DocumentScope = {
  workId: string
  docId: string | null
  dRev: string
  title: string | null
  caseNo: string | null
  state: string
  etag: string
  canStart: FreeKind | null
  canFeedback: boolean
}
export type Board = {
  taskId: string
  name: string
  etag: string
  archived: boolean
  canAnnounce: boolean
  works: DocumentScope[]
  topics: TopicView[]
}

export const feedbackTypes = {
  DOCUMENT: '文书内容显示异常', ASSIGNMENT: '需要核对任务分配', ACCESS: '操作权限异常',
}
export const statusLabels = { OPEN: '待解决', RESOLVED: '已解决', CLOSED: '已结束', NOTICE: '公告' }
export const taskPath = (id: string) => 'annotation/tasks/' + encodeURIComponent(id)
export const boardPath = (id: string) => taskPath(id) + '/discussions'
export const loadSource = (id: string, workId: string) =>
  apiRequest<Source>(taskPath(id) + '/discussion-source/' + encodeURIComponent(workId))
export const docLabel = (w: DocumentScope) => w.title || w.caseNo || w.docId || w.workId

export function errorText(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 404) return '当前内容不可见，可能已调整分配或文书版本。'
    if (error.status === 412) return '讨论或工作项已更新，请刷新后再提交。'
    if (error.status === 401) return '登录已过期，请重新登录。'
    return error.message
  }
  return '暂时无法连接讨论区，请稍后重试。'
}

export function matchesQuote(source: Source, quote: Quote) {
  return source.dRev === quote.dRev && quote.start16 >= 0 && quote.end16 <= source.text.length
    && quote.start16 < quote.end16 && source.text.slice(quote.start16, quote.end16) === quote.text
}

// The server measures UTF-16 relative to the reasoning text. Never search by excerpt or normalize spaces.
export function selectedSpan(root: HTMLElement, selection: Selection | null): Span | null {
  if (!selection || selection.isCollapsed || selection.rangeCount !== 1) return null
  const range = selection.getRangeAt(0)
  if (!root.contains(range.startContainer) || !root.contains(range.endContainer)) return null
  const before = range.cloneRange()
  before.selectNodeContents(root)
  before.setEnd(range.startContainer, range.startOffset)
  const start16 = before.toString().length
  return { start16, end16: start16 + range.toString().length }
}

// If no shared cut exists, punctuation only supplies selection shortcuts. Keep gaps and newlines intact.
export function sourceSpans({ text, units }: Source): Span[] {
  const spans: Span[] = []
  let start16 = 0
  function push(end16: number) {
    if (end16 > start16 && end16 <= text.length) {
      spans.push({ start16, end16 })
      start16 = end16
    }
  }
  if (units.length) {
    for (const unit of units) {
      push(unit.start16)
      push(unit.end16)
    }
  } else {
    for (const m of text.matchAll(/[。！？；\n]+/g)) push(m.index! + m[0].length)
  }
  push(text.length)
  return spans
}

export function timeLabel(at: string) {
  const date = new Date(at)
  return date.toLocaleString('zh-CN', { year: date.getFullYear() === new Date().getFullYear() ? undefined : 'numeric',
    month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false })
}
