import test from 'node:test'
import assert from 'node:assert/strict'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'

function relation(relationId, type, operands) {
  return {
    relationId,
    expression: type + '(' + operands.join(', ') + ')',
    signature: { type, operands },
  }
}

function makeReport() {
  const support = relation('R-01', 'S', ['P1', 'P2'])
  const reverse = relation('R-01', 'S', ['P2', 'P1'])
  const oppose = relation('R-01', 'A', ['P1', 'P2'])
  const versions = [
    { userId: 'u1', draftId: 'd1', revision: 1, submissionId: 's1', relations: [support] },
    { userId: 'u2', draftId: 'd2', revision: 1, submissionId: 's2', relations: [reverse] },
    { userId: 'u3', draftId: 'd3', revision: 1, submissionId: 's3', relations: [oppose] },
  ]
  const pair = (left, right, differences) => ({
    leftUserId: versions[left].userId,
    leftDraftId: versions[left].draftId,
    rightUserId: versions[right].userId,
    rightDraftId: versions[right].draftId,
    differences,
  })
  return {
    reportId: 'rep-1',
    workId: 'w',
    taskId: 't',
    docId: 'doc',
    dRev: 'D',
    gRev: 'G',
    cRev: 'C',
    pRev: 'pRev-1',
    round: 'RELATION',
    current: true,
    submissionSetDigest: 'dig',
    versions,
    comparisons: [
      pair(0, 2, [{ code: 'RELATION_TYPE_MISMATCH', left: support, right: oppose }]),
      pair(0, 1, [{ code: 'DIRECTION_OR_TARGET_MISMATCH', left: support, right: reverse }]),
      pair(1, 2, [{ code: 'RELATION_TYPE_MISMATCH', left: reverse, right: oppose }]),
    ],
  }
}

test('关系分歧按冻结命题定位，复用关系编号不混淆版本、方向和未决项', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const { locate } = await server.ssrLoadModule('/src/features/relation-render/adjudication/model.ts')
    const { relationHotspots } = await server.ssrLoadModule('/src/features/platform/relationEvidence.ts')
    const { relationReview } = await server.ssrLoadModule('/src/features/platform/relationReview.ts')
    const { candidatesFor, targetOf } = await server.ssrLoadModule('/src/features/platform/relationAdjudication.ts')
    const report = makeReport()
    const rows = locate(report, report.reportId)
    const quotes = [1, 2, 10].map(n => ({ elementId: String(n), displayNo: n, text: '原文' + n }))
    const nested = { key: 'inner', left: relation('r2', 'A', ['RS2:P13:P10', 'P2']), right: null }
    const spots = relationHotspots([...rows, nested], quotes)
    assert.deepEqual(spots.map(s => [s.displayNo, s.rows.size]), [[1, 4], [2, 4], [10, 1]])
    assert.deepEqual(relationHotspots(rows, null), [])
    assert.deepEqual(relationHotspots([nested], quotes.slice(0, 2)), [])
    const candidates = candidatesFor(report, 'judge')
    const item = { ...targetOf(candidates[1]), method: 'ADOPT_ANNOTATOR', sourceSubmissionId: 's3' }
    const record = { workId: 'w', round: 'RELATION', reportId: 'rep-1', submissionSetDigest: 'dig',
      items: [item], difficultIssues: [], handoverOpenIssues: [] }
    const { optionsFor, isSaved } = relationReview(report, record, candidates)
    assert.deepEqual(optionsFor(rows[1]).map(c => c.sideUser), ['u1', 'u2'])
    assert.deepEqual(rows.map(isSaved), [true, false, false])
    assert.deepEqual(optionsFor({ ...rows[1], right: rows[1].left }), [])
    const old = { ...record, submissionSetDigest: 'old' }
    assert.equal(relationReview(report, old, candidates).isSaved(rows[0]), false)
    const open = { ...record, handoverOpenIssues: [{ ...targetOf(candidates[0]), status: 'OPEN' }] }
    assert.equal(relationReview(report, open, candidates).isSaved(rows[0]), false)
    assert.ok(relationReview(report, record, candidatesFor(report, 'u1')).optionsFor(rows[0]).every(c => c.blocked))
  } finally {
    await server.close()
  }
})

function makeContext(overrides = {}) {
  return {
    workId: 'w',
    taskId: 't',
    docId: 'doc',
    dRev: 'D',
    gRev: 'G',
    cRev: 'C',
    state: 'PENDING_RELATION_ADJUDICATION',
    archived: false,
    permissions: { adjudicateRelation: true },
    ...overrides,
  }
}

test('正式关系报告按影响度排名绑定报告、命题轮版本与提交集合摘要', async () => {
  const server = await createServer({ server: { middlewareMode: true }, optimizeDeps: { noDiscovery: true } })
  try {
    const { rankFormalRelationReport, acceptRelationRanking } = await server.ssrLoadModule(
      '/src/features/platform/relationImpact.ts',
    )
    const { locate } = await server.ssrLoadModule(
      '/src/features/relation-render/adjudication/model.ts',
    )
    const report = makeReport()
    const context = makeContext()
    const rows = locate(report, report.reportId)
    const ranked = rankFormalRelationReport(report, context)
    assert.ok(ranked)
    assert.equal(ranked.reportId, report.reportId)
    assert.equal(ranked.pRev, report.pRev)
    assert.equal(ranked.submissionSetDigest, report.submissionSetDigest)
    assert.equal(ranked.ranking.length, rows.length)
    assert.equal(new Set(ranked.ranking).size, rows.length)
    assert.deepEqual(new Set(ranked.ranking), new Set(rows.map((row) => row.key)))
    assert.equal(ranked.ranking[0], rows[1].key)

    for (const [label, mutate] of [
      ['非当前报告', (value) => { value.current = false }],
      ['非关系轮', (value) => { value.round = 'PROPOSITION' }],
      ['缺少命题轮版本', (value) => { value.pRev = '' }],
      ['缺少提交摘要', (value) => { value.submissionSetDigest = '' }],
      ['缺少报告标识', (value) => { value.reportId = '' }],
      ['任务不一致', (value) => { value.taskId = 'other' }],
      ['文书版本不一致', (value) => { value.dRev = 'D2' }],
      ['重复关系编号', (value) => { value.versions[0].relations.push({ ...value.versions[0].relations[0] }) }],
      ['缺少成对比较', (value) => { value.comparisons = value.comparisons.slice(1) }],
      ['版本不足两份', (value) => { value.versions = value.versions.slice(0, 1); value.comparisons = [] }],
    ]) {
      const broken = structuredClone(report)
      mutate(broken)
      assert.equal(rankFormalRelationReport(broken, context), null, label)
    }
    for (const [label, overrides] of [
      ['工作项不一致', { workId: 'other' }],
      ['文档不一致', { docId: 'other' }],
      ['指南版本不一致', { gRev: 'G2' }],
      ['切割版本不一致', { cRev: 'C2' }],
      ['阶段已切换', { state: 'PENDING_RELATION_ANNOTATION' }],
      ['归档工作项', { archived: true }],
    ]) {
      assert.equal(rankFormalRelationReport(report, makeContext(overrides)), null, label)
    }

    const snapshot = {
      reportId: 'rep-1',
      linked: true,
      work: { activePRev: 'pRev-1' },
      record: { submissionSetDigest: 'dig' },
      rows: rows.map((row) => ({ key: row.key })),
    }
    const ranking = {
      reportId: 'rep-1',
      pRev: 'pRev-1',
      submissionSetDigest: 'dig',
      ranking: rows.map((row) => row.key).reverse(),
    }
    assert.deepEqual(acceptRelationRanking(snapshot, ranking), ranking.ranking)
    for (const [label, nextSnapshot, nextRanking] of [
      ['无排名', snapshot, null],
      ['报告不一致', snapshot, { ...ranking, reportId: 'old' }],
      ['命题轮版本不一致', snapshot, { ...ranking, pRev: 'old' }],
      ['摘要不一致', snapshot, { ...ranking, submissionSetDigest: 'old' }],
      ['未绑定记录', { ...snapshot, linked: false }, ranking],
      ['未关联当前报告', { ...snapshot, reportId: undefined }, ranking],
      ['快照版本不一致', { ...snapshot, work: { activePRev: 'other' } }, ranking],
      ['排名不全', snapshot, { ...ranking, ranking: ranking.ranking.slice(1) }],
      ['排名重复', snapshot, { ...ranking, ranking: [...ranking.ranking.slice(1), ranking.ranking[1]] }],
      ['排名含旧键', snapshot, { ...ranking, ranking: ['old', ...ranking.ranking.slice(1)] }],
      ['快照行重复', { ...snapshot, rows: [{ key: rows[0].key }, { key: rows[0].key }] }, ranking],
    ]) {
      assert.equal(acceptRelationRanking(nextSnapshot, nextRanking), undefined, label)
    }
  } finally {
    await server.close()
  }
})

test('只读 Board 仅在完整排名匹配时按影响度显示，否则回退报告顺序', async () => {
  const server = await createServer({ server: { middlewareMode: true }, optimizeDeps: { noDiscovery: true } })
  try {
    const { Board } = await server.ssrLoadModule(
      '/src/features/relation-render/adjudication/WorkAdjudicationPage.tsx',
    )
    const { acceptRelationRanking } = await server.ssrLoadModule(
      '/src/features/platform/relationImpact.ts',
    )
    const rows = Array.from({ length: 51 }, (_, index) => {
      const value = relation('R-' + index, 'M', ['P1', 'P2'])
      return {
        key: 'k' + index,
        a: { userId: 'u1', relations: [value] },
        b: { userId: 'u2', relations: [] },
        left: value,
        right: null,
        code: 'RELATION_MISSING_OR_EXTRA',
        note: '',
      }
    })
    const snapshot = {
      work: {
        workId: 'w', taskId: 't', docId: 'doc', dRev: 'D', gRev: 'G', cRev: 'C',
        state: 'PENDING_RELATION_ADJUDICATION', activePRev: 'pRev-1', rRev: 'r1',
        relationSubmissionDigest: 'subdigest', etag: '"1"',
      },
      versions: [],
      rows,
      quotes: null,
      reportId: 'rep-1',
      cRev: 'C',
      linked: true,
      drafts: [],
      expired: 0,
      record: {
        workId: 'w', round: 'RELATION', adjudicatorId: 'ra', exists: true,
        reportId: 'rep-1', submissionSetDigest: 'dig',
        items: [], difficultIssues: [], handoverOpenIssues: [],
      },
    }
    const reversed = rows.map((row) => row.key).reverse()
    const accepted = acceptRelationRanking(snapshot, {
      reportId: 'rep-1', pRev: 'pRev-1', submissionSetDigest: 'dig', ranking: reversed,
    })
    const rankedHtml = renderToStaticMarkup(createElement(Board, { data: snapshot, ranking: accepted }))
    assert.ok(rankedHtml.includes('按影响度显示前 20 处'))
    assert.equal(rankedHtml.includes('未提供完整影响度排名'), false)
    assert.ok(rankedHtml.indexOf('R-50 /') < rankedHtml.indexOf('R-0 /'))

    const stale = acceptRelationRanking(snapshot, {
      reportId: 'rep-1', pRev: 'pRev-1', submissionSetDigest: 'dig', ranking: ['old', ...reversed.slice(1)],
    })
    assert.equal(stale, undefined)
    const fallbackHtml = renderToStaticMarkup(createElement(Board, { data: snapshot, ranking: stale }))
    assert.ok(fallbackHtml.includes('未提供完整影响度排名，按报告顺序显示前 20 处'))
    assert.ok(fallbackHtml.indexOf('R-0 /') < fallbackHtml.indexOf('R-50 /'))
  } finally {
    await server.close()
  }
})
