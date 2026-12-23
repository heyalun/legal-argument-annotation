import { apiRequest } from '../../api/client'
import type { Element } from './model'

export type Work = {
  workId: string; docId: string; dRev: string; gRev: string; state: string; stateName?: string
  activePRev?: string | null
}
export type DraftSummary = {
  draftId: string; workId: string; ownerId: string; kind: string; operation: string
  submitted: boolean; revision: number; etag: string
}
export type Frozen = { workId: string; docId: string; dRev: string; gRev: string; cRev: string
  pRev: string; status: string; coordinateBasis: string; elements: Element[] }
export type WorkView = { work: Work; drafts: DraftSummary[]; frozen: Frozen | null }

export async function loadWorkView(workId: string, actorId: string, isCurrent: () => boolean): Promise<WorkView | null> {
  const root = 'annotation/works/' + encodeURIComponent(workId)
  const work = await apiRequest<Work>(root)
  if (!isCurrent()) return null
  if (work.workId !== workId) throw new Error('工作项身份不一致')
  if (work.activePRev) {
    const frozen = await apiRequest<Frozen>(root + '/frozen-propositions?rev=' + encodeURIComponent(work.activePRev))
    if (!isCurrent()) return null
    if (frozen.workId !== workId || frozen.docId !== work.docId || frozen.dRev !== work.dRev
      || frozen.gRev !== work.gRev || frozen.pRev !== work.activePRev || frozen.status !== 'ACTIVE'
      || frozen.coordinateBasis !== 'REASONING_LOCAL') throw new Error('冻结快照与当前工作项基准不一致')
    return { work, drafts: [], frozen }
  }
  const result = await apiRequest<{ workId: string; actorId: string; drafts: DraftSummary[] }>(root + '/drafts')
  if (!isCurrent()) return null
  if (result.workId !== workId || result.actorId !== actorId) throw new Error('草稿列表身份不一致')
  return { work, drafts: result.drafts.filter((draft) => draft.kind === 'PROPOSITION'
    && draft.workId === workId && draft.ownerId === actorId), frozen: null }
}
