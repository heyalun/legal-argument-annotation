import { apiRequest, getActorId } from '../../../api/client.ts'
import { readFrozenPropositions, readReasoningContext, verifyPropositionQuotes } from '../graph/graphModel.ts'
import { locked, type Draft, type Scope } from './model.ts'

type Work = { dRev: string; gRev: string; workId: string; taskId: string; state: string; activePRev: string }
type Assignment = Work & { currentAssignments: { relation: { annotatorIds: string[] } } }
type Frozen = {
  workId: string; pRev: string; status: string
  elements: { elementId: string; displayNo: number; typeCode: string; start16: number; end16: number }[]
}
type List = { actorId: string; workId: string; drafts: Draft[] }
type Style = { category: string; shape: string; dashed: boolean }
export type Layout = {
  preview: boolean
  cycle?: { nodeIds: string[]; linkIds: string[] } | null
  nodes: { id: string; label: string; visible: boolean; style: Style
    x: number; y: number; width: number; height: number }[]
  edges: { id: string; from: string; to: string; relationNodeId?: string; arrow: boolean; style: Style }[]
  fold: { folded: boolean }
}
export type Revision = {
  etag: string; graphRevision: number; graphDirty: boolean
  graphRefreshedRevision: number | null; graphReviewedRevision: number | null; graphReviewedBy: string | null
}
type Receipt = Omit<Draft, 'relations'> & Revision
type Preview = Receipt & { preview: boolean; layout: Layout; renderInput: { meta: Frozen & { preview: boolean } } }
const enc = encodeURIComponent

function base({ actor, workId }: Pick<Scope, 'actor' | 'workId'>) {
  if (!actor || actor !== getActorId() || !workId) throw Error('主体或工作项已变化')
  return 'annotation/works/' + enc(workId)
}

export async function discover(actor: string, workId: string): Promise<Scope> {
  const url = base({actor, workId})
  const w = await apiRequest<Work>(url)
  if (w.workId !== workId || !w.activePRev) throw Error('当前工作项没有活跃冻结命题')
  base({actor, workId})
  const task = await apiRequest<{ taskId: string; works: Assignment[] }>('annotation/tasks/' + enc(w.taskId))
  const assigned = task.works.find(x => x.workId === workId && x.taskId === w.taskId)
  if (task.taskId !== w.taskId || !assigned?.currentAssignments.relation.annotatorIds.includes(actor))
    throw Error('未分配当前工作项的关系标注权限')
  base({actor, workId})
  const [list, f] = await Promise.all([
    apiRequest<List>(url + '/drafts'),
    apiRequest<Frozen>(url + '/frozen-propositions?rev=' + enc(w.activePRev))
  ])
  base({actor, workId})
  if (list.actorId !== actor || list.workId !== workId || f.workId !== workId ||
      f.pRev !== w.activePRev || f.status !== 'ACTIVE') throw Error('草稿列表或冻结版本不符')
  const own = list.drafts.filter(d => d.ownerId === actor && d.workId === workId &&
    d.kind === 'RELATION' && d.operation === 'ANNOTATE_RELATION' && d.boundPRev === f.pRev)
  const draft = own.find(d => !d.submitted) ?? own[0]
  if (assigned.state !== w.state || (!draft && w.state !== 'PENDING_RELATION_ANNOTATION'))
    throw Error('工作项阶段已变化，当前不可开通草稿')
  const quotes = new Map<string, string>()
  try {
    const frozen = readFrozenPropositions(f, { workId, pRev: w.activePRev, gRev: w.gRev, dRev: w.dRev })
    const context = readReasoningContext(await apiRequest<unknown>(url + '/reasoning-context'), frozen)
    for (const check of await verifyPropositionQuotes(frozen, context)) {
      if (check.verified && check.quote) quotes.set(check.elementId, check.quote)
    }
  } catch {
    // 引文不可读或版本不符时，保留冻结快照的原文坐标。
  }
  base({actor, workId})
  return { actor, workId, activePRev: f.pRev, state: w.state, canAnnotate: true, draftId: draft?.draftId,
    frozen: { workId, pRev: f.pRev, status: f.status, points: f.elements.map(p => ({
      id: p.elementId, seq: p.displayNo, type: p.typeCode,
      text: (quotes.has(p.elementId) ? quotes.get(p.elementId) + '　' : '') + '原文区间 [' + p.start16 + ', ' + p.end16 + ')'
    })) } }
}

export async function openDraft(s: Scope) {
  if (s.draftId || !s.canAnnotate || s.state !== 'PENDING_RELATION_ANNOTATION' ||
      !s.activePRev || s.frozen?.pRev !== s.activePRev || s.frozen.workId !== s.workId ||
      s.frozen.status !== 'ACTIVE') throw Error('当前不可开通')
  await apiRequest(base(s) + '/drafts', { method: 'POST', autoIdempotency: true, body: { kind: 'RELATION', operation: 'ANNOTATE_RELATION' } })
}

export async function advance(s: Scope, d: Draft & Revision, step: 'refresh' | 'review' | 'submit', empty = false) {
  const block = locked(s,d)
  const { graphRevision, draftId } = d
  if (block || !Number.isSafeInteger(graphRevision) || graphRevision < 0) throw Error(block || '缺少图版本')
  if (step !== 'refresh' && (d.graphDirty !== false || d.graphRefreshedRevision !== graphRevision))
    throw Error('请刷新预览')
  const options = { method: 'POST', ifMatch: d.etag, autoIdempotency: true } as const
  const url = base(s)
  if (step === 'submit') {
    if (d.graphReviewedRevision !== graphRevision || d.graphReviewedBy !== s.actor) throw Error('请核查当前图示')
    if (!d.relations.length && !empty) throw Error('请明确确认无关系')
    // 只使用核查回执对应的 ETag，不在提交前重新获取草稿。
    await apiRequest(url + '/submissions', { ...options,
      body: { draftId, graphRevision, ...(!d.relations.length && { noRelationConfirmed: true }) } })
    return
  }
  const review = step === 'review'
  const r = await apiRequest<Receipt>(url + '/drafts/' + enc(draftId) + '/graph-' + step,
    { ...options, body: { graphRevision, ...(review && { reviewed: true }) } })
  if (r.ownerId !== s.actor || r.workId !== s.workId || r.draftId !== draftId ||
      r.kind !== d.kind || r.operation !== d.operation || r.boundPRev !== s.activePRev ||
      r.submitted !== false || !r.etag || r.etag === d.etag || r.graphRevision !== graphRevision ||
      r.graphDirty !== false || r.graphRefreshedRevision !== graphRevision ||
      (review && (r.graphReviewedRevision !== graphRevision || r.graphReviewedBy !== s.actor)))
    throw Error('回执版本不符，请重新读取')
  const next = { ...d, ...r, relations: d.relations }
  if (review) return { draft: next }
  const { preview, layout, renderInput } = r as Preview
  if (!preview || !layout?.preview || !renderInput?.meta?.preview || renderInput.meta.pRev !== s.activePRev ||
      renderInput.meta.workId !== s.workId || r.graphReviewedRevision !== null)
    throw Error('预览来源不符')
  return { draft: next, layout }
}
