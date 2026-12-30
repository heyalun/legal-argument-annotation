import { apiRequest, getActorId, newIdempotencyKey } from '../../api/client'
import { availableLabels, renumber, serializeDraft, validInterval, type Element } from './model'
import { validateContext, type DraftSummary, type ReasoningContext } from './workView'

export type PropositionOperation = 'ANNOTATE_PROPOSITION' | 'ADJUDICATE_PROPOSITION'
export type DraftDetail = DraftSummary & { content: string }
export type DraftContent = { elements: Element[]; reason: string; guideClauses: string[] }
type Guard = () => boolean

export function availableEditOperations(source: ReasoningContext): PropositionOperation[] {
  if (source.archived) return []
  const operations: PropositionOperation[] = []
  if (source.state === 'PENDING_PROPOSITION_ADJUDICATION' && source.permissions.adjudicateProposition) {
    operations.push('ADJUDICATE_PROPOSITION')
  }
  if ((source.state === 'PENDING_ELEMENT_ANNOTATION' || source.state === 'PENDING_PROPOSITION_ADJUDICATION')
    && source.permissions.annotateProposition) {
    operations.push('ANNOTATE_PROPOSITION')
  }
  return operations
}

export function editOperation(source: ReasoningContext): PropositionOperation | null {
  return availableEditOperations(source)[0] ?? null
}

function current(actor: string, guard: Guard) {
  if (getActorId() !== actor || !guard()) throw new Error('登录主体或工作项已改变，请重新读取')
}

function root(source: ReasoningContext) {
  return 'annotation/works/' + encodeURIComponent(source.workId)
}

async function assertCurrentContext(source: ReasoningContext, actor: string, operation: PropositionOperation, guard: Guard) {
  current(actor, guard)
  if (!availableEditOperations(source).includes(operation)) throw new Error('当前阶段没有对应命题写权限')
  const latest = await apiRequest<ReasoningContext>(root(source) + '/reasoning-context')
  current(actor, guard)
  validateContext(source, latest)
  if (!availableEditOperations(latest).includes(operation) || latest.cRev !== source.cRev
    || latest.reasoningText !== source.reasoningText
    || JSON.stringify(latest.cutUnits) !== JSON.stringify(source.cutUnits)
    || JSON.stringify([...latest.enabledLabelCodes].sort()) !== JSON.stringify([...source.enabledLabelCodes].sort())) {
    throw new Error('命题绑定、阶段或权限已改变，请刷新工作项')
  }
}

function validateDraft(source: ReasoningContext, actor: string, operation: PropositionOperation,
  draft: DraftSummary, id?: string) {
  if (draft.workId !== source.workId || draft.ownerId !== actor || draft.kind !== 'PROPOSITION'
    || draft.operation !== operation || !draft.draftId || (id && draft.draftId !== id)
    || typeof draft.etag !== 'string' || !draft.etag || !Number.isInteger(draft.revision) || draft.submitted !== false) {
    throw new Error('返回的命题草稿身份、用途或可写状态不一致')
  }
}

export async function openDraft(source: ReasoningContext, actor: string, operation: PropositionOperation,
  key: string, guard: Guard): Promise<DraftDetail> {
  await assertCurrentContext(source, actor, operation, guard)
  current(actor, guard)
  const opened = await apiRequest<DraftSummary>(root(source) + '/drafts', {
    method: 'POST', idempotencyKey: key, body: { kind: 'PROPOSITION', operation },
  })
  current(actor, guard)
  validateDraft(source, actor, operation, opened)
  return resumeDraft(source, actor, operation, opened.draftId, guard)
}

// Entering a work item must never create or revise the user's draft.
export async function resumeDraft(source: ReasoningContext, actor: string, operation: PropositionOperation,
  draftId: string, guard: Guard): Promise<DraftDetail> {
  current(actor, guard)
  if (!draftId || !availableEditOperations(source).includes(operation)) throw new Error('无法继续当前命题草稿，请刷新工作项')
  const detail = await apiRequest<DraftDetail>(root(source) + '/drafts/' + encodeURIComponent(draftId))
  current(actor, guard)
  validateDraft(source, actor, operation, detail, draftId)
  return detail
}

export function initialElements(source: Pick<ReasoningContext, 'cutUnits'>): Element[] {
  return renumber(source.cutUnits.map(unit => ({
    elementId: 'p_' + newIdempotencyKey(), displayNo: 0, start16: unit.start16, end16: unit.end16,
    typeCode: '', flags: ['UNLABELED_PENDING'],
  })))
}

export async function readContent(source: ReasoningContext, content: string): Promise<DraftContent> {
  if (!content) return { elements: [], reason: '', guideClauses: [] }
  const value = JSON.parse(content) as { elements?: unknown; reason?: unknown; guideClauses?: unknown }
  if (!value || typeof value !== 'object' || !Array.isArray(value.elements)) throw new Error('原草稿缺少结构化命题要素，请联系平台确认历史草稿迁移')
  const elements = value.elements as Element[]
  const ids = new Set<string>()
  const labels = new Set(availableLabels(source).map(label => label.code))
  for (const element of elements) {
    if (!element || typeof element.elementId !== 'string' || !element.elementId || ids.has(element.elementId)
      || typeof element.typeCode !== 'string' || (element.typeCode && !labels.has(element.typeCode))
      || !validInterval(source.reasoningText, element)
      || (element.flags !== undefined && (!Array.isArray(element.flags) || !element.flags.every(flag => typeof flag === 'string')))
      || (element.reason !== undefined && typeof element.reason !== 'string')) {
      throw new Error('已保存草稿的要素标识、标签或原文区间无效')
    }
    ids.add(element.elementId)
  }
  const ordered = renumber(elements)
  const computed = (await serializeDraft(source, ordered)).elements
  for (const [index, element] of ordered.entries()) {
    if (element.quoteHash && element.quoteHash !== computed[index].quoteHash) {
      throw new Error('草稿引文哈希与当前裁判理由不一致，请核对绑定版本')
    }
  }
  if (value.reason !== undefined && typeof value.reason !== 'string') throw new Error('草稿裁定理由字段无效')
  if (value.guideClauses !== undefined && (!Array.isArray(value.guideClauses) || !value.guideClauses.every(x => typeof x === 'string'))) {
    throw new Error('草稿指南依据字段无效')
  }
  return { elements: ordered, reason: value.reason ?? '', guideClauses: (value.guideClauses ?? []) as string[] }
}

export async function createSaveBody(source: ReasoningContext, operation: PropositionOperation, content: DraftContent) {
  const { elements } = await serializeDraft(source, content.elements)
  const reason = content.reason.trim()
  const guideClauses = content.guideClauses.map(clause => clause.trim()).filter(Boolean)
  if (operation === 'ADJUDICATE_PROPOSITION' && (reason || guideClauses.length)) {
    if (!reason || !guideClauses.length) throw new Error('裁定理由和指南依据需要同时填写')
    return { elements, reason, guideClauses }
  }
  return { elements }
}

export type SaveBody = Awaited<ReturnType<typeof createSaveBody>>

export async function saveDraft(source: ReasoningContext, actor: string, operation: PropositionOperation,
  draft: DraftDetail, body: SaveBody, key: string, guard: Guard): Promise<DraftDetail> {
  validateDraft(source, actor, operation, draft)
  await assertCurrentContext(source, actor, operation, guard)
  current(actor, guard)
  const response = await apiRequest<{ draftId: string; revision: number; etag: string }>(
    root(source) + '/drafts/' + encodeURIComponent(draft.draftId), {
      method: 'PUT', ifMatch: draft.etag, idempotencyKey: key, body,
    })
  current(actor, guard)
  if (response.draftId !== draft.draftId || response.revision !== draft.revision + 1
    || typeof response.etag !== 'string' || !response.etag || response.etag === draft.etag) {
    throw new Error('保存回执草稿或修订不一致，请重新读取')
  }
  return { ...draft, ...response, content: JSON.stringify(body) }
}

export async function submitDraft(source: ReasoningContext, actor: string, draft: DraftDetail,
  confirmed: boolean, key: string, guard: Guard) {
  if (!confirmed) throw new Error('请先人工确认个人草稿提交')
  validateDraft(source, actor, 'ANNOTATE_PROPOSITION', draft)
  await assertCurrentContext(source, actor, 'ANNOTATE_PROPOSITION', guard)
  current(actor, guard)
  // The server must check the same saved revision confirmed by the annotator.
  const result = await apiRequest<{ draftId: string; workId: string; submissionId: string; state: string }>(
    root(source) + '/submissions', {
      method: 'POST', ifMatch: draft.etag, idempotencyKey: key, body: { draftId: draft.draftId },
    })
  current(actor, guard)
  if (result.workId !== source.workId || result.draftId !== draft.draftId || !result.submissionId) {
    throw new Error('提交回执与当前工作项草稿不一致，请刷新确认')
  }
  return result
}
