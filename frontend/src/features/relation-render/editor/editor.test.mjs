import test from 'node:test'
import assert from 'node:assert/strict'
import { templateInputs, prepare, locked, dependencies, eligible, matches } from './model.ts'
import { platform } from './platform.ts'
import { setActorId } from '../../../api/client.ts'

const points = ['SF','SF','GF','SM-C','GM-L'].map((type,i) => ({ type,id:String(i),seq:i+1 }))
const s = {actor:'a',workId:'w',draftId:'d',activePRev:'p',canAnnotate:true,
  state:'PENDING_RELATION_ANNOTATION',frozen:{status:'ACTIVE',workId:'w',pRev:'p',points}}
const d = {ownerId:'a',workId:'w',draftId:'d',kind:'RELATION',operation:'ANNOTATE_RELATION',
  etag:'"draft-4"',submitted:false,boundPRev:'p',relations:[]}
const build = (k,ids) => prepare(s,d,k,ids.split(''),'','')
test('仅 J/I 排序，M 个别到一般，六类非命题禁选',()=>{
  for (const k of ['J','I','S','A','M']) {
    const body = build(k,k==='M'?'32':'10')
    assert.equal(body.operands.map(o=>o.id).join(''),({J:'01',I:'01',S:'10',A:'10',M:'32'})[k])
    assert.deepEqual(body.operands.map(o=>o.role),'JI'.includes(k)?['MEMBER','MEMBER']:['SOURCE','TARGET'])
  }
  for (const type of ['IS','AS','SS','JG','JD','Non-O']) assert.equal(eligible({type},'S',false),false)
  for (const ids of ['23','00','99']) assert.throws(()=>build('M',ids))
  assert.throws(()=>build('J','11'))
})
test('重复拒绝、冲突理由、跨类确认',()=>{
  const saved = {...d,relations:[build('S','01')]}
  for (const k of ['S','A']) assert.throws(()=>prepare(s,saved,k,['0','1'],' ',''))
  assert.equal(prepare(s,saved,'A',['0','1'],'例外','').exceptionReason,'例外')
  assert.throws(()=>build('A','02'))
  assert.equal(prepare(s,d,'A',['0','2'],'','复核').confirmationReason,'复核')
})
test('归属、权限、冻结、提交与定稿',()=>{
  assert.equal(locked(s,d),'')
  for(const delta of [{actor:'b'},{workId:'other'},{activePRev:'new'},{draftId:'other'}])
    assert.equal(matches({...s,...delta},d),false)
  for(const delta of [{canAnnotate:false},{state:'FINALIZED'},{frozen:undefined},
    ...[{status:'OLD'},{pRev:'other'},{workId:'other'}].map(x=>({frozen:{...s.frozen,...x}}))])
    assert.ok(locked({...s,...delta},d))
  for(const delta of [{submitted:true},{operation:'ADJUDICATE_RELATION'},{etag:''},{boundPRev:'old'}])
    assert.ok(locked(s,{...d,...delta}))
})
test('直接和传递依赖',()=>{
  const rows=['a','b','c'].map((relationId,i)=>({relationId,operands:[{kind:'RELATION',id:['x','a','b'][i]}]}))
  assert.deepEqual(dependencies(rows,'a'),rows.slice(1))
  assert.deepEqual(dependencies(rows,'c'),[])
})
test('真实客户端 + 模拟 HTTP，最新草稿 ETag、幂等键、412 与切换主体',async t=>{
  setActorId('a')
  const calls=[]
  t.mock.method(globalThis,'fetch',async(url,init)=>{
    calls.push({url,...init})
    return Response.json(d,{status:calls.length===3?412:200})
  })
  const latest=await platform.read(s)
  assert.equal(calls[0].url,'/api/v1/annotation/works/w/drafts/d')
  await platform.add(s,latest,build('S','01'))
  assert.equal(calls[1].url,calls[0].url+'/relations')
  assert.equal(calls[1].headers['If-Match'],d.etag)
  assert.ok(calls[1].headers['Idempotency-Key'])
  await assert.rejects(platform.add(s,{...d,etag:'new'},build('S','10')),{status:412})
  assert.equal(calls[2].headers['If-Match'],'new')
  assert.notEqual(calls[1].headers['Idempotency-Key'],calls[2].headers['Idempotency-Key'])
  setActorId('b')
  await assert.rejects(platform.add(s,d,build('S','01')))
  assert.equal(calls.length,3)
  await assert.rejects(platform.remove(s,d,'R1'))
  setActorId('a')
  await platform.remove(s,d,'R1')
  assert.equal(calls[3].method,'DELETE')
  assert.equal(calls[3].headers['If-Match'],d.etag)
  assert.ok(calls[3].headers['Idempotency-Key'])
})

import {depths, depthWarning, choices} from './model.ts'
test('逐层构造、共享引用、同一历史与五层边界',()=>{
  const relations=[]
  const draft={...d,relations}
  function add(kind,...ids) {
    const body=prepare(s,draft,kind,ids,'','')
    const relationId='R'+(relations.length+1)
    relations.push({...body,relationId,seq:relations.length+1,expression:'不可作为 ID'})
    return {kind:'RELATION',id:relationId}
  }
  const j=add('J','1','0')
  const m=add('M',j,'2')
  const m2=add('M','3','4')
  const pair=add('J',m2,m)
  assert.deepEqual(relations.at(-1).operands.map(o=>o.id),[m.id,m2.id])
  const mix=add('J',m,'3')
  assert.equal(relations.at(-1).operands[0].id,'3')
  const support=add('S',mix,'1')
  add('S',m,'0')
  const a=add('A','3',support)
  const levels=depths([...relations].reverse())
  assert.equal(levels.get(a.id),5)
  assert.equal(depthWarning(5),'')
  assert.throws(()=>add('M',pair,'2'))
  assert.throws(()=>add('A',support,'1'))
  assert.throws(()=>add('S','1',m))
  assert.throws(()=>add('I',m,'1'))
  assert.throws(()=>add('M',j,'1'))
  add('I','0','1')
  assert.throws(()=>add('S','0','1'))
  assert.ok(choices(points,relations,'M',false).some(o=>o.id===j.id))
  assert.equal(depths(relations).get(a.id),5)
  // 超模板的合成节点只走算法。
  const synthetic={relationId:'extra',operands:[m,a]}
  assert.equal(depths([...relations,synthetic]).get('extra'),6)
  assert.match(depthWarning(6),/建议拆分/)
  assert.throws(()=>depths([synthetic]))
  assert.throws(()=>depths([{relationId:j.id,operands:[j]}]))
})

test('六类模板只列可引用的内层，M 的组合侧不能含一般判断',()=>{
  const p=id=>({kind:'PROPOSITION',id})
  const r=id=>({kind:'RELATION',id})
  const rows=[
    ['j','J',[p('0'),p('1')]],['bad','J',[p('1'),p('2')]],
    ['m','M',[p('1'),p('2')]],['nested','M',[r('j'),p('2')]],
    ['s','S',[r('nested'),p('1')]]
  ].map(([relationId,kind,operands])=>({relationId,kind,operands}))
  assert.deepEqual([0,1,2,3,4,5].map(i=>templateInputs(i,points,rows).map(x=>x.relationId)),
    [['j'],['m','nested'],['j','bad'],['m','nested'],['s'],['nested']])
})
