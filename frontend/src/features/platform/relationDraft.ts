import { apiRequest, getActorId } from '../../api/client'

export type RelationKind = 'S' | 'A' | 'J' | 'M' | 'I'
export const relationKinds: RelationKind[] = ['S', 'A', 'J', 'M', 'I']

export type SignatureNode = {
  type: RelationKind
  operands: SignatureOperand[]
}
export type SignatureOperand =
  | { kind: 'PROPOSITION'; id: string }
  | { kind: 'RELATION'; node: SignatureNode }

export type FrozenElement = {
  elementId: string
  displayNo: number
  typeCode: string
  start16: number
  end16: number
}

export type DraftOperand = {
  role: 'SOURCE' | 'TARGET' | 'MEMBER'
  kind: 'PROPOSITION' | 'RELATION'
  id: string
  ordinal?: number
}

export type DraftRelation = {
  relationId: string
  kind: RelationKind
  pRev: string
  operands: DraftOperand[]
  expression: string
  warnings?: { code: string; message: string }[]
  exceptionReason?: string | null
  confirmationReason?: string | null
  seq?: number
}

export type RelationDraft = {
  draftId: string
  workId: string
  ownerId: string
  kind: string
  operation: string
  submitted: boolean
  boundPRev: string | null
  etag: string
  revision: number
  graphRevision: number
  graphDirty: boolean
  graphRefreshedRevision: number | null
  graphReviewedRevision: number | null
  graphReviewedBy: string | null
  graphReviewedAt?: string | null
  relations: DraftRelation[]
}

export type AdjudicationWork = {
  workId: string
  state: string
  activePRev: string | null
}

export type FrozenSnapshot = {
  workId: string
  pRev: string
  status: string
  elements: FrozenElement[]
}

type DraftSummary = {
  draftId: string
  ownerId: string
  kind: string
  operation: string
  boundPRev: string | null
  submitted: boolean
}

const enc = encodeURIComponent
const kinds = new Set<string>(relationKinds)

function parseSignatureOperand(raw: string): SignatureOperand {
  if (raw.startsWith('P') && raw.length > 1) {
    return { kind: 'PROPOSITION', id: raw.slice(1) }
  }
  if (!raw.startsWith('R')) {
    throw new Error('无法解析关系签名操作数：' + raw)
  }
  const type = raw[1]
  if (!type || !kinds.has(type)) {
    throw new Error('关系签名类型非法：' + raw)
  }
  const operands: SignatureOperand[] = []
  let index = 2
  while (index < raw.length) {
    const colon = raw.indexOf(':', index)
    if (colon < 0) {
      throw new Error('关系签名嵌套长度缺失：' + raw)
    }
    const digits = raw.slice(index, colon)
    if (!/^\d+$/.test(digits)) {
      throw new Error('关系签名嵌套长度非法：' + raw)
    }
    const length = Number(digits)
    const start = colon + 1
    const end = start + length
    if (length <= 0 || end > raw.length) {
      throw new Error('关系签名嵌套内容越界：' + raw)
    }
    operands.push(parseSignatureOperand(raw.slice(start, end)))
    index = end
  }
  if (operands.length === 0) {
    throw new Error('关系签名嵌套操作数为空：' + raw)
  }
  return { kind: 'RELATION', node: { type: type as RelationKind, operands } }
}

export function parseSignature(signature: { type: string; operands: string[] }): SignatureNode {
  if (!kinds.has(signature.type) || !signature.operands.length) {
    throw new Error('关系签名不完整')
  }
  return {
    type: signature.type as RelationKind,
    operands: signature.operands.map(parseSignatureOperand),
  }
}

function operandKey(operand: SignatureOperand): string {
  return operand.kind === 'PROPOSITION'
    ? 'P' + operand.id
    : canonicalSignature(operand.node)
}

export function canonicalSignature(node: SignatureNode): string {
  const values = node.operands.map(operandKey)
  if (node.type === 'J' || node.type === 'I') {
    values.sort()
  }
  return 'R' + node.type + values.map((value) => value.length + ':' + value).join('')
}

export function draftSignatureMap(relations: DraftRelation[]): Map<string, string> {
  const byId = new Map(relations.map((relation) => [relation.relationId, relation]))
  const memo = new Map<string, string>()
  const active = new Set<string>()
  function signatureOf(relationId: string): string {
    const cached = memo.get(relationId)
    if (cached) return cached
    if (active.has(relationId)) throw new Error('关系草稿存在循环引用')
    const relation = byId.get(relationId)
    if (!relation) throw new Error('关系草稿存在悬空引用：' + relationId)
    active.add(relationId)
    const ordered = [...relation.operands].sort((a, b) => (a.ordinal ?? 0) - (b.ordinal ?? 0))
    const values = ordered.map((operand) => operand.kind === 'RELATION'
      ? signatureOf(operand.id)
      : 'P' + operand.id)
    if (relation.kind === 'J' || relation.kind === 'I') {
      values.sort()
    }
    const signature = 'R' + relation.kind
      + values.map((value) => value.length + ':' + value).join('')
    active.delete(relationId)
    memo.set(relationId, signature)
    return signature
  }
  for (const relation of relations) signatureOf(relation.relationId)
  return memo
}

export async function loadAdjudicationWork(workId: string): Promise<AdjudicationWork> {
  const work = await apiRequest<AdjudicationWork>('annotation/works/' + enc(workId))
  if (work.workId !== workId) throw new Error('工作项归属不一致')
  return work
}

export async function loadFrozenSnapshot(workId: string, pRev: string): Promise<FrozenSnapshot> {
  const frozen = await apiRequest<FrozenSnapshot>(
    'annotation/works/' + enc(workId) + '/frozen-propositions?rev=' + enc(pRev),
  )
  if (frozen.workId !== workId || frozen.pRev !== pRev || frozen.status !== 'ACTIVE'
    || !Array.isArray(frozen.elements)) {
    throw new Error('冻结命题快照与当前工作项不一致')
  }
  return frozen
}

export async function loadOwnAdjudicationDraft(
  workId: string,
  actorId: string,
  pRev: string,
): Promise<RelationDraft | null> {
  const list = await apiRequest<{
    actorId: string
    workId: string
    drafts: DraftSummary[]
  }>('annotation/works/' + enc(workId) + '/drafts')
  if (list.actorId !== actorId || list.workId !== workId || !Array.isArray(list.drafts)) {
    throw new Error('草稿列表归属不一致')
  }
  const own = list.drafts.filter((draft) => draft.ownerId === actorId
    && draft.kind === 'RELATION'
    && draft.operation === 'ADJUDICATE_RELATION'
    && draft.boundPRev === pRev
    && draft.submitted === false)
  if (own.length > 1) {
    throw new Error('发现多份未提交的权威关系草稿，无法确定当前权威关系集')
  }
  if (own.length === 0) {
    return null
  }
  return readRelationDraft(workId, own[0].draftId)
}

export async function readRelationDraft(workId: string, draftId: string): Promise<RelationDraft> {
  const draft = await apiRequest<RelationDraft>(
    'annotation/works/' + enc(workId) + '/drafts/' + enc(draftId),
  )
  if (draft.draftId !== draftId || draft.workId !== workId || draft.kind !== 'RELATION'
    || draft.operation !== 'ADJUDICATE_RELATION' || !Array.isArray(draft.relations)) {
    throw new Error('权威关系草稿归属或操作不符')
  }
  return draft
}

export async function openAdjudicationDraft(workId: string): Promise<string> {
  const opened = await apiRequest<{ draftId: string }>(
    'annotation/works/' + enc(workId) + '/drafts',
    { method: 'POST', autoIdempotency: true, body: { kind: 'RELATION', operation: 'ADJUDICATE_RELATION' } },
  )
  if (!opened.draftId) throw new Error('未返回权威关系草稿标识')
  return opened.draftId
}

export async function deleteDraftRelation(
  workId: string,
  draft: RelationDraft,
  relationId: string,
): Promise<void> {
  if (getActorId() !== draft.ownerId) throw new Error('登录主体已改变，草稿未修改')
  await apiRequest(
    'annotation/works/' + enc(workId) + '/drafts/' + enc(draft.draftId)
      + '/relations/' + enc(relationId),
    { method: 'DELETE', ifMatch: draft.etag, autoIdempotency: true },
  )
}

export async function addSignatureToDraft(input: {
  workId: string
  actorId: string
  pRev: string
  draft: RelationDraft
  root: SignatureNode
  reason?: string
}): Promise<{ draft: RelationDraft; added: number }> {
  let draft = input.draft
  const known = new Map<string, string>()
  for (const [relationId, signature] of draftSignatureMap(draft.relations)) {
    known.set(signature, relationId)
  }
  const reason = input.reason?.trim() ?? ''
  const base = 'annotation/works/' + enc(input.workId) + '/drafts/' + enc(draft.draftId)
  let added = 0

  async function ensure(node: SignatureNode): Promise<string> {
    const signature = canonicalSignature(node)
    const existing = known.get(signature)
    if (existing) return existing
    const group = node.type === 'J' || node.type === 'I'
    const operands: DraftOperand[] = []
    for (let index = 0; index < node.operands.length; index++) {
      const operand = node.operands[index]
      const role = group ? 'MEMBER' : index === 0 ? 'SOURCE' : 'TARGET'
      if (operand.kind === 'PROPOSITION') {
        operands.push({ role, kind: 'PROPOSITION', id: operand.id })
      } else {
        const childId = await ensure(operand.node)
        operands.push({ role, kind: 'RELATION', id: childId })
      }
    }
    if (getActorId() !== input.actorId) throw new Error('登录主体已改变，草稿未写入')
    const body: Record<string, unknown> = {
      pRev: input.pRev,
      kind: node.type,
      operands,
    }
    if (reason) {
      if (node.type === 'S' || node.type === 'A') body.exceptionReason = reason
      body.confirmationReason = reason
    }
    const response = await apiRequest<Partial<RelationDraft> & {
      relationId: string
      etag: string
      graphRevision: number
      graphDirty: boolean
      draftRevision?: number
    }>(base + '/relations', {
      method: 'POST',
      ifMatch: draft.etag,
      autoIdempotency: true,
      body,
    })
    if (!response.relationId || !response.etag) {
      throw new Error('新增关系回执不完整')
    }
    draft = {
      ...draft,
      etag: response.etag,
      revision: response.draftRevision ?? response.revision ?? draft.revision,
      graphRevision: response.graphRevision ?? draft.graphRevision,
      graphDirty: response.graphDirty ?? draft.graphDirty,
      graphRefreshedRevision: null,
      graphReviewedRevision: null,
      graphReviewedBy: null,
      graphReviewedAt: null,
    }
    known.set(signature, response.relationId)
    added++
    return response.relationId
  }

  await ensure(input.root)
  return { draft, added }
}

export async function addDraftRelation(input: {
  workId: string
  actorId: string
  pRev: string
  draft: RelationDraft
  kind: RelationKind
  operands: Array<{ kind: 'PROPOSITION' | 'RELATION'; id: string }>
  reason?: string
}): Promise<{ draft: RelationDraft; relationId: string }> {
  if (getActorId() !== input.actorId) throw new Error('登录主体已改变，草稿未写入')
  const group = input.kind === 'J' || input.kind === 'I'
  const operands: DraftOperand[] = input.operands.map((operand, index) => ({
    role: group ? 'MEMBER' : index === 0 ? 'SOURCE' : 'TARGET',
    kind: operand.kind,
    id: operand.id,
  }))
  const reason = input.reason?.trim() ?? ''
  const body: Record<string, unknown> = {
    pRev: input.pRev,
    kind: input.kind,
    operands,
  }
  if (reason) {
    if (input.kind === 'S' || input.kind === 'A') body.exceptionReason = reason
    body.confirmationReason = reason
  }
  const response = await apiRequest<Partial<RelationDraft> & {
    relationId: string
    etag: string
    graphRevision: number
    graphDirty: boolean
    draftRevision?: number
  }>('annotation/works/' + enc(input.workId) + '/drafts/' + enc(input.draft.draftId) + '/relations', {
    method: 'POST',
    ifMatch: input.draft.etag,
    autoIdempotency: true,
    body,
  })
  if (!response.relationId || !response.etag) {
    throw new Error('新增关系回执不完整')
  }
  return {
    relationId: response.relationId,
    draft: {
      ...input.draft,
      etag: response.etag,
      revision: response.draftRevision ?? response.revision ?? input.draft.revision,
      graphRevision: response.graphRevision ?? input.draft.graphRevision,
      graphDirty: response.graphDirty ?? input.draft.graphDirty,
      graphRefreshedRevision: null,
      graphReviewedRevision: null,
      graphReviewedBy: null,
      graphReviewedAt: null,
    },
  }
}

export async function refreshDraftPreview(
  workId: string,
  draft: RelationDraft,
): Promise<{ draft: RelationDraft; layout: unknown }> {
  if (getActorId() !== draft.ownerId) throw new Error('登录主体已改变，草稿未修改')
  const response = await apiRequest<Partial<RelationDraft> & {
    etag: string
    graphRevision: number
    graphDirty: boolean
    graphReviewedRevision: number | null
    graphReviewedBy: string | null
    layout?: unknown
    draftRevision?: number
  }>('annotation/works/' + enc(workId) + '/drafts/' + enc(draft.draftId) + '/graph-refresh', {
    method: 'POST',
    ifMatch: draft.etag,
    autoIdempotency: true,
    body: { graphRevision: draft.graphRevision },
  })
  if (!response.etag) throw new Error('刷新图示回执缺少版本标识')
  return {
    draft: {
      ...draft,
      etag: response.etag,
      revision: response.draftRevision ?? response.revision ?? draft.revision,
      graphRevision: response.graphRevision ?? draft.graphRevision,
      graphDirty: response.graphDirty ?? false,
      graphRefreshedRevision: response.graphRevision ?? draft.graphRevision,
      graphReviewedRevision: response.graphReviewedRevision ?? null,
      graphReviewedBy: response.graphReviewedBy ?? null,
      graphReviewedAt: null,
    },
    layout: response.layout,
  }
}

export async function reviewDraftPreview(
  workId: string,
  draft: RelationDraft,
): Promise<RelationDraft> {
  if (getActorId() !== draft.ownerId) throw new Error('登录主体已改变，草稿未修改')
  const response = await apiRequest<Partial<RelationDraft> & {
    etag: string
    graphRevision: number
    graphDirty: boolean
    graphReviewedRevision: number | null
    graphReviewedBy: string | null
    draftRevision?: number
  }>('annotation/works/' + enc(workId) + '/drafts/' + enc(draft.draftId) + '/graph-review', {
    method: 'POST',
    ifMatch: draft.etag,
    autoIdempotency: true,
    body: { graphRevision: draft.graphRevision, reviewed: true },
  })
  if (!response.etag) throw new Error('图示核查回执缺少版本标识')
  return {
    ...draft,
    etag: response.etag,
    revision: response.draftRevision ?? response.revision ?? draft.revision,
    graphRevision: response.graphRevision ?? draft.graphRevision,
    graphDirty: response.graphDirty ?? false,
    graphReviewedRevision: response.graphReviewedRevision ?? draft.graphRevision,
    graphReviewedBy: response.graphReviewedBy ?? getActorId(),
    graphReviewedAt: new Date().toISOString(),
  }
}
