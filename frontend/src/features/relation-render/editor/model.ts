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
export type Row = Input & { warnings?: {code:string; message:string}[]; relationId: string; expression: string; seq: number }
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


export type Endpoint = Pick<Operand,'kind'|'id'>
export const keyOf = (o: Endpoint) => JSON.stringify([o.kind,o.id])

// 同一组的旧成员仅限制新增的直接引用，历史树按保存的 ID 展开。
export function choices(
  points: readonly Point[],
  rows: readonly Pick<Row, 'relationId' | 'seq' | 'kind' | 'operands' | 'expression'>[],
  kind: Kind,
  target: boolean,
) {
  const byId = new Map(points.map(p => [p.id,p]))
  const old = new Set<string>()
  if (kind !== 'I') for (const r of rows) {
    if (r.kind !== 'I') continue
    const members = r.operands.map(o => byId.get(o.id))
    const max = Math.max(...members.map(p => p?.seq ?? 0))
    for (const p of members) if (p && p.seq < max) old.add(p.id)
  }
  const result: (Endpoint & {label:string})[] = points
    .filter(p => eligible(p,kind,target) && !old.has(p.id))
    .map(p => ({kind:'PROPOSITION' as const,id:p.id,label:'p'+p.seq+' · '+p.type+'　'+p.text}))
    .sort((a,b) => byId.get(a.id)!.seq - byId.get(b.id)!.seq)
  const nested = rows.filter(r => {
    switch (kind) {
      case 'S': return !target && (r.kind === 'J' || r.kind === 'M')
      case 'A': return target && r.kind === 'S'
      case 'J': return r.kind === 'M'
      case 'M': return !target && r.kind === 'J' && r.operands.every(o => {
        const p = byId.get(o.id)
        return o.kind === 'PROPOSITION' && p && eligible(p,'M',false)
      })
      default: return false
    }
  }).sort((a,b) => a.relationId < b.relationId ? -1 : a.relationId > b.relationId ? 1 : 0)
  for (const r of nested) result.push({kind:'RELATION',id:r.relationId,label:'#'+r.seq+' · '+r.expression})
  return result
}

export function depths(rows: Row[]) {
  const byId = new Map(rows.map(r => [r.relationId,r]))
  const memo = new Map<string,number>()
  const active = new Set<string>()
  function visit(id: string): number {
    const row = byId.get(id)
    if (!row || active.has(id)) throw Error('悬空或循环引用，请检查关系 '+id)
    if (memo.has(id)) return memo.get(id)!
    active.add(id)
    let depth = 1
    for (const o of row.operands)
      if (o.kind === 'RELATION') depth = Math.max(depth,1+visit(o.id))
    active.delete(id)
    memo.set(id,depth)
    return depth
  }
  for (const row of rows) visit(row.relationId)
  return memo
}

export function depthWarning(depth:number) {
  return depth > 5 ? '层级过深，建议拆分' : ''
}

export function prepare(s: Scope, d: Draft, kind: Kind, values: (Endpoint|string)[], exception: string, confirm: string) {
  const block = locked(s,d)
  if (block) throw Error(block)
  depths(d.relations)
  const group = kind === 'J' || kind === 'I'
  const ids = values.map(v => typeof v === 'string' ? keyOf({kind:'PROPOSITION',id:v}) : keyOf(v))
  if (ids.length < 2 || (!group && ids.length !== 2) || new Set(ids).size !== ids.length)
    throw Error('请选择至少两个不同的端点')
  const first = choices(s.frozen!.points,d.relations,kind,false)
  const selected = group ? first.filter(o => ids.includes(keyOf(o))) :
    [first.find(o => keyOf(o) === ids[0]), choices(s.frozen!.points,d.relations,kind,true).find(o => keyOf(o) === ids[1])]
  if (selected.length !== ids.length) throw Error('成员已失效，请重新选择')
  const operands: Operand[] = selected.map((o,i) => {
    if (!o) throw Error('请检查端点类型与方向')
    return {id:o.id,kind:o.kind,role:group ? 'MEMBER' : i ? 'TARGET' : 'SOURCE'}
  })
  const same = d.relations.filter(r => r.operands.length === operands.length &&
    r.operands.every((o,i) => o.kind === operands[i].kind && o.id === operands[i].id))
  if (same.some(r => r.kind === kind)) throw Error('草稿已有相同关系')
  const body: Input = { kind, operands, pRev: s.activePRev! }
  if ((kind === 'S' || kind === 'A') && same.some(r => r.kind === (kind === 'S' ? 'A' : 'S'))) {
    if (!exception.trim()) throw Error('同向支持与反对冲突，请择一或填写例外理由')
    body.exceptionReason = exception.trim()
  }
  if (group || operands.some(o => o.kind === 'RELATION')) return body
  const [a,b] = operands.map(o => s.frozen!.points.find(p => p.id === o.id)!.type.split('-')[0])
  if ((kind === 'A' && a !== b) || (kind === 'S' && a === 'SM' && b.startsWith('G'))) {
    if (!confirm.trim()) throw Error('跨类型反对或不典型支持，请填写确认理由')
    body.confirmationReason = confirm.trim()
  }
  return body
}

export const templates = [
  { label:'M(J(…), pg)', outer:'M', inner:'J', hint:'先保存仅含个别判断的组合 J。' },
  { label:'J(M1, M2, …)', outer:'J', inner:'M', hint:'先分别保存至少两个匹配 M。' },
  { label:'S(J(…), pj)', outer:'S', inner:'J', hint:'先保存缺一不可的组合 J。' },
  { label:'S(M(…), pj)', outer:'S', inner:'M', hint:'先保存个别到一般的匹配 M。' },
  { label:'A(po, S(…))', outer:'A', inner:'S', hint:'先保存被反对的支持 S。' },
  { label:'S(M(J(…), pg), pj) 或 S(J(M(…), …), pj)', outer:'S', inner:null, hint:'先保存已嵌套的匹配 M 或组合 J。' },
] as const

export function templateInputs(index:number, points:readonly Point[], rows:Row[]) {
  const t=templates[index]
  if (!t) throw Error('模板不存在')
  const valid = new Set(choices(points,rows,t.outer,t.outer==='A')
    .filter(x=>x.kind==='RELATION').map(x=>x.id))
  return rows.filter(r=>valid.has(r.relationId) && (t.inner ? r.kind===t.inner :
    r.operands.some(o=>o.kind==='RELATION')))
}
