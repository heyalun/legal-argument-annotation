import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'

test('关系签名解析与嵌套格式保持与正式比对一致', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const domain = await server.ssrLoadModule('/src/features/platform/relationDraft.ts')
    const nested = domain.parseSignature({
      type: 'S',
      operands: ['P1', 'RJ2:P12:P3'],
    })
    assert.equal(nested.type, 'S')
    assert.deepEqual(nested.operands[0], { kind: 'PROPOSITION', id: '1' })
    assert.equal(nested.operands[1].kind, 'RELATION')
    assert.equal(nested.operands[1].node.type, 'J')
    assert.equal(nested.operands[1].node.operands[1].id, '3')
    assert.equal(domain.canonicalSignature(nested), 'RS2:P110:RJ2:P12:P3')
    const { referenceIds, relationKey } = await server.ssrLoadModule('/src/features/platform/relationEvidence.ts')
    const evidence = { type: 'S', operands: ['P10', 'RJ2:P23:P10'] }
    assert.deepEqual([...referenceIds(evidence)], ['10', '2'])
    assert.equal(referenceIds(evidence).has('1'), false)
    // J 成员按签名排序，关系的方向仍按原始起点和终点保留。
    assert.equal(relationKey(evidence), 'RS3:P1011:RJ3:P102:P2')
    assert.equal(relationKey({ type:'S', operands:['P10','RJ3:P102:P2'] }), relationKey(evidence))
    assert.equal(relationKey({ type: 'S', operands: ['RJ9:P1'] }), null)
    assert.throws(() => domain.parseSignature({ type: 'Z', operands: ['P1'] }), /签名/)
    assert.throws(() => domain.parseSignature({ type: 'S', operands: ['RJ9:P1'] }), /越界/)
  } finally {
    await server.close()
  }
})

test('权威草稿既有关系可还原签名并识别重复嵌套', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const domain = await server.ssrLoadModule('/src/features/platform/relationDraft.ts')
    const relations = [
      {
        relationId: 'R-01', kind: 'J', pRev: 'p1', expression: 'J(p1, p2)', seq: 1,
        operands: [
          { role: 'MEMBER', kind: 'PROPOSITION', id: 'e1', ordinal: 2 },
          { role: 'MEMBER', kind: 'PROPOSITION', id: 'e2', ordinal: 1 },
        ],
      },
      {
        relationId: 'R-02', kind: 'S', pRev: 'p1', expression: 'S(p1, J(p1, p2))', seq: 2,
        operands: [
          { role: 'SOURCE', kind: 'PROPOSITION', id: 'e1', ordinal: 1 },
          { role: 'TARGET', kind: 'RELATION', id: 'R-01', ordinal: 2 },
        ],
      },
    ]
    const signatures = domain.draftSignatureMap(relations)
    assert.equal(signatures.get('R-01'), 'RJ3:Pe13:Pe2')
    assert.equal(signatures.get('R-02'), 'RS3:Pe112:RJ3:Pe13:Pe2')
  } finally {
    await server.close()
  }
})

test('采纳嵌套差异侧时先写内层再写外层，按 ETag 串行写入且不误报失败', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  const originalFetch = globalThis.fetch
  try {
    const domain = await server.ssrLoadModule('/src/features/platform/relationDraft.ts')
    const { setActorId } = await server.ssrLoadModule('/src/api/client.ts')
    setActorId('ra')
    const requests = []
    const responses = [
      { relationId: 'R-01', etag: '"1"', graphRevision: 2, graphDirty: true, draftRevision: 1 },
      { relationId: 'R-02', etag: '"2"', graphRevision: 3, graphDirty: true, draftRevision: 2 },
    ]
    globalThis.fetch = async (url, init) => {
      requests.push({ url, init })
      const body = responses.shift()
      return new Response(JSON.stringify(body), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    }
    const draft = {
      draftId: 'd_ad1', workId: 'w', ownerId: 'ra', kind: 'RELATION',
      operation: 'ADJUDICATE_RELATION', submitted: false, boundPRev: 'p1',
      etag: '"0"', revision: 0, graphRevision: 1, graphDirty: true,
      graphRefreshedRevision: null, graphReviewedRevision: null, graphReviewedBy: null,
      relations: [],
    }
    const root = domain.parseSignature({ type: 'S', operands: ['P1', 'RJ2:P22:P3'] })
    const result = await domain.addSignatureToDraft({
      workId: 'w', actorId: 'ra', pRev: 'p1', draft, root, reason: '按指南采纳',
    })
    assert.equal(result.added, 2)
    assert.equal(result.draft.etag, '"2"')
    assert.equal(result.draft.graphRevision, 3)
    assert.equal(draft.etag, '"0"')
    assert.equal(requests.length, 2)
    assert.equal(requests[0].url, '/api/v1/annotation/works/w/drafts/d_ad1/relations')
    assert.equal(requests[0].init.headers['If-Match'], '"0"')
    const first = JSON.parse(requests[0].init.body)
    assert.equal(first.kind, 'J')
    assert.deepEqual(first.operands, [
      { role: 'MEMBER', kind: 'PROPOSITION', id: '2' },
      { role: 'MEMBER', kind: 'PROPOSITION', id: '3' },
    ])
    assert.equal(first.confirmationReason, '按指南采纳')
    assert.equal(requests[1].init.headers['If-Match'], '"1"')
    const second = JSON.parse(requests[1].init.body)
    assert.equal(second.kind, 'S')
    assert.deepEqual(second.operands, [
      { role: 'SOURCE', kind: 'PROPOSITION', id: '1' },
      { role: 'TARGET', kind: 'RELATION', id: 'R-01' },
    ])
    assert.equal(second.exceptionReason, '按指南采纳')

    // 已存在同签名内层时不重复写入
    const existing = {
      ...draft,
      etag: '"5"',
      relations: [{
        relationId: 'R-01', kind: 'J', pRev: 'p1', expression: 'J(p2, p3)',
        operands: [
          { role: 'MEMBER', kind: 'PROPOSITION', id: '2', ordinal: 1 },
          { role: 'MEMBER', kind: 'PROPOSITION', id: '3', ordinal: 2 },
        ],
      }],
    }
    requests.length = 0
    responses.push({ relationId: 'R-02', etag: '"6"', graphRevision: 4, graphDirty: true, draftRevision: 2 })
    const reused = await domain.addSignatureToDraft({
      workId: 'w', actorId: 'ra', pRev: 'p1', draft: existing, root,
    })
    assert.equal(reused.added, 1)
    assert.equal(requests.length, 1)
    assert.equal(requests[0].init.headers['If-Match'], '"5"')
    assert.equal(JSON.parse(requests[0].init.body).operands[1].id, 'R-01')
  } finally {
    globalThis.fetch = originalFetch
    await server.close()
  }
})

test('权威草稿写入失败返回错误，不伪造成功或修改入参', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  const originalFetch = globalThis.fetch
  try {
    const domain = await server.ssrLoadModule('/src/features/platform/relationDraft.ts')
    const { setActorId } = await server.ssrLoadModule('/src/api/client.ts')
    setActorId('ra')
    globalThis.fetch = async () => new Response(JSON.stringify({
      error: {
        code: 'VALIDATION_FAILED',
        message: '关系结构不合法',
        correlationId: 'c-1',
        details: [],
      },
    }), { status: 422, headers: { 'Content-Type': 'application/json' } })
    const draft = {
      draftId: 'd_ad1', workId: 'w', ownerId: 'ra', kind: 'RELATION',
      operation: 'ADJUDICATE_RELATION', submitted: false, boundPRev: 'p1',
      etag: '"0"', revision: 0, graphRevision: 1, graphDirty: true,
      graphRefreshedRevision: null, graphReviewedRevision: null, graphReviewedBy: null,
      relations: [],
    }
    const root = domain.parseSignature({ type: 'S', operands: ['P1', 'P2'] })
    await assert.rejects(
      domain.addSignatureToDraft({ workId: 'w', actorId: 'ra', pRev: 'p1', draft, root }),
      /关系结构不合法/,
    )
    assert.equal(draft.etag, '"0"')
    assert.equal(draft.relations.length, 0)
    await assert.rejects(
      domain.addSignatureToDraft({ workId: 'w', actorId: 'other', pRev: 'p1', draft, root }),
      /主体已改变/,
    )
  } finally {
    globalThis.fetch = originalFetch
    await server.close()
  }
})
