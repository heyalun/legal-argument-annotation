import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { createServer } from 'vite'

function installWindow() {
  const store = new Map()
  const prev = globalThis.window
  globalThis.window = {
    localStorage: {
      getItem: (key) => (store.has(key) ? store.get(key) : null),
      setItem: (key, value) => store.set(key, String(value)),
      removeItem: (key) => store.delete(key),
    },
  }
  return () => {
    if (prev === undefined) delete globalThis.window
    else globalThis.window = prev
  }
}

function buildReport(raw) {
  const binding = {
    ...raw.lanes[0].renderInput.meta,
    docId: 'doc',
    taskId: 'task',
    cRev: 'c',
    submissionSetDigest: 'digest',
    reportId: 'report',
  }
  const lanes = raw.lanes.map((lane, index) => {
    const renderInput = structuredClone(lane.renderInput)
    const layout = structuredClone(lane.layout)
    renderInput.meta.preview = true
    layout.preview = true
    return {
      ...lane,
      userId: `ann${index}`,
      draftId: `d${index}`,
      revision: 1,
      submissionId: `s${index}`,
      docId: 'doc',
      cRev: 'c',
      renderInput,
      layout,
    }
  })
  const versions = lanes.map(({ userId, draftId, revision, submissionId, renderInput }) => ({
    userId,
    draftId,
    revision,
    submissionId,
    relations: renderInput.nodes
      .filter((node) => node.kind === 'RELATION')
      .map((node) => ({
        relationId: node.id,
        expression: node.expression,
        signature: { type: node.expression[0], operands: [node.expression] },
      })),
  }))
  const [a, b] = versions.map((version) => version.relations)
  return {
    ...binding,
    round: 'RELATION',
    current: true,
    algorithmVersion: raw.algorithmVersion,
    versions,
    comparisons: [
      {
        leftUserId: 'ann0',
        rightUserId: 'ann1',
        leftDraftId: 'd0',
        rightDraftId: 'd1',
        differences: [
          { code: 'DIRECTION_OR_TARGET_MISMATCH', left: a[1], right: b[1] },
          { code: 'RELATION_TYPE_MISMATCH', left: a[3], right: b[3] },
          { code: 'RELATION_MISSING_OR_EXTRA', left: null, right: b[4] },
        ],
      },
    ],
    presence: [
      {
        signature: b[4].signature,
        presentVersionIds: ['ann1'],
        absentVersionIds: ['ann0'],
        majorityPresent: null,
      },
    ],
    lanes,
  }
}

test('F8 平台宿主只注入最新 current=true 且版本/摘要/布局一致的授权对照', async () => {
  const restore = installWindow()
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { selectAuthorizedComparison, loadAuthorizedComparison, canReadAuthorizedComparison } =
      await server.ssrLoadModule('/src/features/platform/authorizedComparison.ts')
    assert.equal(canReadAuthorizedComparison(null), false)
    assert.equal(canReadAuthorizedComparison({ ra: false }), false)
    assert.equal(canReadAuthorizedComparison({ ra: true }), true)
    const { setActorId } = await server.ssrLoadModule('/src/api/client.ts')
    const raw = JSON.parse(
      await readFile(
        new URL('../../relation-render/graph/__fixtures__/comparison.sample.json', import.meta.url),
        'utf8',
      ),
    )
    const workId = raw.lanes[0].renderInput.meta.workId
    const report = buildReport(raw)
    const older = { ...report, reportId: 'report-old', current: true }
    const latest = { ...report, reportId: 'report-latest', current: true }
    const list = { workId, round: 'RELATION', reports: [older, latest], total: 2 }

    const selected = selectAuthorizedComparison(list, 'actor', workId)
    assert.ok(selected)
    assert.equal(selected.report.reportId, 'report-latest')
    assert.equal(selected.binding.submissionSetDigest, 'digest')
    assert.deepEqual(
      selected.lanes.map((lane) => lane.versionId),
      ['u_a', 'u_b'],
    )

    assert.equal(selectAuthorizedComparison(list, 'actor', 'w_other'), null)
    assert.equal(
      selectAuthorizedComparison(
        { ...list, reports: [report, { ...report, reportId: 'old', current: false }] },
        'actor',
        workId,
      ).report.reportId,
      'report',
    )
    assert.equal(
      selectAuthorizedComparison({ ...list, reports: [{ ...report, current: false }] }, 'actor', workId),
      null,
    )
    assert.equal(
      selectAuthorizedComparison({ ...list, reports: [{ ...report, round: 'PROPOSITION' }] }, 'actor', workId),
      null,
    )
    assert.equal(
      selectAuthorizedComparison({ ...list, reports: [{ ...report, lanes: undefined }] }, 'actor', workId),
      null,
    )
    const badDigest = structuredClone(report)
    badDigest.lanes[0].cRev = 'old'
    assert.equal(selectAuthorizedComparison({ ...list, reports: [badDigest] }, 'actor', workId), null)
    const badRender = structuredClone(report)
    badRender.lanes[1].renderInput.meta.pRev = 'pRev-OLD'
    assert.equal(selectAuthorizedComparison({ ...list, reports: [badRender] }, 'actor', workId), null)
    const badLayout = structuredClone(report)
    badLayout.lanes[0].layout.exportReady = true
    assert.equal(selectAuthorizedComparison({ ...list, reports: [badLayout] }, 'actor', workId), null)
    const badRelation = structuredClone(report)
    badRelation.lanes[0].renderInput.nodes.find((node) => node.kind === 'RELATION').expression =
      'S(p9, p8)'
    assert.equal(selectAuthorizedComparison({ ...list, reports: [badRelation] }, 'actor', workId), null)
    assert.equal(selectAuthorizedComparison(null, 'actor', workId), null)

    const originalFetch = globalThis.fetch
    const calls = []
    setActorId('actor')
    globalThis.fetch = async (url, init) => {
      calls.push({ url, init })
      return {
        ok: true,
        status: 200,
        headers: { get: () => 'application/json' },
        async text() {
          return JSON.stringify(list)
        },
      }
    }
    try {
      const ready = await loadAuthorizedComparison({ workId, requestActor: 'actor' })
      assert.equal(ready.kind, 'ready')
      assert.equal(
        calls[0].url,
        `/api/v1/annotation/works/${encodeURIComponent(workId)}/relation-compare-reports`,
      )
      assert.equal(calls[0].init.method, 'GET')
      assert.equal(calls[0].init.headers['X-Actor-Id'], 'actor')

      globalThis.fetch = async () => ({
        ok: false,
        status: 403,
        headers: { get: () => 'application/json' },
        async text() {
          return JSON.stringify({ error: { code: 'SCOPE_DENIED', message: 'denied' } })
        },
      })
      const denied = await loadAuthorizedComparison({ workId, requestActor: 'actor' })
      assert.equal(denied.kind, 'unavailable')

      let resolveFetch
      globalThis.fetch = () =>
        new Promise((resolve) => {
          resolveFetch = resolve
        })
      const pending = loadAuthorizedComparison({ workId, requestActor: 'actor' })
      setActorId('other-actor')
      resolveFetch({
        ok: true,
        status: 200,
        headers: { get: () => 'application/json' },
        async text() {
          return JSON.stringify(list)
        },
      })
      assert.equal((await pending).kind, 'stale')
    } finally {
      globalThis.fetch = originalFetch
    }
  } finally {
    await server.close()
    restore()
  }
})
