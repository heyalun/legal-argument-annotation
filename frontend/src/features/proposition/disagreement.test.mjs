import test, { after } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'

const server = await createServer({ server: { middlewareMode: true, hmr: false } })
after(() => server.close())
const { buildHeatMap, reviewQueue, reviewProgress, conflictFor, cellLabel } =
  await server.ssrLoadModule('/src/features/proposition/disagreement.ts')
const { candidatesFor, targetOf, toPayload } = await server.ssrLoadModule('/src/features/proposition/adjudication.ts')

const base = { workId: 'w', taskId: 't', docId: 'doc', dRev: 'D', gRev: 'G', cRev: 'C' }
const source = {
  ...base, reasoningText: '同一句。同一句。📄一。末一句。', permissions: { adjudicateProposition: true },
  coordinateBasis: 'REASONING_LOCAL', cutUnits: [0, 4, 8, 12].map(start16 => ({ start16, end16: start16 + 4 })),
}
const label = 'LABEL_MISMATCH'
const edge = 'BOUNDARY_MISMATCH'
const order = 'ORDER_OR_OWNERSHIP_MISMATCH'
const mark = (n, code = 'SF', start16 = (n - 1) * 4, end16 = n * 4) =>
  ({ elementId: 'p' + n, displayNo: n, typeCode: code, start16, end16 })
function reportFor(arrays, compare = (left, right) => left.typeCode === right.typeCode ? [] : [label]) {
  const versions = arrays.map((elements, i) => ({ userId: 'u' + i, submissionId: 's' + i, elements }))
  const comparisons = versions.flatMap((a, i) => versions.slice(i + 1).map(b => {
    const n = Math.min(a.elements.length, b.elements.length)
    return {
      leftUserId: a.userId, rightUserId: b.userId,
      matches: a.elements.slice(0, n).map((left, j) => ({
        left, right: b.elements[j], differences: compare(left, b.elements[j]),
      })),
      unmatchedLeft: a.elements.slice(n), unmatchedRight: b.elements.slice(n),
    }
  }))
  return { ...base, round: 'PROPOSITION', current: true, reportId: 'official', submissionSetDigest: 'd', versions, comparisons }
}
const three = () => reportFor([
  [mark(1), mark(2, 'GF'), mark(3, 'GM-I'), mark(4)],
  [mark(1), mark(2, 'SM'), mark(3, 'GM-L')],
  [mark(1), mark(2, 'SM'), mark(3, 'GM-U')],
])
const saved = (items, extra = {}) => ({
  round: 'PROPOSITION', workId: 'w', reportId: 'official', submissionSetDigest: 'd', items,
  difficultIssues: [], handoverOpenIssues: [], ...extra,
})

test('按位置区分重复句，三方不同标签优先，同一版本同一未匹配要素只计一次', () => {
  const map = buildHeatMap(source, three())
  assert.deepEqual([map.users.length, map.different, map.multi, map.unmatched], [3, 2, 1, 1])
  assert.deepEqual(map.cells.map(cellLabel), ['一致', '标签不同', '多方分歧、标签不同', '未匹配要素'])
  assert.deepEqual(map.cells.map(c => c.impact), [0, 3, 3, 0])
  assert.deepEqual(reviewQueue(map, 'ALL', true).map(c => c.number), [3, 2, 4])
  assert.deepEqual(reviewQueue(map, 'ALL', false).map(c => c.number), [2, 3, 4])
  assert.deepEqual(reviewQueue(map, 'MULTI', false).map(c => c.number), [3])
  assert.deepEqual(reviewQueue(map, 'UNMATCHED_ELEMENT', true).map(c => c.number), [4])
  assert.equal(reviewQueue(map, label, true).length, 2)
  assert.equal(reviewQueue(map, edge, true).length, 0)
  assert.deepEqual(map.cells.map(c => c.number), [1, 2, 3, 4])
})

test('只采用报告差异码，跨句边界使用半开区间，两种差异均可回到原记录', () => {
  const report = reportFor([[mark(1, 'SF', 0, 8)], [mark(1)]], () => [edge, order])
  const map = buildHeatMap(source, report)
  assert.deepEqual(map.cells.map(c => c.impact), [4, 4, 0, 0])
  assert.equal(cellLabel(map.cells[2]), '无可比要素')
  const targets = candidatesFor(report, 'judge')
  assert.ok(targets.every(t => conflictFor(map.cells[1], t)))
  assert.ok(targets.every(t => !conflictFor(map.cells[2], t)))
  const items = [targets[0], targets[2]].map(t => ({ ...targetOf(t), method: 'REDRAW' }))
  assert.deepEqual([...reviewProgress(map, report, saved(items)).saved], [1, 2])
  assert.deepEqual(reviewQueue(buildHeatMap(source, reportFor([[mark(1)], [mark(1)]])), 'ALL', false), [])
})

test('同一分句内的不同要素分别有两种标签，不误判为多方分歧', () => {
  const side = (a, b) => [mark(1, a, 0, 2), mark(2, b, 2, 4)]
  const map = buildHeatMap(source, reportFor([side('SF','SM'), side('SF','GM-I'), side('GF','GM-I')]))
  assert.equal(map.multi, 0)
  assert.equal(map.different, 1)
})

test('缺权限、过期绑定、无效 UTF-16 位置或配对不全均不派生热力图', () => {
  const invalid = [
    r => { r.cRev = 'old' }, r => { delete r.gRev }, r => { r.workId = 'other' },
    r => { r.comparisons.pop() }, r => { r.comparisons[0] = r.comparisons[1] },
    r => { r.versions[0].elements[2].start16 = 9 }, r => { r.comparisons[0].unmatchedLeft = [] },
    r => { r.comparisons[0].matches[0].left = mark(1, 'SM') },
    r => { r.comparisons[0].matches[0].differences = ['UNKNOWN'] },
  ]
  for (const change of invalid) {
    const report = three()
    change(report)
    assert.equal(buildHeatMap(source, report), null)
  }
  assert.equal(buildHeatMap({ ...source, permissions: {} }, three()), null)
  assert.equal(buildHeatMap({ ...source, cutUnits: source.cutUnits.slice(1) }, three()), null)
  assert.equal(buildHeatMap(source, reportFor([[mark(1)]])), null)
})

test('进度只计入当前报告完整认定的项，未决及移交疑难会重新打开相应句子', () => {
  const report = three()
  const map = buildHeatMap(source, report)
  const cell = map.cells[1]
  const options = candidatesFor(report, 'judge').filter(c => c.sideUser === 'u0' && conflictFor(cell, c))
  const items = options.map(c => ({ ...targetOf(c), method: 'ADOPT_ANNOTATOR', sourceSubmissionId: c.submissionId }))
  assert.equal(items.length, 2)
  const result = (list, rest) => reviewProgress(map, report, saved(list, rest))
  const partial = result(items.slice(0, 1))
  assert.equal(partial.resolved.size, 1)
  assert.equal(partial.saved.size, 0)
  assert.deepEqual([...result(items).saved], [2])
  assert.equal(result(items, { reportId: 'other' }).saved.size, 0)
  assert.equal(result(items, { submissionSetDigest: 'outdated' }).saved.size, 0)
  assert.equal(result([{ ...items[0], sourceSubmissionId: 's2' }, items[1]]).saved.size, 0)
  const issue = { ...targetOf(options[1]), status: 'OPEN' }
  assert.equal(result(items, { difficultIssues: [issue] }).saved.size, 0)
  assert.equal(result(items, { handoverOpenIssues: [issue] }).saved.size, 0)
  assert.deepEqual([...result(items, { difficultIssues: [{ ...issue, status: 'RESOLVED' }] }).saved], [2])
  assert.ok(candidatesFor(report, 'u0').filter(c => conflictFor(cell, c)).every(c => c.blocked))
  const payload = toPayload('official', [{ ...items[0], chosenSide: 'u0', reason: '理由', guideClauses: ['4.1'] }], [])
  assert.ok(!('chosenSide' in payload.items[0]))
})

test('不同版本复用局部 ID 时，来源不明的重标不能一次完成两个不同的差异', () => {
  const a = mark(1), b = mark(2)
  const report = reportFor([[a, b], [{...a, elementId: 'p2', typeCode: 'SM'}, {...b, elementId: 'p1', typeCode: 'SM'}]])
  const map = buildHeatMap(source, report)
  const item = { ...targetOf(candidatesFor(report, 'judge')[0]), method: 'REDRAW' }
  assert.equal(reviewProgress(map, report, saved([item])).saved.size, 0)
  const adopt = { ...item, method: 'ADOPT_ANNOTATOR', sourceSubmissionId: 's1' }
  assert.deepEqual([...reviewProgress(map, report, saved([adopt])).saved], [2])
})
