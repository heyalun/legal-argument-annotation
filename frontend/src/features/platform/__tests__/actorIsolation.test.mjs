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

const { getActorId, setActorId } = await import('../../../api/client.ts')
const { listRecentTasks, rememberTask } = await import('../recentTasks.ts')
const { actorScopedView, beginSameEntityReload } = await import('../actorScoped.ts')
const { submitCreateTask } = await import('../taskCreation.ts')
const { submitUpdateTask } = await import('../taskUpdate.ts')
const { submitWorkflowAction } = await import('../workflowActions.ts')

test('同浏览器切主体：私有任务名/ID 不在最近记录中跨主体泄漏', () => {
  setActorId('u_creator')
  rememberTask('t_private_1', 'Creator private task')
  assert.deepEqual(
    listRecentTasks().map((item) => item.taskId),
    ['t_private_1'],
  )
  assert.equal(listRecentTasks(new Set(['t_private_1'])).length, 1)

  // 切换未分配主体：历史为空，即使传入可见任务集合也不含旧任务
  setActorId('u_stranger')
  assert.deepEqual(listRecentTasks(), [])
  assert.deepEqual(listRecentTasks(new Set(['t_private_1'])), [])
  // 陌生主体只能写入自己的历史，不能看到创建者历史
  rememberTask('t_stranger_1', 'Stranger task')
  assert.deepEqual(
    listRecentTasks().map((item) => item.taskId),
    ['t_stranger_1'],
  )
  assert.deepEqual(
    listRecentTasks(new Set(['t_stranger_1'])).map((item) => item.taskId),
    ['t_stranger_1'],
  )

  // 清除主体：历史为空且不再记录
  setActorId('')
  assert.deepEqual(listRecentTasks(), [])
  rememberTask('t_anonymous', 'Anonymous task')
  assert.deepEqual(listRecentTasks(), [])

  // 切回创建者仍只看到自己的历史
  setActorId('u_creator')
  assert.equal(getActorId(), 'u_creator')
  assert.deepEqual(
    listRecentTasks().map((item) => item.taskId),
    ['t_private_1'],
  )
})

test('最近记录仅展示当前服务端授权可见的任务', () => {
  setActorId('u_visible')
  rememberTask('t_private_1', 'Private task')
  rememberTask('t_visible_2', 'Visible task')
  const visible = new Set(['t_visible_2'])
  assert.deepEqual(
    listRecentTasks(visible).map((item) => item.taskId),
    ['t_visible_2'],
  )
  // 撤权后任务不在服务端可见集合 → 隐藏
  assert.deepEqual(listRecentTasks(new Set()), [])
})

test('旧全局 la.recentTasks 缓存不迁入任何账户且被清除', () => {
  storage.setItem(
    'la.recentTasks',
    JSON.stringify([
      { taskId: 't_legacy_private', name: 'Legacy private task', openedAt: '2026-01-01T00:00:00Z' },
    ]),
  )
  setActorId('u_fresh')
  assert.deepEqual(listRecentTasks(), [])
  assert.equal(storage.getItem('la.recentTasks'), null)
})

test('切换 actor 时立即隐藏上一主体的任务列表/详情/通知数据（等待与完成期均不显示）', () => {
  const creatorTasksState = {
    actorId: 'u_creator',
    data: { tasks: [{ taskId: 't_private_1', name: 'Creator private task' }] },
    loading: false,
    error: null,
  }
  const creatorDetailState = {
    actorId: 'u_creator',
    data: { taskId: 't_private_1', name: 'Creator private task', works: ['w_1'] },
    loading: false,
    error: null,
  }
  const creatorNoticeState = {
    actorId: 'u_creator',
    data: { items: [{ notificationId: 'n_1', message: 'Creator private notice' }], total: 1 },
    loading: false,
    error: null,
  }

  // 切换主体但新请求尚未完成：旧数据立即清空并进入加载态
  const strangerLoadingTasks = actorScopedView('u_stranger', creatorTasksState, { tasks: [] })
  assert.deepEqual(strangerLoadingTasks.data, { tasks: [] })
  assert.equal(strangerLoadingTasks.loading, true)
  assert.equal(strangerLoadingTasks.error, null)

  const strangerLoadingDetail = actorScopedView('u_stranger', creatorDetailState, null)
  assert.equal(strangerLoadingDetail.data, null)
  assert.equal(strangerLoadingDetail.loading, true)

  const strangerLoadingNotice = actorScopedView('u_stranger', creatorNoticeState, {
    items: [],
    total: 0,
  })
  assert.deepEqual(strangerLoadingNotice.data, { items: [], total: 0 })

  // 新请求完成后：只显示新主体结果（空列表/404 错误），不含旧任务名/ID/内容
  const strangerDoneTasks = actorScopedView(
    'u_stranger',
    { actorId: 'u_stranger', data: { tasks: [] }, loading: false, error: null },
    { tasks: [] },
  )
  assert.deepEqual(strangerDoneTasks.data, { tasks: [] })
  assert.equal(strangerDoneTasks.loading, false)

  const strangerNotFound = actorScopedView(
    'u_stranger',
    { actorId: 'u_stranger', data: null, loading: false, error: new Error('HTTP 404') },
    null,
  )
  assert.equal(strangerNotFound.data, null)
  assert.ok(strangerNotFound.error instanceof Error)
  assert.ok(!JSON.stringify(strangerLoadingDetail).includes('t_private_1'))
  assert.ok(!JSON.stringify(strangerLoadingTasks).includes('Creator private task'))
  assert.ok(!JSON.stringify(strangerLoadingNotice).includes('Creator private notice'))
  assert.ok(!JSON.stringify(strangerNotFound).includes('Creator private task'))

  // 清除主体：同样隐藏上一主体数据
  const clearedDetail = actorScopedView('', { ...strangerNotFound, actorId: 'u_stranger' }, null)
  assert.equal(clearedDetail.data, null)
  assert.equal(clearedDetail.loading, true)
  assert.equal(clearedDetail.error, null)
})


test('同主体刷新同一工作项保留已加载数据；换主体或换工作项清空数据', () => {
  const work = { workId: 'w_1', state: 'PENDING_CUT', etag: '"2"' }
  const loaded = { actorId: 'u_creator', data: work, loading: false, error: null }

  const reloading = beginSameEntityReload(loaded, 'u_creator', (data) => data.workId === 'w_1')
  assert.equal(reloading.data, work)
  assert.equal(reloading.loading, true)
  assert.equal(reloading.error, null)

  const switchedActor = beginSameEntityReload(loaded, 'u_other', (data) => data.workId === 'w_1')
  assert.equal(switchedActor.data, null)
  assert.equal(switchedActor.actorId, 'u_other')
  assert.equal(switchedActor.loading, true)

  const switchedWork = beginSameEntityReload(loaded, 'u_creator', (data) => data.workId === 'w_2')
  assert.equal(switchedWork.data, null)
  assert.equal(switchedWork.loading, true)
})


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

test('创建任务在途切主体：旧成功回包不导航、不写入新主体最近记录', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_creator')
  const calls = []
  let resolveFetch
  globalThis.fetch = (url, init) => {
    calls.push({ url, init })
    return new Promise((resolve) => {
      resolveFetch = resolve
    })
  }
  try {
    const navigations = []
    const pending = submitCreateTask({
      requestActor: 'u_creator',
      payload: { name: 'Creator private task' },
      taskName: 'Creator private task',
      navigate: (path) => navigations.push(path),
    })
    assert.equal(calls.length, 1)
    assert.equal(calls[0].init.headers['X-Actor-Id'], 'u_creator')
    assert.ok(calls[0].init.headers['Idempotency-Key'])

    setActorId('u_stranger')
    resolveFetch(jsonResponse(200, { taskId: 't_private_new', taskStatus: 'DRAFT' }))
    const result = await pending
    assert.deepEqual(result, { kind: 'stale' })
    assert.deepEqual(navigations, [])
    assert.deepEqual(listRecentTasks(), [])
    assert.equal(storage.getItem('la.recentTasks:u_stranger'), null)

    setActorId('u_creator')
    assert.deepEqual(listRecentTasks(), [])
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('创建任务在途切主体：旧失败回包不展示错误、不污染历史', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_creator')
  let resolveFetch
  globalThis.fetch = () =>
    new Promise((resolve) => {
      resolveFetch = resolve
    })
  try {
    const navigations = []
    const pending = submitCreateTask({
      requestActor: 'u_creator',
      payload: { name: 'Creator failing task' },
      taskName: 'Creator failing task',
      navigate: (path) => navigations.push(path),
    })
    setActorId('u_stranger')
    resolveFetch(jsonResponse(500, { error: { code: 'INTERNAL_ERROR', message: 'boom' } }))
    const result = await pending
    assert.deepEqual(result, { kind: 'stale' })
    assert.deepEqual(navigations, [])
    assert.deepEqual(listRecentTasks(), [])
    assert.equal(storage.getItem('la.recentTasks:u_stranger'), null)

    setActorId('u_creator')
    assert.deepEqual(listRecentTasks(), [])
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('工作项流程命令在途切主体：旧成功/失败回包均丢弃', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_creator')
  const calls = []
  let resolveFetch
  globalThis.fetch = (url, init) => {
    calls.push({ url, init })
    return new Promise((resolve) => {
      resolveFetch = resolve
    })
  }
  try {
    const pendingSuccess = submitWorkflowAction({
      workId: 'w_1',
      etag: '"2"',
      path: 'freeze',
      body: { confirm: true, submissionDigest: 'digest' },
      requestActor: 'u_creator',
    })
    assert.equal(calls.length, 1)
    assert.equal(calls[0].url, '/api/v1/annotation/works/w_1/freeze')
    assert.equal(calls[0].init.headers['X-Actor-Id'], 'u_creator')
    assert.equal(calls[0].init.headers['If-Match'], '"2"')
    assert.ok(calls[0].init.headers['Idempotency-Key'])

    setActorId('u_stranger')
    resolveFetch(jsonResponse(200, { workId: 'w_1', pRev: 'P-01' }))
    assert.deepEqual(await pendingSuccess, { kind: 'stale' })

    setActorId('u_creator')
    let resolveFailure
    globalThis.fetch = () =>
      new Promise((resolve) => {
        resolveFailure = resolve
      })
    const pendingFailure = submitWorkflowAction({
      workId: 'w_1',
      etag: '"2"',
      path: 'finalize',
      requestActor: 'u_creator',
    })
    setActorId('u_stranger')
    resolveFailure(jsonResponse(409, { error: { code: 'STAGE_CLOSED', message: 'closed' } }))
    assert.deepEqual(await pendingFailure, { kind: 'stale' })

    setActorId('u_creator')
    globalThis.fetch = async () => jsonResponse(200, { workId: 'w_1', state: 'FINALIZED' })
    const ok = await submitWorkflowAction({
      workId: 'w_1',
      etag: '"3"',
      path: 'finalize',
      requestActor: 'u_creator',
    })
    assert.equal(ok.kind, 'success')
    assert.deepEqual(ok.data, { workId: 'w_1', state: 'FINALIZED' })
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('任务草稿配置保存在途切主体：旧成功/失败回包均丢弃，同主体正常保存', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_creator')
  const calls = []
  let resolveFetch
  globalThis.fetch = (url, init) => {
    calls.push({ url, init })
    return new Promise((resolve) => {
      resolveFetch = resolve
    })
  }
  try {
    const pendingSuccess = submitUpdateTask({
      taskId: 't_1',
      etag: '"2"',
      payload: { name: 'Updated task', rounds: { proposition: { annotatorIds: [] } } },
      requestActor: 'u_creator',
    })
    assert.equal(calls.length, 1)
    assert.equal(calls[0].url, '/api/v1/annotation/tasks/t_1')
    assert.equal(calls[0].init.method, 'PUT')
    assert.equal(calls[0].init.headers['X-Actor-Id'], 'u_creator')
    assert.equal(calls[0].init.headers['If-Match'], '"2"')
    assert.ok(calls[0].init.headers['Idempotency-Key'])
    assert.deepEqual(JSON.parse(calls[0].init.body), {
      name: 'Updated task',
      rounds: { proposition: { annotatorIds: [] } },
    })

    setActorId('u_stranger')
    resolveFetch(jsonResponse(200, { taskId: 't_1', taskStatus: 'DRAFT', revision: 3, etag: '"3"' }))
    assert.deepEqual(await pendingSuccess, { kind: 'stale' })

    setActorId('u_creator')
    let resolveFailure
    globalThis.fetch = () =>
      new Promise((resolve) => {
        resolveFailure = resolve
      })
    const pendingFailure = submitUpdateTask({
      taskId: 't_1',
      etag: '"3"',
      payload: { name: 'Rejected task' },
      requestActor: 'u_creator',
    })
    setActorId('u_stranger')
    resolveFailure(jsonResponse(409, { error: { code: 'STAGE_CLOSED', message: 'closed' } }))
    assert.deepEqual(await pendingFailure, { kind: 'stale' })

    setActorId('u_creator')
    globalThis.fetch = async () =>
      jsonResponse(200, {
        taskId: 't_1',
        taskStatus: 'DRAFT',
        missingForPublish: ['至少选入 1 份有效文书'],
        revision: 4,
        etag: '"4"',
      })
    const ok = await submitUpdateTask({
      taskId: 't_1',
      etag: '"3"',
      payload: { name: 'Saved task' },
      requestActor: 'u_creator',
    })
    assert.equal(ok.kind, 'updated')
    assert.equal(ok.response.revision, 4)
    assert.equal(ok.response.etag, '"4"')
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('同主体创建任务保留正常导航、最近记录与错误返回', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_creator')
  let callCount = 0
  globalThis.fetch = async () => {
    callCount += 1
    if (callCount === 1) {
      return jsonResponse(200, { taskId: 't_own_1', taskStatus: 'DRAFT' })
    }
    return jsonResponse(500, { error: { code: 'INTERNAL_ERROR', message: 'boom' } })
  }
  try {
    const navigations = []
    const created = await submitCreateTask({
      requestActor: 'u_creator',
      payload: { name: 'Own task' },
      taskName: 'Own task',
      navigate: (path) => navigations.push(path),
    })
    assert.deepEqual(created, { kind: 'created', taskId: 't_own_1' })
    assert.deepEqual(navigations, ['/platform/tasks/t_own_1'])
    assert.deepEqual(
      listRecentTasks().map((item) => item.taskId),
      ['t_own_1'],
    )

    const failed = await submitCreateTask({
      requestActor: 'u_creator',
      payload: { name: 'Own failing task' },
      taskName: 'Own failing task',
      navigate: (path) => navigations.push(path),
    })
    assert.equal(failed.kind, 'error')
    assert.equal(failed.error.status, 500)
    assert.equal(failed.error.message, 'boom')
    assert.deepEqual(navigations, ['/platform/tasks/t_own_1'])
    assert.deepEqual(
      listRecentTasks().map((item) => item.taskId),
      ['t_own_1'],
    )
  } finally {
    globalThis.fetch = originalFetch
  }
})
