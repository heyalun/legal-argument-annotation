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

const storage = createStorage()
globalThis.window = { localStorage: storage }

const {
  apiRequest,
  ApiError,
  authHeaders,
  clearSession,
  getActorId,
  getSessionToken,
  setSession,
} = await import('../../../api/client.ts')

function jsonResponse(status, payload) {
  const text = JSON.stringify(payload)
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: {
      get(name) {
        return String(name).toLowerCase() === 'content-type' ? 'application/json' : null
      },
    },
    async text() {
      return text
    },
  }
}

test('登录会话保存在本地并生成 Bearer 与操作人头', () => {
  clearSession()
  setSession('tok_abc', 'u_creator')
  assert.equal(getSessionToken(), 'tok_abc')
  assert.equal(getActorId(), 'u_creator')
  assert.deepEqual(authHeaders(), {
    Authorization: 'Bearer tok_abc',
    'X-Actor-Id': 'u_creator',
  })
  clearSession()
  assert.equal(getSessionToken(), '')
  assert.equal(getActorId(), '')
})

test('apiRequest 携带会话令牌，匿名请求不携带认证头', async () => {
  const originalFetch = globalThis.fetch
  const calls = []
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init })
    return jsonResponse(200, { ok: true })
  }
  try {
    clearSession()
    setSession('tok_abc', 'u_creator')
    await apiRequest('annotation/tasks')
    assert.equal(calls[0].init.headers.Authorization, 'Bearer tok_abc')
    assert.equal(calls[0].init.headers['X-Actor-Id'], 'u_creator')

    await apiRequest('auth/login', {
      method: 'POST',
      anonymous: true,
      body: { actorId: 'u_creator', password: 'x' },
    })
    assert.equal(calls[1].init.headers.Authorization, undefined)
    assert.equal(calls[1].init.headers['X-Actor-Id'], undefined)
  } finally {
    globalThis.fetch = originalFetch
    clearSession()
  }
})

test('会话过期返回 401 时清理本地登录态', async () => {
  const originalFetch = globalThis.fetch
  globalThis.fetch = async () =>
    jsonResponse(401, {
      error: { code: 'UNAUTHENTICATED', message: '未认证', correlationId: 'c1', details: [] },
    })
  try {
    clearSession()
    setSession('tok_expired', 'u_creator')
    await assert.rejects(
      () => apiRequest('annotation/tasks'),
      (error) => error instanceof ApiError && error.status === 401 && error.code === 'UNAUTHENTICATED',
    )
    assert.equal(getSessionToken(), '')
    assert.equal(getActorId(), '')
  } finally {
    globalThis.fetch = originalFetch
  }
})
