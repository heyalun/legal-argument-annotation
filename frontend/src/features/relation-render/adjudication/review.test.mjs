import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { citations, locate, differenceWindow } from './model.ts'
import { sample } from './sample.ts'
import { read, stillCurrent } from './read.ts'
import { setActorId } from '../../../api/client.ts'

test('版本内定位、同 ID 异向、严格多数与少数',()=>{
  const rows=locate(sample,'cr')
  assert.equal(rows[0].left.relationId,rows[0].right.relationId)
  assert.notDeepEqual(rows[0].left.signature,rows[0].right.signature)
  assert.match(rows[1].note,/少数派多余/)
  assert.match(rows[4].note,/多数派缺失/)
  const copy=structuredClone(sample)
  copy.comparisons.reverse()
  copy.versions.reverse()
  assert.deepEqual(new Set(locate(copy,'cr').map(r=>r.key)),new Set(rows.map(r=>r.key)))
  assert.notEqual(rows[0].key,locate(sample,'cr2')[0].key)
  copy.versions[2].relations.push(copy.versions[2].relations[0])
  assert.throws(()=>locate(copy,'cr'))
  const bad=JSON.parse(JSON.stringify(sample))
  bad.comparisons[0].differences[0].left.signature.operands.reverse()
  assert.throws(()=>locate(bad,'cr'))
})
const {workId,pRev}=sample
const base={workId,taskId:'t',docId:'d',dRev:'d1',gRev:'g',cRev:'c',coordinateBasis:'REASONING_LOCAL',
  state:'PENDING_RELATION_ADJUDICATION'}
const context={...base,reasoningText:'甲𠮷乙',permissions:{adjudicateRelation:true},archived:false}
const element={elementId:'p1',displayNo:1,start16:1,end16:3,quoteHash:createHash('sha256').update('𠮷').digest('hex')}
const frozen={...base,status:'ACTIVE',pRev,elements:[element]}
test('UTF-16 半开区间与同版哈希',async()=>{
  assert.equal((await citations(context,frozen,pRev))[0].text,'𠮷')
  for(const change of [{cRev:'x'},{pRev:'x'},{coordinateBasis:'x'},{elements:[{...element,end16:2}]},
    {elements:[{...element,quoteHash:'x'}]},{elements:[{...element,end16:8}]}])
    await assert.rejects(citations(context,{...frozen,...change},pRev))
})
test('只读白名单、过期报告、撤权与迟到请求',async t=>{
  setActorId('ra')
  const prefix='/api/v1/annotation/works/'+encodeURIComponent(workId)
  const report={...base,...sample,round:'RELATION',current:true,reportId:'cr',submissionSetDigest:'digest'}
  const routes={
    '':{...base,activePRev:pRev,etag:'1',relationSubmissionDigest:'x'},
    '/reasoning-context':context,['/frozen-propositions?rev='+pRev]:frozen,
    '/relation-compare-reports':{workId,round:'RELATION',reports:[report]},
    '/adjudication-records/RELATION':{workId,round:'RELATION',adjudicatorId:'ra',exists:false,
      items:[],difficultIssues:[],handoverOpenIssues:[]},
    '/drafts':{workId,actorId:'ra',drafts:[]},'/relation-compare':sample
  }
  let posts=0,deny=false
  t.mock.method(globalThis,'fetch',async(url,init)=>{
    const path=url.slice(prefix.length)
    assert.ok(url.startsWith(prefix) && Object.hasOwn(routes,path))
    assert.equal(init.method,path==='/relation-compare'?'POST':'GET')
    assert.equal(init.body,undefined)
    if(init.method==='POST') posts++
    return Response.json(routes[path],{status:deny?403:200})
  })
  const load=()=>read('ra',workId,()=>true)
  const snapshot=await load()
  assert.equal(snapshot.reportId,'cr')
  assert.equal(await stillCurrent('ra',snapshot),true)
  assert.equal(posts,0)
  report.current=false
  assert.equal(await stillCurrent('ra',snapshot),false)
  assert.equal((await load()).reportId,undefined)
  assert.equal(posts,1)
  const pending=load()
  setActorId('rb')
  await assert.rejects(pending)
  setActorId('ra')
  deny=true
  assert.equal(await stillCurrent('ra',snapshot),false)
  await assert.rejects(load())
})

test('2 至 5 份版本与两人平票',()=>{
  for(let n=2;n<=5;n++){
    const versions=Array.from({length:n},(_,i)=>({userId:'u'+i,draftId:'d'+i,revision:1,
      relations:i===0?[sample.versions[0].relations[0]]:[]}))
    const comparisons=versions.flatMap((a,i)=>versions.slice(i+1).map(b=>({
      leftUserId:a.userId,rightUserId:b.userId,leftDraftId:a.draftId,rightDraftId:b.draftId,
      differences:i===0?[{code:'RELATION_MISSING_OR_EXTRA',left:a.relations[0],right:null}]:[]
    })))
    const rows=locate({workId,pRev,versions,comparisons},null)
    assert.equal(rows.length,n-1)
    assert.match(rows[0].note,n===2?/平票/:/少数派多余/)
  }
})

test('50 项全显，51 项按完整排名展开 20 项；错误或缺失排名回退报告顺序',()=>{
  const rows=Array.from({length:51},(_,i)=>({key:String(i)}))
  const keys=rows.map(r=>r.key).reverse()
  assert.equal(differenceWindow(rows.slice(1)).primary.length,50)
  const {primary,rest,ranked}=differenceWindow(rows,keys)
  assert.ok(ranked)
  assert.equal(primary.length,20)
  assert.deepEqual([...primary,...rest].map(r=>r.key),keys)
  for(const bad of [undefined,keys.slice(1),keys.map(()=>keys[0]),['old',...keys.slice(1)]]) {
    const result=differenceWindow(rows,bad)
    assert.equal(result.ranked,false)
    assert.deepEqual(result.primary,rows.slice(0,20))
    assert.deepEqual(result.rest,rows.slice(20))
  }
})
