import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'

test('裁定认定来自真实差异，来源版本与兼任回避按参与人校验', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const domain = await server.ssrLoadModule('/src/features/proposition/adjudication.ts')
    const element = (id, type) => ({ elementId: id, typeCode: type, displayNo: 1, start16: 0, end16: 4 })
    const a = element('a-1', 'SF'), b = element('b-1', 'SM'), c = element('c-1', 'SM')
    const report = {
      reportId: 'report1', workId: 'w', taskId: 't', docId: 'doc', dRev: 'D', gRev: 'G', cRev: 'C',
      round: 'PROPOSITION', current: true, submissionSetDigest: 'digest',
      versions: [{ userId: 'alice', submissionId: 'sub-a', elements: [a] },
        { userId: 'bob', submissionId: 'sub-b', elements: [b] },
        { userId: 'carol', submissionId: 'sub-c', elements: [c] }],
      comparisons: [
        { leftUserId: 'alice', rightUserId: 'bob', matches: [{ left: a, right: b, differences: ['LABEL_MISMATCH'] }], unmatchedLeft: [], unmatchedRight: [] },
        { leftUserId: 'alice', rightUserId: 'carol', matches: [{ left: a, right: c, differences: ['LABEL_MISMATCH'] }], unmatchedLeft: [], unmatchedRight: [] },
        { leftUserId: 'bob', rightUserId: 'carol', matches: [{ left: b, right: c, differences: [] }], unmatchedLeft: [], unmatchedRight: [] },
      ],
    }
    const targets = domain.candidatesFor(report, 'adjudicator')
    assert.equal(targets.length, 4)
    const ownConflict = domain.candidatesFor(report, 'carol')
    assert.ok(ownConflict.filter(candidate => candidate.elementId === 'a-1').every(candidate => candidate.blocked))
    const chosen = targets.find(candidate => candidate.sideUser === 'alice' && candidate.versionUserIds.includes('bob'))
    const item = { ...domain.targetOf(chosen), method: 'ADOPT_ANNOTATOR',
      sourceSubmissionId: chosen.submissionId, guideClauses: [' 指南 '], reason: '理由' }
    const issue = { ...domain.targetOf(chosen), issueId: 'old-id', title: '疑难', description: '说明', status: 'OPEN', guideClauses: [] }
    const payload = domain.toPayload('report1', [item], [issue])
    assert.deepEqual(domain.payloadProblems(payload, targets), [])
    assert.ok(domain.payloadProblems({ ...payload, items: [{ ...item, sourceSubmissionId: 'sub-b' }] }, targets).length)
    assert.ok(domain.payloadProblems({ ...payload, difficultIssues: [{ ...issue, status: 'RESOLVED' }] }, targets).length)
    assert.equal(payload.difficultIssues[0].issueId, 'old-id')
    assert.deepEqual(payload.items[0].guideClauses, ['指南'])
    assert.equal(domain.toPayload('report1', [{ ...item, method: 'REDRAW' }], []).items[0].sourceSubmissionId, undefined)
    assert.equal(domain.candidatesFor({ ...report, comparisons: [report.comparisons[2]] }, 'adjudicator').length, 0)
  } finally { await server.close() }
})

test('真实认定记录 HTTP 适配：回读授权新裁定者、过滤过期报告、承接原 issueId 和 ETag 保存', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  const originalFetch = globalThis.fetch
  try {
    const domain = await server.ssrLoadModule('/src/features/proposition/adjudication.ts')
    const { setActorId } = await server.ssrLoadModule('/src/api/client.ts')
    setActorId('new-pa')
    const source = { workId: 'w', taskId: 't', docId: 'doc', dRev: 'D', gRev: 'G', cRev: 'C' }
    const issue = { targetKind: 'ELEMENT', elementId: 'a-1', differenceCode: 'LABEL_MISMATCH', versionUserIds: ['p1', 'p2'],
      issueId: 'adjq-old', title: '疑难', description: '原说明', status: 'OPEN', guideClauses: [], sourceAdjudicatorId: 'old-pa' }
    const empty = { workId: 'w', round: 'PROPOSITION', adjudicatorId: 'new-pa', exists: false, etag: '"0"', revision: 0,
      reportId: null, submissionSetDigest: null, items: [], difficultIssues: [], handoverOpenIssues: [issue], savedAt: null }
    const report = { ...source, round: 'PROPOSITION', reportId: 'new-report', current: true, versions: [], comparisons: [], submissionSetDigest: 'new-digest' }
    let responses = [empty, { workId: 'w', round: 'PROPOSITION', reports: [{ ...report, reportId: 'old-report', current: false }, report] }]
    const calls = []
    globalThis.fetch = async (url, init) => {
      calls.push({ url, init })
      return new Response(JSON.stringify(responses.shift()), { headers: { 'Content-Type': 'application/json' } })
    }
    const result = await domain.loadAdjudication(source, 'new-pa', () => true)
    assert.deepEqual(result.reports, [report])
    assert.equal(result.record.handoverOpenIssues[0].issueId, 'adjq-old')
    const body = domain.toPayload(report.reportId, [], [{ ...issue, status: 'RESOLVED', resolution: '专家确认', guideClauses: ['指南'] }])
    const saved = { ...empty, reportId: report.reportId, exists: true, revision: 1, etag: '"1"',
      difficultIssues: body.difficultIssues, handoverOpenIssues: [] }
    responses = [saved]
    assert.equal((await domain.saveAdjudication(source, 'new-pa', '"0"', 'stable-key', body)).revision, 1)
    const request = calls.at(-1).init
    assert.equal(request.method, 'PUT')
    assert.equal(request.headers['If-Match'], '"0"')
    assert.equal(request.headers['Idempotency-Key'], 'stable-key')
    assert.equal(request.headers['X-Actor-Id'], 'new-pa')
    const sent = JSON.parse(request.body)
    assert.equal(sent.difficultIssues[0].issueId, 'adjq-old')
    assert.equal(sent.difficultIssues[0].status, 'RESOLVED')
    assert.equal('sourceAdjudicatorId' in sent.difficultIssues[0], false)
    calls.length = 0
    responses = [empty]
    assert.equal(await domain.loadAdjudication(source, 'new-pa', () => false), null)
    assert.equal(calls.length, 1)
    responses = [{ ...empty, adjudicatorId: 'other' }]
    await assert.rejects(domain.loadAdjudication(source, 'new-pa', () => true), /身份/)
  } finally { globalThis.fetch = originalFetch; await server.close() }
})
