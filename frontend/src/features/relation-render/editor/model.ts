export const names = { S: '支持', A: '反对', J: '组合', M: '匹配', I: '同一' }
export type Kind = keyof typeof names
export type Point = { id: string; seq: number; type: string; text: string }
export type Scope = {
  actor: string; workId: string; draftId?: string; activePRev?: string
  state: string; canAnnotate: boolean
  frozen?: { workId: string; pRev: string; status: string; points: readonly Point[] }
}
type Operand = { role: 'SOURCE' | 'TARGET' | 'MEMBER'; kind: 'PROPOSITION' | 'RELATION'; id: string }
export type Input = {
  pRev: string; kind: Kind; operands: Operand[]
  exceptionReason?: string; confirmationReason?: string
}
export type Row = Input & { relationId: string; expression: string; seq: number }
export type Draft = {
  ownerId: string; workId: string; draftId: string; etag: string; kind: string
  operation: string; submitted: boolean; boundPRev: string | null; relations: Row[]
}
export type Source = {
  read: (s: Scope) => Promise<Draft>
  add: (s: Scope, draft: Draft, body: Input) => Promise<void>
  remove?: (s: Scope, draft: Draft, id: string) => Promise<void>
}

export function matches(s: Scope, d: Draft) {
  return !!s.actor && !!s.workId && !!s.draftId && d.ownerId === s.actor &&
    d.workId === s.workId && d.draftId === s.draftId && d.kind === 'RELATION' &&
    d.operation === 'ANNOTATE_RELATION' &&
    (d.boundPRev === s.activePRev || (d.boundPRev === null && !d.relations.length)) &&
    d.relations.every(r => r.pRev === s.activePRev)
}

export function locked(s: Scope, d: Draft) {
  if (!matches(s,d) || !d.etag) return '草稿归属、版本或修订标识不符'
  if (d.submitted !== false) return '草稿已提交或状态未知'
  if (!s.canAnnotate) return '没有关系标注权限'
  if (s.state !== 'PENDING_RELATION_ANNOTATION') return '当前阶段只读'
  if (!s.frozen) return '尚未加载冻结命题，暂不可录入'
  if (!s.activePRev || s.frozen.status !== 'ACTIVE' || s.frozen.pRev !== s.activePRev ||
      s.frozen.workId !== s.workId) return '缺少同工作项的有效冻结版本'
  return ''
}

export function eligible(p: Point, k: Kind, target: boolean) {
  if (!/^(SF|GF|SM|SM-C|GM-[LIUMO])$/.test(p.type)) return false
  return k !== 'M' || p.type.startsWith(target ? 'G' : 'S')
}

export function dependencies(rows: Row[], id: string) {
  const ids = new Set([id])
  let size
  do {
    size = ids.size
    for (const r of rows) {
      if (r.operands.some(o => o.kind === 'RELATION' && ids.has(o.id))) ids.add(r.relationId)
    }
  } while (size !== ids.size)
  return rows.filter(r => r.relationId !== id && ids.has(r.relationId))
}

export function prepare(s: Scope, d: Draft, kind: Kind, ids: string[], exception: string, confirm: string) {
  const block = locked(s,d)
  if (block) throw Error(block)
  const group = kind === 'J' || kind === 'I'
  if (ids.length < 2 || (!group && ids.length !== 2) || new Set(ids).size !== ids.length)
    throw Error('请选择至少两个不同的端点')
  const points = ids.map((id,i) => {
    const p = s.frozen!.points.find(x => x.id === id)
    if (!p || !eligible(p,kind,i === 1)) throw Error('请检查端点类型与方向')
    return p
  })
  if (group) points.sort((a,b) => a.seq - b.seq)
  const operands: Operand[] = points.map(({id},i) => ({
    id, kind: 'PROPOSITION', role: group ? 'MEMBER' : i ? 'TARGET' : 'SOURCE'
  }))
  const same = d.relations.filter(r => r.operands.length === operands.length &&
    r.operands.every((o,i) => o.kind === 'PROPOSITION' && o.id === operands[i].id))
  if (same.some(r => r.kind === kind)) throw Error('草稿已有相同关系')
  const body: Input = { kind, operands, pRev: s.activePRev! }
  if ((kind === 'S' || kind === 'A') && same.some(r => r.kind === (kind === 'S' ? 'A' : 'S'))) {
    if (!exception.trim()) throw Error('同向支持与反对冲突，请择一或填写例外理由')
    body.exceptionReason = exception.trim()
  }
  const [a,b] = points.map(p => p.type.split('-')[0])
  if ((kind === 'A' && a !== b) || (kind === 'S' && a === 'SM' && b.startsWith('G'))) {
    if (!confirm.trim()) throw Error('跨类型反对或不典型支持，请填写确认理由')
    body.confirmationReason = confirm.trim()
  }
  return body
}
