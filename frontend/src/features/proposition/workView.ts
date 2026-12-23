import { apiRequest, ApiError } from '../../api/client'
import { validInterval, verifyFrozenQuotes, type AnnotationSource, type Element } from './model'

export type Work = {
  workId: string; taskId: string; docId: string; dRev: string; gRev: string; state: string; stateName?: string
  activePRev?: string | null
}
export type DraftSummary = {
  draftId: string; workId: string; ownerId: string; kind: string; operation: string
  submitted: boolean; revision: number; etag: string
}
export type Frozen = { workId: string; docId: string; dRev: string; gRev: string; cRev: string
  pRev: string; status: string; coordinateBasis: string; elements: Element[] }
export type ReasoningContext = AnnotationSource & {
  taskId: string; state: string; archived: boolean
  permissions: {
    annotateProposition: boolean; adjudicateProposition: boolean
    annotateRelation: boolean; adjudicateRelation: boolean
  }
}
export type WorkView = { work: Work; source: ReasoningContext | null; drafts: DraftSummary[]; frozen: Frozen | null }

export function validateContext(work: Work, source: ReasoningContext): void {
  if (source.workId !== work.workId || source.taskId !== work.taskId || source.docId !== work.docId
    || source.dRev !== work.dRev || source.gRev !== work.gRev || source.state !== work.state
    || source.coordinateBasis !== 'REASONING_LOCAL' || typeof source.cRev !== 'string' || !source.cRev.trim()) {
    throw new Error('理由原文与当前工作项基准不一致，请刷新后重试')
  }
  if (typeof source.reasoningText !== 'string' || !source.reasoningText.length
    || !Array.isArray(source.cutUnits) || !Array.isArray(source.enabledLabelCodes)
    || !source.enabledLabelCodes.every(code => typeof code === 'string')
    || typeof source.archived !== 'boolean' || !source.permissions
    || typeof source.permissions.annotateProposition !== 'boolean'
    || typeof source.permissions.adjudicateProposition !== 'boolean'
    || typeof source.permissions.annotateRelation !== 'boolean'
    || typeof source.permissions.adjudicateRelation !== 'boolean') {
    throw new Error('理由绑定上下文字段不完整')
  }
  let cursor = 0
  for (const [index, unit] of source.cutUnits.entries()) {
    if (unit.unitId !== 'cu_' + (index + 1) || unit.start16 !== cursor
      || !validInterval(source.reasoningText, unit)) {
      throw new Error('统一切割单元的顺序或原文区间不一致')
    }
    cursor = unit.end16
  }
  if (cursor !== source.reasoningText.length) throw new Error('统一切割单元未覆盖完整裁判理由')
}

export async function loadWorkView(workId: string, actorId: string, isCurrent: () => boolean): Promise<WorkView | null> {
  const root = 'annotation/works/' + encodeURIComponent(workId)
  const work = await apiRequest<Work>(root)
  if (!isCurrent()) return null
  if (work.workId !== workId) throw new Error('工作项身份不一致')
  let source: ReasoningContext | null = null
  try {
    source = await apiRequest<ReasoningContext>(root + '/reasoning-context')
    if (!isCurrent()) return null
    validateContext(work, source)
  } catch (error) {
    if (!isCurrent()) return null
    // An unbound work item may still display the current user's own draft list.
    if (!(error instanceof ApiError && error.status === 409 && error.code === 'STAGE_CLOSED' && !work.activePRev)) {
      throw error
    }
  }
  if (work.activePRev) {
    const frozen = await apiRequest<Frozen>(root + '/frozen-propositions?rev=' + encodeURIComponent(work.activePRev))
    if (!isCurrent()) return null
    if (frozen.workId !== workId || frozen.docId !== work.docId || frozen.dRev !== work.dRev
      || frozen.gRev !== work.gRev || frozen.pRev !== work.activePRev || frozen.status !== 'ACTIVE'
      || !source || frozen.cRev !== source.cRev
      || frozen.coordinateBasis !== 'REASONING_LOCAL') throw new Error('冻结快照与当前工作项基准不一致')
    await verifyFrozenQuotes(source, frozen.elements)
    if (!isCurrent()) return null
    return { work, source, drafts: [], frozen }
  }
  const result = await apiRequest<{ workId: string; actorId: string; drafts: DraftSummary[] }>(root + '/drafts')
  if (!isCurrent()) return null
  if (result.workId !== workId || result.actorId !== actorId) throw new Error('草稿列表身份不一致')
  return { work, source, drafts: result.drafts.filter((draft) => draft.kind === 'PROPOSITION'
    && draft.workId === workId && draft.ownerId === actorId), frozen: null }
}
