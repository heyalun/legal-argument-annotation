import test from 'node:test'
import assert from 'node:assert/strict'

function createStorage() {
  const data = new Map()
  return {
    getItem(key) {
      return data.has(key) ? data.get(key) : null
    },
    setItem(key, value) {
      data.set(key, String(value))
    },
    removeItem(key) {
      data.delete(key)
    },
    clear() {
      data.clear()
    },
  }
}

function jsonResponse(status, payload) {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: (name) => (name.toLowerCase() === 'content-type' ? 'application/json' : null) },
    text: async () => JSON.stringify(payload),
  }
}

const storage = createStorage()
globalThis.window = { localStorage: storage }

const { setActorId } = await import('../../../api/client.ts')
const { submitWorkflowAction, submitDraftAction } = await import('../workflowActions.ts')

test('提交草稿先用草稿 ETag 取最新、再以其作为 If-Match 提交（不使用工作项 ETag）', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_ann_rel')
  const calls = []
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init })
    if (url === '/api/v1/annotation/works/w_1/drafts/d_rel_1') {
      return jsonResponse(200, { draftId: 'd_rel_1', etag: '"draft-7"', graphRevision: 2 })
    }
    if (url === '/api/v1/annotation/works/w_1/submissions') {
      return jsonResponse(200, { submissionId: 'sub_1', draftId: 'd_rel_1' })
    }
    throw new Error(`unexpected url ${url}`)
  }
  try {
    const outcome = await submitDraftAction({
      workId: 'w_1',
      draftId: 'd_rel_1',
      body: { graphRevision: 2, noRelationConfirmed: true },
      requestActor: 'u_ann_rel',
    })
    assert.equal(outcome.kind, 'success')
    assert.equal(calls.length, 2)
    assert.equal(calls[0].url, '/api/v1/annotation/works/w_1/drafts/d_rel_1')
    assert.equal(calls[0].init.method, 'GET')
    assert.equal(calls[0].init.headers['If-Match'], undefined)
    assert.equal(calls[1].url, '/api/v1/annotation/works/w_1/submissions')
    assert.equal(calls[1].init.method, 'POST')
    assert.equal(calls[1].init.headers['If-Match'], '"draft-7"')
    assert.notEqual(calls[1].init.headers['If-Match'], '"work-2"')
    assert.equal(calls[1].init.headers['X-Actor-Id'], 'u_ann_rel')
    assert.ok(calls[1].init.headers['Idempotency-Key'])
    assert.deepEqual(JSON.parse(calls[1].init.body), {
      draftId: 'd_rel_1',
      graphRevision: 2,
      noRelationConfirmed: true,
    })
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('草稿 GET 与提交 POST 之间切主体：不发送旧主体提交并返回 stale', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_ann_rel')
  const calls = []
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init })
    if (url === '/api/v1/annotation/works/w_1/drafts/d_rel_1') {
      setActorId('u_other')
      return jsonResponse(200, { draftId: 'd_rel_1', etag: '"draft-1"' })
    }
    throw new Error(`unexpected url ${url}`)
  }
  try {
    const outcome = await submitDraftAction({
      workId: 'w_1',
      draftId: 'd_rel_1',
      requestActor: 'u_ann_rel',
    })
    assert.deepEqual(outcome, { kind: 'stale' })
    assert.equal(calls.length, 1)
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('草稿提交在途响应丢失原主体：返回 stale 而非报错', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_ann_rel')
  let resolveSubmit
  globalThis.fetch = async (url) => {
    if (url.endsWith('/drafts/d_rel_1')) {
      return jsonResponse(200, { draftId: 'd_rel_1', etag: '"draft-2"' })
    }
    return new Promise((resolve) => {
      resolveSubmit = resolve
    })
  }
  try {
    const pending = submitDraftAction({
      workId: 'w_1',
      draftId: 'd_rel_1',
      requestActor: 'u_ann_rel',
    })
    await new Promise((resolve) => setTimeout(resolve, 0))
    setActorId('u_other')
    resolveSubmit(jsonResponse(200, { submissionId: 'sub_2' }))
    assert.deepEqual(await pending, { kind: 'stale' })
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('草稿响应缺 ETag 时不发起提交并返回 error；其他工作流命令仍只使用工作项 ETag', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_ann_rel')
  const calls = []
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init })
    if (url.endsWith('/drafts/d_rel_1')) {
      return jsonResponse(200, { draftId: 'd_rel_1' })
    }
    if (url.endsWith('/freeze')) {
      return jsonResponse(200, { workId: 'w_1', pRev: 'P-01' })
    }
    throw new Error(`unexpected url ${url}`)
  }
  try {
    const missing = await submitDraftAction({
      workId: 'w_1',
      draftId: 'd_rel_1',
      requestActor: 'u_ann_rel',
    })
    assert.equal(missing.kind, 'error')
    assert.equal(calls.length, 1)

    const freeze = await submitWorkflowAction({
      workId: 'w_1',
      etag: '"work-3"',
      path: 'freeze',
      body: { confirm: true },
      requestActor: 'u_ann_rel',
    })
    assert.equal(freeze.kind, 'success')
    assert.equal(calls[1].url, '/api/v1/annotation/works/w_1/freeze')
    assert.equal(calls[1].init.headers['If-Match'], '"work-3"')
  } finally {
    globalThis.fetch = originalFetch
  }
})
