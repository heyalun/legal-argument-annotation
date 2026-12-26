type Signature = {type:string; operands:string[]}
type Row = {relationId:string; expression:string; signature:Signature}
type Version = {userId:string; draftId:string; revision:number; submissionId?:string; relations:Row[]}
export const labels = {
  DIRECTION_OR_TARGET_MISMATCH:'方向或目标不同',
  RELATION_TYPE_MISMATCH:'关系类型不同',
  RELATION_MISSING_OR_EXTRA:'缺失或多余'
}
type Diff = {code:keyof typeof labels; left:Row|null; right:Row|null}
type Pair = {leftUserId:string; rightUserId:string; leftDraftId:string; rightDraftId:string; differences:Diff[]}
export type Comparison = {workId:string; pRev:string; versions:Version[]; comparisons:Pair[]}
type Base = {workId:string; docId:string; dRev:string; gRev:string; cRev:string}
export type Report = Base & Comparison & {taskId:string; reportId:string; current:boolean; round:string; submissionSetDigest:string}
export type Context = Base & {taskId:string; state:string; archived:boolean; permissions:{adjudicateRelation:boolean}
  coordinateBasis:string; reasoningText:string}
export type Frozen = Base & {pRev:string; status:string; coordinateBasis:string
  elements:{elementId:string; displayNo:number; start16:number; end16:number; quoteHash:string}[]}

export function check(ok:unknown): asserts ok {
  if (!ok) throw Error('版本、权限或比对数据不符，请重新读取')
}
export const sameBase = (a:Base,b:Base) =>
  (['workId','docId','dRev','gRev','cRev'] as const).every(k=>!!a[k] && a[k]===b[k])

export async function citations(c:Context,f:Frozen,pRev:string) {
  check(sameBase(c,f) && f.status==='ACTIVE' && f.pRev===pRev && pRev &&
    c.coordinateBasis==='REASONING_LOCAL' && f.coordinateBasis===c.coordinateBasis &&
    typeof c.reasoningText==='string')
  const ids = new Set<string>()
  const numbers = new Set<number>()
  return Promise.all(f.elements.map(async e=>{
    const {elementId,displayNo,start16:a,end16:b}=e
    check(elementId && !ids.has(elementId) && Number.isSafeInteger(displayNo) && !numbers.has(displayNo))
    ids.add(elementId)
    numbers.add(displayNo)
    check(Number.isSafeInteger(a) && Number.isSafeInteger(b) && a>=0 && a<b && b<=c.reasoningText.length)
    const text=c.reasoningText.slice(a,b)
    check(!/[\uD800-\uDFFF]/u.test(text))
    const hash=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(text))
    check(Array.from(new Uint8Array(hash),x=>x.toString(16).padStart(2,'0')).join('')===e.quoteHash)
    return {...e,text}
  }))
}

function signature(s:Signature) {
  check(s && s.type && Array.isArray(s.operands) && s.operands.every(x=>typeof x==='string' && x))
  return JSON.stringify([s.type,s.operands])
}
const identity=(v:Version)=>[v.userId,v.draftId,v.revision,v.submissionId]
const side=(r:Row|null)=>r && [r.relationId,signature(r.signature)]
export function locate(data:Comparison,reportId:string|null) {
  const {versions,comparisons}=data
  const n=versions.length
  check(n>=2 && n<=5 && comparisons.length===n*(n-1)/2)
  const byUser=new Map(versions.map(v=>[v.userId,v]))
  check(byUser.size===n && new Set(versions.map(v=>v.draftId)).size===n)
  const submissions=versions.flatMap(v=>v.submissionId?[v.submissionId]:[])
  check(new Set(submissions).size===submissions.length)
  const presence=new Map<string,Set<string>>()
  for(const v of versions){
    check(v.userId && v.draftId && Number.isSafeInteger(v.revision))
    const ids=new Set<string>()
    for(const r of v.relations){
      check(r.relationId && !ids.has(r.relationId) && r.expression)
      ids.add(r.relationId)
      const key=signature(r.signature)
      if(!presence.has(key)) presence.set(key,new Set())
      presence.get(key)!.add(v.userId)
    }
  }
  const pairs=new Set<string>(), keys=new Set<string>()
  return comparisons.flatMap(p=>{
    const a=byUser.get(p.leftUserId), b=byUser.get(p.rightUserId)
    const pair=JSON.stringify([p.leftUserId,p.rightUserId].sort())
    check(a && b && a!==b && a.draftId===p.leftDraftId && b.draftId===p.rightDraftId && !pairs.has(pair))
    pairs.add(pair)
    function resolve(v:Version,r:Row|null) {
      if(r===null) return null
      const row=v.relations.find(x=>x.relationId===r.relationId)
      check(row && signature(row.signature)===signature(r.signature))
      return row
    }
    return p.differences.map(d=>{
      const left=resolve(a,d.left), right=resolve(b,d.right)
      check(Object.hasOwn(labels,d.code) && (left || right) &&
        (d.code==='RELATION_MISSING_OR_EXTRA' ? !left || !right : left && right))
      const key=JSON.stringify([data.workId,data.pRev,reportId,identity(a),identity(b),d.code,side(left),side(right)])
      check(!keys.has(key))
      keys.add(key)
      let note=''
      if(!left || !right){
        const users=presence.get(signature((left ?? right)!.signature))!
        const missing=left?b:a
        check(!users.has(missing.userId))
        note=users.size+'/'+n+' 份含此关系 · '+(users.size*2===n?'平票':
          users.size*2>n?'多数派缺失（'+missing.userId+' 缺少）':'少数派多余（'+(left?a:b).userId+' 独有或少数持有）')
      }
      return {key,a,b,left,right,code:d.code,note}
    })
  })
}

// Only a complete, report-specific ordering may be described as an impact ranking.
export function differenceWindow<T extends {key:string}>(rows:T[], ranking?:readonly string[]) {
  const byKey = new Map(rows.map(row=>[row.key,row]))
  const ranked = !!ranking && ranking.length===rows.length && new Set(ranking).size===rows.length &&
    ranking.every(key=>byKey.has(key))
  const ordered = ranked ? ranking.map(key=>byKey.get(key)!) : rows
  const limit = rows.length>50 ? 20 : rows.length
  return { primary:ordered.slice(0,limit), rest:ordered.slice(limit), ranked }
}
