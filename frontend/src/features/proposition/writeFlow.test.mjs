import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'

const source = {
  workId: 'w', taskId: 't', docId: 'doc', dRev: 'D', gRev: 'G', cRev: 'C',
  state: 'PENDING_ELEMENT_ANNOTATION', coordinateBasis: 'REASONING_LOCAL',
  reasoningText: '事实𠮷成立。', cutUnits: [{ unitId: 'cu_1', start16: 0, end16: 4 },
    { unitId: 'cu_2', start16: 4, end16: 7 }], enabledLabelCodes: ['SF', 'IS'],
  archived: false, permissions: { annotateProposition: true, adjudicateProposition: true,
    annotateRelation: false, adjudicateRelation: false },
}

test('真实命题草稿接口：显式用途、归属与草稿 ETag、哈希、人工确认和同版权限复验', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  const originalFetch = globalThis.fetch
  try {
    const flow = await server.ssrLoadModule('/src/features/proposition/writeFlow.ts')
    const { setActorId } = await server.ssrLoadModule('/src/api/client.ts')
    const { PropositionWritePanel } = await server.ssrLoadModule('/src/features/proposition/PropositionWritePanel.tsx')
    setActorId('p1')
    const op = flow.editOperation(source)
    assert.equal(op, 'ANNOTATE_PROPOSITION')
    assert.equal(flow.editOperation({ ...source, archived: true }), null)
    assert.equal(flow.editOperation({ ...source, state: 'PENDING_RELATION_ANNOTATION' }), null)
    const markup = renderToStaticMarkup(createElement(PropositionWritePanel, {
      source, actorId: 'p1', operation: op, onSubmitted() {}, onDirtyChange() {}, onBusyChange() {},
    }))
    assert.match(markup, /开始标注/)
    assert.doesNotMatch(markup, /确认提交/)

    const draft = { draftId: 'd', workId: 'w', ownerId: 'p1', kind: 'PROPOSITION', operation: op,
      revision: 1, etag: '"1"', submitted: false, content: '' }
    let responses = [source, draft, draft]
    const calls = []
    globalThis.fetch = async (url, init) => {
      calls.push({ url, init })
      const response = responses.shift()
      return new Response(JSON.stringify(response), { headers: { 'Content-Type': 'application/json' } })
    }
    const opened = await flow.openDraft(source, 'p1', op, 'open-key', () => true)
    assert.equal(opened.etag, '"1"')
    assert.deepEqual(JSON.parse(calls[1].init.body), { kind: 'PROPOSITION', operation: op })
    assert.equal(calls[1].init.headers['Idempotency-Key'], 'open-key')
    assert.deepEqual(await flow.readContent(source, opened.content), { elements: [], reason: '', guideClauses: [] })
    const beforeResume = calls.length
    responses = [draft]
    const restored = await flow.resumeDraft(source, 'p1', op, 'd', () => true)
    assert.equal(restored.draftId, 'd')
    assert.equal(calls.length, beforeResume + 1)
    assert.equal(calls.at(-1).init.method, 'GET')
    assert.match(calls.at(-1).url, /drafts\/d$/)
    for (const invalid of [{ownerId:'p2'}, {submitted:true}, {operation:'ADJUDICATE_PROPOSITION'}, {draftId:'unrelated'}]) {
      responses = [{...draft, ...invalid}]
      await assert.rejects(flow.resumeDraft(source,'p1',op,'d',()=>true), /身份/)
    }
    const elements = flow.initialElements(source)
    assert.equal(elements.length, 2)
    assert.equal(elements[0].typeCode, '')
    elements[0].typeCode = 'IS'; elements[1].typeCode = 'SF'
    const body = await flow.createSaveBody(source, op, { elements, reason: '', guideClauses: [] })
    assert.equal(body.elements[0].quoteHash, createHash('sha256').update('事实𠮷').digest('hex'))
    responses = [source, { draftId: 'd', revision: 2, etag: '"2"' }]
    const saved = await flow.saveDraft(source, 'p1', op, opened, body, 'save-key', () => true)
    assert.equal(saved.etag, '"2"')
    assert.equal(calls.at(-1).init.headers['If-Match'], '"1"')
    assert.equal(calls.at(-1).init.headers['Idempotency-Key'], 'save-key')
    assert.deepEqual((await flow.readContent(source, saved.content)).elements, body.elements)
    calls.length = 0
    await assert.rejects(flow.submitDraft(source, 'p1', saved, false, 'submit-key', () => true), /人工确认/)
    assert.equal(calls.length, 0)
    responses = [source, { workId: 'w', draftId: 'd', submissionId: 'sub-1', state: 'PENDING_PROPOSITION_ADJUDICATION' }]
    assert.equal((await flow.submitDraft(source, 'p1', saved, true, 'submit-key', () => true)).submissionId, 'sub-1')
    assert.equal(calls.at(-1).init.headers['If-Match'], '"2"')
    assert.deepEqual(JSON.parse(calls.at(-1).init.body), { draftId: 'd' })
    calls.length = 0
    responses = [{ ...source, cRev: 'C2' }]
    await assert.rejects(flow.saveDraft(source, 'p1', op, saved, body, 'stale-key', () => true), /改变/)
    assert.equal(calls.length, 1)
    assert.equal(calls[0].init.method, 'GET')
    calls.length = 0
    responses = [source]
    let guard = 0
    await assert.rejects(flow.saveDraft(source, 'p1', op, saved, body, 'stale-actor-key', () => ++guard < 2), /改变/)
    assert.equal(calls.length, 1)
    await assert.rejects(flow.readContent(source, JSON.stringify({ elements: [{ ...body.elements[0], quoteHash: 'wrong' }] })), /哈希/)
    await assert.rejects(flow.readContent(source, '{"content":"old"}'), /结构化/)
    setActorId('p2')
    await assert.rejects(flow.openDraft(source, 'p1', op, 'wrong-user', () => true), /改变/)
  } finally { globalThis.fetch = originalFetch; await server.close() }
})

test('待裁定阶段支持个人补交与独立统一裁定，复验操作权限及裁定依据', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const flow = await server.ssrLoadModule('/src/features/proposition/writeFlow.ts')
    const ctx = { ...source, state: 'PENDING_PROPOSITION_ADJUDICATION' }
    assert.equal(flow.editOperation(ctx), 'ADJUDICATE_PROPOSITION')
    assert.deepEqual(flow.availableEditOperations(ctx), ['ADJUDICATE_PROPOSITION', 'ANNOTATE_PROPOSITION'])
    const personal = { ...ctx, permissions: { ...ctx.permissions, adjudicateProposition: false } }
    assert.equal(flow.editOperation(personal), 'ANNOTATE_PROPOSITION')
    assert.deepEqual(flow.availableEditOperations({ ...ctx, permissions: { ...ctx.permissions, annotateProposition: false } }), ['ADJUDICATE_PROPOSITION'])
    assert.deepEqual(flow.availableEditOperations({ ...ctx, archived: true }), [])
    assert.deepEqual(flow.availableEditOperations({ ...ctx, state: 'PENDING_RELATION_ANNOTATION' }), [])
    const originalFetch = globalThis.fetch
    try {
      const { setActorId } = await server.ssrLoadModule('/src/api/client.ts')
      setActorId('p1')
      const draft = { draftId: 'supplement', workId: 'w', ownerId: 'p1', kind: 'PROPOSITION',
        operation: 'ANNOTATE_PROPOSITION', revision: 1, etag: '"1"', submitted: false, content: '' }
      const calls = []
      let responses = [ctx, draft, draft, ctx, { draftId: 'supplement', revision: 2, etag: '"2"' },
        ctx, { draftId: 'supplement', workId: 'w', submissionId: 'sub-2', state: ctx.state }]
      globalThis.fetch = async (url, init) => {
        calls.push({ url, init })
        return new Response(JSON.stringify(responses.shift()), { headers: { 'Content-Type': 'application/json' } })
      }
      const opened = await flow.openDraft(ctx, 'p1', 'ANNOTATE_PROPOSITION', 'open-supplement', () => true)
      const elements = flow.initialElements(ctx).map((element, index) => ({
        ...element, typeCode: index === 0 ? 'IS' : 'SF', flags: [],
      }))
      const body = await flow.createSaveBody(ctx, 'ANNOTATE_PROPOSITION', { elements, reason: '', guideClauses: [] })
      const saved = await flow.saveDraft(ctx, 'p1', 'ANNOTATE_PROPOSITION', opened, body, 'save-supplement', () => true)
      assert.equal((await flow.submitDraft(ctx, 'p1', saved, true, 'submit-supplement', () => true)).submissionId, 'sub-2')
      assert.equal(JSON.parse(calls[1].init.body).operation, 'ANNOTATE_PROPOSITION')
      assert.equal(calls.at(-1).init.headers['If-Match'], '"2"')
      responses = [{ ...ctx, permissions: { ...ctx.permissions, annotateProposition: false } }]
      await assert.rejects(flow.openDraft(ctx, 'p1', 'ANNOTATE_PROPOSITION', 'revoked', () => true), /改变/)
    } finally { globalThis.fetch = originalFetch }
    const elements = flow.initialElements(ctx)
    await assert.rejects(flow.createSaveBody(ctx, 'ADJUDICATE_PROPOSITION', { elements, reason: '理由', guideClauses: [] }), /同时填写/)
    const body = await flow.createSaveBody(ctx, 'ADJUDICATE_PROPOSITION', { elements, reason: ' 裁定理由 ', guideClauses: [' 指南 §4.2 ', ''] })
    assert.equal(body.reason, '裁定理由')
    assert.deepEqual(body.guideClauses, ['指南 §4.2'])
    const draft = { draftId: 'adj', workId: 'w', ownerId: 'pa', kind: 'PROPOSITION',
      operation: 'ADJUDICATE_PROPOSITION', revision: 1, etag: '"1"', submitted: false }
    await assert.rejects(flow.submitDraft(ctx, 'pa', draft, true, 'key', () => true), /身份、用途/)
  } finally { await server.close() }
})
