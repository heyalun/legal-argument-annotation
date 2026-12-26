// 从 frontend 目录运行：node --test src/features/platform/__tests__/learningGrantWatch.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'

function version(exampleId, rRev = 'R-01') {
  return {
    exampleId,
    standardSetId: 'demo_standard_set',
    sRev: 'sRev_1',
    docId: 'doc_demo_01',
    dRev: 'dRev_1',
    gRev: 'gRev-v1.2',
    cRev: 'cRev_1',
    pRev: 'pRev_1',
    rRev,
  }
}

test('授权指纹随可见示例集合变化而变，对响应顺序稳定', async () => {
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { learningGrantFingerprint } = await server.ssrLoadModule(
      '/src/features/platform/pages/learningGrantWatch.ts',
    )
    const a = { version: version('ex_a') }
    const b = { version: version('ex_b') }
    const ab = learningGrantFingerprint([a, b])
    assert.equal(learningGrantFingerprint([b, a]), ab)
    assert.notEqual(learningGrantFingerprint([a]), ab)
    assert.notEqual(learningGrantFingerprint([{ version: version('ex_a', 'R-02') }]), learningGrantFingerprint([a]))
    assert.equal(learningGrantFingerprint([]), '[]')
    assert.equal(learningGrantFingerprint([{ version: { exampleId: 'missing-fields' } }]), '')
    assert.equal(learningGrantFingerprint([{ version: null }]), '')
  } finally {
    await server.close()
  }
})

test('授权指纹请求使用当前主体与 no-store，撤销后可见集合清空', async () => {
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { fetchLearningGrantFingerprint, learningGrantFingerprint } =
      await server.ssrLoadModule('/src/features/platform/pages/learningGrantWatch.ts')
    const calls = []
    const okFetch = async (url, init) => {
      calls.push({ url, init })
      return new Response(JSON.stringify([{ version: version('ex_a'), title: '示例', count: 2 }]), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      })
    }
    const controller = new AbortController()
    const fingerprint = await fetchLearningGrantFingerprint(
      'gRev-v1.2',
      'u_student',
      controller.signal,
      okFetch,
    )
    assert.equal(fingerprint, learningGrantFingerprint([{ version: version('ex_a') }]))
    assert.equal(
      calls[0].url,
      '/api/v1/teaching/learning/examples?gRev=gRev-v1.2',
    )
    assert.equal(calls[0].init.cache, 'no-store')
    assert.equal(calls[0].init.headers['X-Actor-Id'], 'u_student')
    assert.equal(calls[0].init.headers.Accept, 'application/json')
    assert.equal(calls[0].init.signal, controller.signal)

    for (const status of [401, 403, 404]) {
      const denied = await fetchLearningGrantFingerprint(
        'gRev-v1.2',
        'u_student',
        new AbortController().signal,
        async () => new Response('{"error":"NOT_VISIBLE"}', { status }),
      )
      assert.equal(denied, '[]')
    }

    for (const failing of [
      async () => new Response('', { status: 500 }),
      async () => {
        throw new Error('network down')
      },
      async () => new Response('not-json', { status: 200 }),
      async () =>
        new Response(JSON.stringify([{ title: '缺少版本' }]), {
          status: 200,
          headers: { 'content-type': 'application/json' },
        }),
    ]) {
      assert.equal(
        await fetchLearningGrantFingerprint(
          'gRev-v1.2',
          'u_student',
          new AbortController().signal,
          failing,
        ),
        null,
      )
    }
  } finally {
    await server.close()
  }
})

test('已取消的授权指纹请求不返回可用结果，迟到响应不会覆盖当前状态', async () => {
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { fetchLearningGrantFingerprint } =
      await server.ssrLoadModule('/src/features/platform/pages/learningGrantWatch.ts')
    const controller = new AbortController()
    let release
    const gate = new Promise((resolve) => {
      release = resolve
    })
    const pending = fetchLearningGrantFingerprint(
      'gRev-v1.2',
      'u_student',
      controller.signal,
      async () => {
        await gate
        return new Response(JSON.stringify([{ version: version('ex_a') }]), {
          status: 200,
          headers: { 'content-type': 'application/json' },
        })
      },
    )
    controller.abort()
    release()
    assert.equal(await pending, null)
  } finally {
    await server.close()
  }
})
