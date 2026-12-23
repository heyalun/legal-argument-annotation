import test from 'node:test'
import assert from 'node:assert/strict'
import { advance, discover, openDraft } from './workflow.ts'
import { setActorId } from '../../../api/client.ts'

const s = { actor:'a', workId:'w', draftId:'d', activePRev:'p', state:'PENDING_RELATION_ANNOTATION',
  canAnnotate:true, frozen:{ workId:'w', pRev:'p', status:'ACTIVE' } }
const d = { ownerId:'a', workId:'w', draftId:'d', kind:'RELATION', operation:'ANNOTATE_RELATION',
  boundPRev:'p', etag:'v2', submitted:false, graphDirty:false, graphRevision:3,
  graphRefreshedRevision:3, graphReviewedRevision:null, graphReviewedBy:null, relations:[] }
const receipt = { ...d, graphReviewedRevision:3, graphReviewedBy:'a', etag:'v3' }

test('提交只使用本人核查回执版本，空集显式确认，过期不重取或重发', async t => {
  setActorId('a')
  const calls = []
  t.mock.method(globalThis,'fetch',async (url,init) => {
    calls.push({url,...init})
    return Response.json(receipt,{status:calls.length === 1 ? 200 : 412})
  })
  const {draft} = await advance(s,d,'review')
  await assert.rejects(advance(s,draft,'submit'),/无关系/)
  await assert.rejects(advance(s,{...draft,graphRevision:4},'submit',true))
  await assert.rejects(advance(s,draft,'submit',true),{status:412})
  assert.equal(calls.length,2)
  assert.equal(calls[0].headers['If-Match'],'v2')
  assert.equal(calls[1].headers['If-Match'],'v3')
  assert.deepEqual(JSON.parse(calls[1].body),{draftId:'d',graphRevision:3,noRelationConfirmed:true})
  assert.ok(calls.every(x => x.headers['Idempotency-Key']))
})

test('拒绝错人、错工作项、旧版本及未推进 ETag 的核查回执', async t => {
  setActorId('a')
  let patch
  t.mock.method(globalThis,'fetch',async () => Response.json({...receipt,...patch}))
  for (patch of [{ownerId:'b'},{workId:'x'},{draftId:'x'},{graphRevision:2},{etag:'v2'},
    {graphReviewedBy:'b'},{graphReviewedRevision:2},{boundPRev:'other'}])
    await assert.rejects(advance(s,d,'review'),/回执/)
})

test('切换主体后丢弃迟到工作项响应，不再发起后续请求', async t => {
  setActorId('a')
  let release
  const mock = t.mock.method(globalThis,'fetch',() => new Promise(resolve => {release=resolve}))
  const work = discover('a','w')
  setActorId('b')
  release(Response.json(s))
  await assert.rejects(work,/主体/)
  assert.equal(mock.mock.callCount(),1)
})

test('开通本人标注草稿时显式指定用途，避免兼任者默认进入裁定', async t => {
  setActorId('a')
  const mock = t.mock.method(globalThis,'fetch',async () => Response.json(d))
  await openDraft({...s, draftId:undefined})
  const [url, init] = mock.mock.calls[0].arguments
  assert.equal(url, '/api/v1/annotation/works/w/drafts')
  assert.equal(init.method, 'POST')
  assert.deepEqual(JSON.parse(init.body), {kind:'RELATION', operation:'ANNOTATE_RELATION'})
})
