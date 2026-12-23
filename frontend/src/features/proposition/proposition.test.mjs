import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'

test('命题编辑以真实理由局部区间为准，标签、序号、来源、哈希及只读门禁', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const model = await server.ssrLoadModule('/src/features/proposition/model.ts')
    const { PropositionEditor } = await server.ssrLoadModule('/src/features/proposition/PropositionEditor.tsx')
    const source = { workId: 'w', docId: 'doc', dRev: 'D', gRev: 'G', cRev: 'C',
      coordinateBasis: 'REASONING_LOCAL', reasoningText: '事实𠮷成立。', cutUnits: [],
      enabledLabelCodes: ['SF', 'IS'] }
    assert.deepEqual(model.availableLabels(source).map(l => l.code), ['IS', 'SF'])
    assert.throws(() => model.addElement(source, [], { start16: 2, end16: 3 }, 'bad'), /合法/)
    let elements = model.addElement(source, [], { start16: 4, end16: 7 }, 'second')
    elements = model.addElement(source, elements, { start16: 0, end16: 4 }, 'first')
    assert.deepEqual(elements.map(e => [e.elementId, e.displayNo]), [['first', 1], ['second', 2]])
    assert.throws(() => model.addElement(source, elements, { start16: 1, end16: 4 }, 'duplicate'), /重叠/)
    assert.throws(() => model.splitElement(source, elements, 'first', 3, ['a', 'b']), /拆分点/)
    elements = model.splitElement(source, elements, 'first', 2, ['a', 'b'])
    assert.deepEqual(elements.map(e => e.displayNo), [1, 2, 3])
    assert.deepEqual(elements[0].sourceRefs.fromElementIds, ['first'])
    elements = model.mergeElements(elements, ['a', 'b'], 'merged')
    assert.deepEqual(elements[0].sourceRefs.fromElementIds, ['a', 'b'])
    assert.ok(model.submissionProblems(source, elements).length)
    elements = elements.map(e => model.relabel(e, 'SF'))
    assert.deepEqual(model.submissionProblems(source, elements), [])
    const draft = await model.serializeDraft(source, elements)
    assert.equal(draft.elements[0].quoteHash, createHash('sha256').update('事实𠮷').digest('hex'))
    assert.deepEqual(draft.elements[0].flags, [])
    const markup = renderToStaticMarkup(createElement(PropositionEditor, { source, elements, onChange() {} }))
    assert.match(markup, /将选中的原文建立为要素/)
    assert.doesNotMatch(markup, /GM-C|GM-L/)
    const readOnly = renderToStaticMarkup(createElement(PropositionEditor, { source, elements, readOnly: true, onChange() {} }))
    assert.doesNotMatch(readOnly, /将选中的原文建立为要素|与下一项合并|>删除</)
    assert.match(readOnly, /disabled/)
  } finally { await server.close() }
})

test('平台只读接口：本人草稿过滤，冻结版本基准复验，切主体后停止后续请求', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  const originalFetch = globalThis.fetch
  try {
    const { loadWorkView } = await server.ssrLoadModule('/src/features/proposition/workView.ts')
    const { setActorId } = await server.ssrLoadModule('/src/api/client.ts')
    setActorId('alice')
    const base = { workId: 'w', docId: 'doc', dRev: 'D', gRev: 'G', state: 'PENDING_ELEMENT_ANNOTATION' }
    const calls = []
    let responses = []
    globalThis.fetch = async (url, init) => {
      calls.push([url, init.headers['X-Actor-Id']])
      return new Response(JSON.stringify(responses.shift()), { headers: { 'Content-Type': 'application/json' } })
    }
    const draft = { workId: 'w', ownerId: 'alice', kind: 'PROPOSITION', draftId: 'own' }
    responses = [base, { workId: 'w', actorId: 'alice', drafts: [draft, { ...draft, ownerId: 'bob' },
      { ...draft, kind: 'RELATION' }] }]
    const view = await loadWorkView('w', 'alice', () => true)
    assert.deepEqual(view.drafts, [draft])
    assert.deepEqual(calls.map(c => c[1]), ['alice', 'alice'])
    const frozen = { ...base, cRev: 'C', pRev: 'P', status: 'ACTIVE', coordinateBasis: 'REASONING_LOCAL', elements: [] }
    responses = [{ ...base, activePRev: 'P' }, frozen]
    assert.deepEqual((await loadWorkView('w', 'alice', () => true)).frozen, frozen)
    responses = [{ ...base, activePRev: 'P' }, { ...frozen, docId: 'other' }]
    await assert.rejects(loadWorkView('w', 'alice', () => true), /基准不一致/)
    calls.length = 0
    responses = [base]
    assert.equal(await loadWorkView('w', 'alice', () => false), null)
    assert.equal(calls.length, 1)
  } finally { globalThis.fetch = originalFetch; await server.close() }
})
