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

const { setActorId } = await import('../../../api/client.ts')
const { loadCompareReports, submitCompareAction } = await import('../compareActions.ts')
const {
  fetchExportFile,
  localExportName,
  suggestedDocumentName,
  localNameIssue,
  parseContentDispositionFilename,
  submitExportJob,
} = await import('../exportActions.ts')

test('整任务本地文件名区分格式、批次并保留分卷，单文书名称不变', () => {
  const job = { range: 'WHOLE_TASK', format: 'CSV', jobId: 'exp_400' }
  const name = '演示_R-01_TASK.zip'
  assert.equal(localExportName(name, job), '演示_R-01_TASK_CSV_exp_400.zip')
  assert.equal(localExportName(name, { ...job, format: 'PDF', jobId: 'exp_414' }), '演示_R-01_TASK_PDF_exp_414.zip')
  assert.equal(localExportName('任务_part02.zip', job), '任务_part02_CSV_exp_400.zip')
  assert.equal(localExportName(name, { ...job, range: 'SINGLE_DOCUMENT' }), name)
  assert.equal(localExportName('摘要.pdf', job), '摘要.pdf')
})

test('单文书下载时仅移除重复的完整案号，合法扩展名沿用原文件', () => {
  const doc = '(2026)苏0106民初9601号'
  assert.equal(suggestedDocumentName(doc+'_'+doc+'_R-01_DIAGRAM.svg',doc),doc+'_R-01_DIAGRAM.svg')
  assert.equal(suggestedDocumentName('原文_'+doc+'_R-01.svg',doc),'原文_'+doc+'_R-01.svg')
  assert.equal(suggestedDocumentName('文书_文书.json',doc),'文书_文书.json')
  assert.equal(localNameIssue('任务3·论证图示', '.svg'), '')
  for (const bad of ['../test', 'abc\\test', '', '  ', '案号:', 'NUL', 'a.', '是'.repeat(90)]) {
    assert.ok(localNameIssue(bad, '.svg'))
  }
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

function fileResponse({ text, filenameHeader, sha256, status = 200 }) {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: {
      get(name) {
        const lower = String(name).toLowerCase()
        if (lower === 'content-disposition') {
          return filenameHeader ?? null
        }
        if (lower === 'x-export-file-sha256') {
          return sha256 ?? null
        }
        if (lower === 'content-type') {
          return 'application/json'
        }
        return null
      },
    },
    async blob() {
      return new Blob([text], { type: 'application/json' })
    },
    async text() {
      return text
    },
  }
}

test('正式比对命令：只读 POST 不带幂等键，保存报告带幂等键与空对象请求体', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_adjudicator')
  const calls = []
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init })
    return jsonResponse(200, { workId: 'work 1', reportId: 'rep-1' })
  }
  try {
    const compared = await submitCompareAction({
      workId: 'work 1',
      round: 'PROPOSITION',
      action: 'compare',
      requestActor: 'u_adjudicator',
    })
    assert.equal(compared.kind, 'success')
    assert.deepEqual(compared.data, { workId: 'work 1', reportId: 'rep-1' })
    assert.equal(calls[0].url, '/api/v1/annotation/works/work%201/proposition-compare')
    assert.equal(calls[0].init.method, 'POST')
    assert.equal(calls[0].init.headers['X-Actor-Id'], 'u_adjudicator')
    assert.equal(calls[0].init.headers['Idempotency-Key'], undefined)
    assert.equal(calls[0].init.body, undefined)

    const saved = await submitCompareAction({
      workId: 'work 1',
      round: 'RELATION',
      action: 'save-report',
      requestActor: 'u_adjudicator',
    })
    assert.equal(saved.kind, 'success')
    assert.equal(calls[1].url, '/api/v1/annotation/works/work%201/relation-compare-reports')
    assert.equal(calls[1].init.method, 'POST')
    assert.ok(calls[1].init.headers['Idempotency-Key'])
    assert.deepEqual(JSON.parse(calls[1].init.body), {})

    const listed = await loadCompareReports({
      workId: 'work 1',
      round: 'PROPOSITION',
      requestActor: 'u_adjudicator',
    })
    assert.equal(listed.kind, 'success')
    assert.equal(calls[2].url, '/api/v1/annotation/works/work%201/proposition-compare-reports')
    assert.equal(calls[2].init.method, 'GET')
    assert.equal(calls[2].init.headers['X-Actor-Id'], 'u_adjudicator')
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('正式比对与报告读取：在途切主体时旧成功/失败回包均丢弃', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_creator')
  let resolveFetch
  globalThis.fetch = () =>
    new Promise((resolve) => {
      resolveFetch = resolve
    })
  try {
    const pendingCompare = submitCompareAction({
      workId: 'w_1',
      round: 'PROPOSITION',
      action: 'compare',
      requestActor: 'u_creator',
    })
    setActorId('u_stranger')
    resolveFetch(jsonResponse(200, { workId: 'w_1', warningCode: 'UNMATCHED_RATE_HIGH' }))
    assert.deepEqual(await pendingCompare, { kind: 'stale' })

    setActorId('u_creator')
    let resolveReports
    globalThis.fetch = () =>
      new Promise((resolve) => {
        resolveReports = resolve
      })
    const pendingReports = loadCompareReports({
      workId: 'w_1',
      round: 'RELATION',
      requestActor: 'u_creator',
    })
    setActorId('u_stranger')
    resolveReports(
      jsonResponse(409, { error: { code: 'STAGE_CLOSED', message: 'not relation adjudication' } }),
    )
    assert.deepEqual(await pendingReports, { kind: 'stale' })
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('发起导出作业：POST /annotation/exports 附带 workId 与 Idempotency-Key', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_exporter')
  const calls = []
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init })
    return jsonResponse(200, { jobId: 'job-1', status: 'COMPLETED', files: [] })
  }
  try {
    const outcome = await submitExportJob({
      workId: 'w_export',
      body: { range: 'SINGLE_DOCUMENT', format: 'JSON', contentItem: 'PROPOSITION_DATA' },
      requestActor: 'u_exporter',
    })
    assert.equal(outcome.kind, 'success')
    assert.equal(outcome.data.jobId, 'job-1')
    assert.equal(calls[0].url, '/api/v1/annotation/exports')
    assert.equal(calls[0].init.method, 'POST')
    assert.equal(calls[0].init.headers['X-Actor-Id'], 'u_exporter')
    assert.ok(calls[0].init.headers['Idempotency-Key'])
    assert.deepEqual(JSON.parse(calls[0].init.body), {
      range: 'SINGLE_DOCUMENT',
      format: 'JSON',
      contentItem: 'PROPOSITION_DATA',
      workId: 'w_export',
    })
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('发起导出作业：在途切主体时旧成功/失败回包均丢弃', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_creator')
  let resolveFetch
  globalThis.fetch = () =>
    new Promise((resolve) => {
      resolveFetch = resolve
    })
  try {
    const pendingSuccess = submitExportJob({
      workId: 'w_1',
      body: { format: 'PDF', contentItem: 'SUMMARY_REPORT' },
      requestActor: 'u_creator',
    })
    setActorId('u_stranger')
    resolveFetch(jsonResponse(200, { jobId: 'job-private', status: 'COMPLETED', files: [] }))
    assert.deepEqual(await pendingSuccess, { kind: 'stale' })

    setActorId('u_creator')
    let resolveFailure
    globalThis.fetch = () =>
      new Promise((resolve) => {
        resolveFailure = resolve
      })
    const pendingFailure = submitExportJob({
      workId: 'w_1',
      body: { format: 'PDF', contentItem: 'SUMMARY_REPORT' },
      requestActor: 'u_creator',
    })
    setActorId('u_stranger')
    resolveFailure(jsonResponse(409, { error: { code: 'STAGE_CLOSED', message: '未定稿' } }))
    assert.deepEqual(await pendingFailure, { kind: 'stale' })
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('下载导出分卷：解析附件文件名、SHA-256 与错误 JSON 映射', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_exporter')
  const calls = []
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init })
    if (calls.length === 1) {
      return fileResponse({
        text: '{"ok":true}',
        filenameHeader:
          "attachment; filename=\"part-1.json\"; filename*=UTF-8''%E5%AF%BC%E5%87%BA%E5%88%86%E5%8D%B7.json",
        sha256: 'abc123',
      })
    }
    return jsonResponse(403, {
      error: { code: 'PERMISSION_DENIED', message: '无权下载', details: [{ reason: 'EXPORT' }] },
    })
  }
  try {
    const ok = await fetchExportFile({
      jobId: 'job 1',
      part: '1',
      requestActor: 'u_exporter',
      fallbackFilename: 'fallback.json',
    })
    assert.equal(ok.kind, 'downloaded')
    assert.equal(ok.filename, '导出分卷.json')
    assert.equal(ok.sha256, 'abc123')
    assert.equal(await ok.blob.text(), '{"ok":true}')
    assert.equal(calls[0].url, '/api/v1/annotation/exports/job%201/files/1')
    assert.equal(calls[0].init.headers['X-Actor-Id'], 'u_exporter')

    const denied = await fetchExportFile({
      jobId: 'job 1',
      part: '1',
      requestActor: 'u_exporter',
    })
    assert.equal(denied.kind, 'error')
    assert.equal(denied.error.status, 403)
    assert.equal(denied.error.code, 'PERMISSION_DENIED')
    assert.equal(denied.error.message, '无权下载')
    assert.deepEqual(denied.error.details, [{ reason: 'EXPORT' }])

    assert.equal(
      parseContentDispositionFilename('attachment; filename="plain.json"'),
      'plain.json',
    )
    assert.equal(parseContentDispositionFilename(null), null)
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('下载导出分卷：在途切主体时旧成功/失败响应均丢弃', async () => {
  const originalFetch = globalThis.fetch
  storage.clear()
  setActorId('u_creator')
  let resolveFetch
  globalThis.fetch = () =>
    new Promise((resolve) => {
      resolveFetch = resolve
    })
  try {
    const pendingSuccess = fetchExportFile({
      jobId: 'job-1',
      part: '1',
      requestActor: 'u_creator',
      fallbackFilename: 'private.json',
    })
    setActorId('u_stranger')
    resolveFetch(
      fileResponse({
        text: '{"private":true}',
        filenameHeader: 'attachment; filename="private.json"',
        sha256: 'private-hash',
      }),
    )
    assert.deepEqual(await pendingSuccess, { kind: 'stale' })

    setActorId('u_creator')
    let resolveFailure
    globalThis.fetch = () =>
      new Promise((resolve) => {
        resolveFailure = resolve
      })
    const pendingFailure = fetchExportFile({
      jobId: 'job-1',
      part: '1',
      requestActor: 'u_creator',
    })
    setActorId('u_stranger')
    resolveFailure(jsonResponse(404, { error: { code: 'NOT_FOUND', message: 'missing' } }))
    assert.deepEqual(await pendingFailure, { kind: 'stale' })
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('保存分卷需回读文件，拒绝错误摘要和等长内容损坏', async () => {
  const { saveVerifiedExport } = await import('../exportActions.ts')
  setActorId('u_creator')
  const source = new Blob(['abc'])
  const sha = 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad'
  let opened = 0
  let saved
  const handle = {
    async createWritable() {
      opened++
      return {
        async write(blob) { saved = blob },
        async close() {},
      }
    },
    async getFile() { return new File([saved], 'sample.json') },
  }
  await assert.rejects(saveVerifiedExport(handle, source, 'u_creator', '0'.repeat(64)), /停止写入/)
  assert.equal(opened, 0)
  assert.deepEqual(await saveVerifiedExport(handle, source, 'u_creator', sha),
    { filename: 'sample.json', size: 3, sha256: sha })
  handle.getFile = async () => new File(['xyz'], 'sample.json')
  await assert.rejects(saveVerifiedExport(handle, source, 'u_creator', sha), /内容不一致/)
})

test('同一账号重登后旧会话不能提交文件写入', async () => {
  const { setSession, clearSession } = await import('../../../api/client.ts')
  const { saveVerifiedExport } = await import('../exportActions.ts')
  const events = []
  try {
    setSession('before', 'u_creator')
    const handle = { async createWritable() {
      return {
        async write() { events.push('write'); setSession('after', 'u_creator') },
        async abort() { events.push('abort') },
        async close() { events.push('close') },
      }
    } }
    assert.equal(await saveVerifiedExport(handle, new Blob(['abc']), 'u_creator'), null)
    assert.deepEqual(events, ['write', 'abort'])
  } finally {
    clearSession()
  }
})
