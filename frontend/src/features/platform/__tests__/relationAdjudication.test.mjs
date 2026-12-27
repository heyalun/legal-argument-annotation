import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToReadableStream } from 'react-dom/server'

function sig(type, operands) {
  return { type, operands }
}

function relation(relationId, expression, type, operands) {
  return { relationId, expression, signature: sig(type, operands) }
}

function makeReport(overrides = {}) {
  const left = relation('R-01', 'S(P1, P2)', 'S', ['P1', 'P2'])
  const rightType = relation('R-02', 'A(P1, P2)', 'A', ['P1', 'P2'])
  const missing = relation('R-03', 'M(P1, P2)', 'M', ['P1', 'P2'])
  return {
    reportId: 'rel-report-1',
    workId: 'w',
    taskId: 't',
    docId: 'doc',
    dRev: 'D',
    gRev: 'G',
    cRev: 'C',
    pRev: 'pRev-1',
    round: 'RELATION',
    current: true,
    submissionSetDigest: 'digest',
    versions: [
      { userId: 'r1', draftId: 'dr1', revision: 1, submissionId: 'sub-r1', relations: [left, missing] },
      { userId: 'r2', draftId: 'dr2', revision: 1, submissionId: 'sub-r2', relations: [rightType] },
    ],
    comparisons: [
      {
        leftUserId: 'r1', leftDraftId: 'dr1', rightUserId: 'r2', rightDraftId: 'dr2',
        differences: [
          { code: 'RELATION_TYPE_MISMATCH', left, right: rightType },
          { code: 'RELATION_MISSING_OR_EXTRA', left: missing, right: null },
        ],
      },
    ],
    ...overrides,
  }
}

test('关系认定候选来自真实关系差异，签名定位、来源提交与兼任回避按参与版本校验', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const domain = await server.ssrLoadModule('/src/features/platform/relationAdjudication.ts')
    const report = makeReport()
    const candidates = domain.candidatesFor(report, 'ra')
    assert.equal(candidates.length, 3)
    const leftCandidate = candidates.find((candidate) =>
      candidate.differenceCode === 'RELATION_TYPE_MISMATCH' && candidate.sideUser === 'r1')
    const rightCandidate = candidates.find((candidate) =>
      candidate.differenceCode === 'RELATION_TYPE_MISMATCH' && candidate.sideUser === 'r2')
    const missingCandidate = candidates.find((candidate) =>
      candidate.differenceCode === 'RELATION_MISSING_OR_EXTRA')
    assert.ok(leftCandidate && rightCandidate && missingCandidate)
    assert.equal(leftCandidate.relationId, 'R-01')
    assert.deepEqual(leftCandidate.signature, sig('S', ['P1', 'P2']))
    assert.equal(leftCandidate.submissionId, 'sub-r1')
    assert.equal(rightCandidate.submissionId, 'sub-r2')
    assert.equal(missingCandidate.relationId, 'R-03')
    assert.equal(missingCandidate.sideUser, 'r1')

    const ownConflict = domain.candidatesFor(report, 'r2')
    assert.ok(ownConflict.filter((candidate) => candidate.differenceCode === 'RELATION_TYPE_MISMATCH')
      .every((candidate) => candidate.blocked))

    const chosen = leftCandidate
    const item = {
      ...domain.targetOf(chosen),
      method: 'ADOPT_ANNOTATOR',
      sourceSubmissionId: chosen.submissionId,
      guideClauses: [' 指南 §5.1.3 '],
      reason: ' 支持方向以 r1 为准 ',
    }
    const issue = {
      ...domain.targetOf(chosen),
      issueId: 'adjq-old',
      title: '疑难',
      description: '说明',
      status: 'OPEN',
      guideClauses: [],
    }
    const payload = domain.toPayload('rel-report-1', [item], [issue])
    assert.deepEqual(domain.payloadProblems(payload, candidates), [])
    assert.equal(payload.items[0].targetKind, 'RELATION')
    assert.equal(payload.items[0].relationId, 'R-01')
    assert.deepEqual(payload.items[0].signature, sig('S', ['P1', 'P2']))
    assert.deepEqual(payload.items[0].guideClauses, ['指南 §5.1.3'])
    assert.equal(payload.items[0].reason, '支持方向以 r1 为准')
    assert.equal(payload.difficultIssues[0].issueId, 'adjq-old')
    assert.equal(payload.difficultIssues[0].resolution, undefined)

    // 来源提交必须匹配目标版本；关系签名与缺失/多余目标均须真实命中
    assert.ok(domain.payloadProblems({
      ...payload,
      items: [{ ...item, sourceSubmissionId: 'sub-r2' }],
    }, candidates).length)
    assert.ok(domain.payloadProblems({
      ...payload,
      items: [{ ...item, sourceSubmissionId: 'sub-missing' }],
    }, candidates).length)
    assert.ok(domain.payloadProblems({
      ...payload,
      items: [{ ...item, signature: sig('S', ['P1', 'P9']) }],
    }, candidates).length)
    assert.equal(domain.toPayload('rel-report-1', [{ ...item, method: 'REDRAW' }], [])
      .items[0].sourceSubmissionId, undefined)
    assert.ok(domain.payloadProblems({
      ...payload,
      difficultIssues: [{ ...issue, status: 'RESOLVED' }],
    }, candidates).length)
    assert.deepEqual(domain.payloadProblems({
      ...payload,
      difficultIssues: [{
        ...issue,
        status: 'RESOLVED',
        resolution: '专家确认',
        guideClauses: ['指南 §5.1.3'],
      }],
    }, candidates), [])
  } finally {
    await server.close()
  }
})

test('关系认定记录 HTTP 适配：回读授权新裁定者、过滤过期报告、承接原 issueId 和 ETag 保存', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  const originalFetch = globalThis.fetch
  try {
    const domain = await server.ssrLoadModule('/src/features/platform/relationAdjudication.ts')
    const { setActorId } = await server.ssrLoadModule('/src/api/client.ts')
    setActorId('new-ra')
    const source = {
      workId: 'w',
      taskId: 't',
      docId: 'doc',
      dRev: 'D',
      gRev: 'G',
      cRev: 'C',
      state: 'PENDING_RELATION_ADJUDICATION',
      archived: false,
      permissions: { adjudicateRelation: true },
    }
    const issue = {
      targetKind: 'RELATION',
      relationId: 'R-01',
      signature: sig('S', ['P1', 'P2']),
      differenceCode: 'DIRECTION_OR_TARGET_MISMATCH',
      versionUserIds: ['r1', 'r2'],
      issueId: 'adjq-old',
      title: '疑难',
      description: '原说明',
      status: 'OPEN',
      guideClauses: [],
      sourceAdjudicatorId: 'old-ra',
      sourceRecordId: 'adr-old',
      sourceRevision: 1,
    }
    const empty = {
      workId: 'w',
      round: 'RELATION',
      adjudicatorId: 'new-ra',
      exists: false,
      etag: '"0"',
      revision: 0,
      reportId: null,
      submissionSetDigest: null,
      items: [],
      difficultIssues: [],
      handoverOpenIssues: [issue],
      savedAt: null,
    }
    const report = {
      ...source,
      round: 'RELATION',
      reportId: 'new-report',
      current: true,
      versions: [],
      comparisons: [],
      submissionSetDigest: 'new-digest',
    }
    let responses = [
      empty,
      {
        workId: 'w',
        round: 'RELATION',
        reports: [{ ...report, reportId: 'old-report', current: false }, report],
      },
    ]
    const calls = []
    globalThis.fetch = async (url, init) => {
      calls.push({ url, init })
      return new Response(JSON.stringify(responses.shift()), {
        headers: { 'Content-Type': 'application/json' },
      })
    }
    const result = await domain.loadRelationAdjudication(source, 'new-ra', () => true)
    assert.deepEqual(result.reports, [report])
    assert.equal(result.record.handoverOpenIssues[0].issueId, 'adjq-old')
    assert.equal(result.record.handoverOpenIssues[0].sourceAdjudicatorId, 'old-ra')
    assert.equal(calls[0].url, '/api/v1/annotation/works/w/adjudication-records/RELATION')
    assert.equal(calls[1].url, '/api/v1/annotation/works/w/relation-compare-reports')

    const body = domain.toPayload(report.reportId, [], [{
      ...issue,
      status: 'RESOLVED',
      resolution: '专家确认',
      guideClauses: ['指南 §5.1.3'],
    }])
    const saved = {
      ...empty,
      reportId: report.reportId,
      exists: true,
      revision: 1,
      etag: '"1"',
      difficultIssues: body.difficultIssues,
      handoverOpenIssues: [],
    }
    responses = [saved]
    assert.equal((await domain.saveRelationAdjudication(source, 'new-ra', '"0"', 'stable-key', body)).revision, 1)
    const request = calls.at(-1).init
    assert.equal(request.method, 'PUT')
    assert.equal(request.headers['If-Match'], '"0"')
    assert.equal(request.headers['Idempotency-Key'], 'stable-key')
    assert.equal(request.headers['X-Actor-Id'], 'new-ra')
    const sent = JSON.parse(request.body)
    assert.equal(sent.difficultIssues[0].issueId, 'adjq-old')
    assert.equal(sent.difficultIssues[0].status, 'RESOLVED')
    assert.equal(sent.difficultIssues[0].relationId, 'R-01')
    assert.equal('sourceAdjudicatorId' in sent.difficultIssues[0], false)
    assert.equal('sourceRecordId' in sent.difficultIssues[0], false)
    calls.length = 0
    responses = [empty]
    assert.equal(await domain.loadRelationAdjudication(source, 'new-ra', () => false), null)
    assert.equal(calls.length, 1)
    responses = [{ ...empty, adjudicatorId: 'other' }]
    await assert.rejects(domain.loadRelationAdjudication(source, 'new-ra', () => true), /身份/)
  } finally {
    globalThis.fetch = originalFetch
    await server.close()
  }
})

test('工作项路由挂载关系裁定与定稿页面', async () => {
  const prevWindow = globalThis.window
  globalThis.window = {
    location: { hash: '#/platform/works/w_demo_01/relation-adjudication', pathname: '/', search: '' },
    localStorage: { getItem: (key) => (key === 'la.sessionToken' ? 'test-session-token' : ''), setItem: () => {}, removeItem: () => {} },
    addEventListener: () => {},
    removeEventListener: () => {},
  }
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { default: App } = await server.ssrLoadModule('/src/App.tsx')
    const stream = await renderToReadableStream(createElement(App))
    await stream.allReady
    const html = await new Response(stream).text()
    assert.ok(html.includes('data-relation-adjudication-page="work"'))
    assert.ok(html.includes('data-work-id="w_demo_01"'))
    assert.equal(html.includes('页面占位'), false)
    const { WORK_SECTIONS } = await server.ssrLoadModule(
      '/src/features/platform/pages/WorkDetailPage.tsx',
    )
    const sectionDescriptions = Object.fromEntries(
      WORK_SECTIONS.map((section) => [section.suffix, section.description]),
    )
    assert.equal(sectionDescriptions['relation-adjudication'], '逐条认定差异并完成定稿')
  } finally {
    await server.close()
    if (prevWindow === undefined) delete globalThis.window
    else globalThis.window = prevWindow
  }
})
