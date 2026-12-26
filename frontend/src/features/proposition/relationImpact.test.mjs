import assert from 'node:assert/strict'
import test from 'node:test'
import { differenceWindow, locate } from '../relation-render/adjudication/model.ts'
import { rankRelationDifferences } from './relationImpact.ts'

const binding = { reportId: 'report-7', pRev: 'P-01', submissionSetDigest: 'submissions-7' }
const direction = 'DIRECTION_OR_TARGET_MISMATCH'
const typeMismatch = 'RELATION_TYPE_MISMATCH'
const missing = 'RELATION_MISSING_OR_EXTRA'
const relation = (type, ...operands) => ({ signature: { type, operands } })
const row = (key, [a, b], code, left, right) => ({
  key, a: { userId: a }, b: { userId: b }, code, left, right,
})

test('同一规范差异按参与人去重，报告左右互换仍归同组，同分逐行保留报告顺序', () => {
  const support = relation('S', 'P1', 'P2')
  const opposite = relation('A', 'P1', 'P2')
  const group = relation('J', 'P3', 'P4')
  const rows = [
    row('swap', ['alice', 'bob'], direction, support, relation('S', 'P2', 'P1')),
    row('type-ab', ['alice', 'bob'], typeMismatch, support, opposite),
    row('one-side-ab', ['alice', 'bob'], missing, group, null),
    row('type-ca', ['carol', 'alice'], typeMismatch, opposite, support),
    row('one-side-da', ['dan', 'alice'], missing, null, relation('J', 'P4', 'P3')),
    row('type-dc', ['dan', 'carol'], typeMismatch, support, opposite),
  ]
  assert.deepEqual(rankRelationDifferences(binding, rows), {
    ...binding,
    ranking: ['swap', 'type-ab', 'type-ca', 'type-dc', 'one-side-ab', 'one-side-da'],
  })
  assert.equal(rows[2].key, 'one-side-ab')
})

test('方向交换计两处，单个目标或角色变动计一处，J/I 换序不计', () => {
  const authors = ['alice', 'bob']
  const rows = [
    row('same-I', authors, direction, relation('I', 'P1', 'P2'), relation('I', 'P2', 'P1')),
    row('target', authors, direction, relation('S', 'P1', 'P2'), relation('S', 'P1', 'P3')),
    row('role', authors, direction, relation('M', 'P1', 'P2'), relation('M', 'P3', 'P2')),
    row('same-J', authors, direction, relation('J', 'P1', 'P2'), relation('J', 'P2', 'P1')),
    row('kind', authors, typeMismatch, relation('S', 'P4', 'P5'), relation('A', 'P4', 'P5')),
    row('missing', authors, missing, null, relation('J', 'P6', 'P7')),
    row('members', authors, direction, relation('I', 'P2', 'P3'), relation('I', 'P3', 'P4')),
    row('M-swap', authors, direction, relation('M', 'P1', 'P2'), relation('M', 'P2', 'P1')),
  ]
  assert.deepEqual(rankRelationDifferences(binding, rows).ranking,
    ['M-swap', 'target', 'role', 'kind', 'missing', 'members', 'same-I', 'same-J'])
})

test('正式定位行原键完整可交给 Board，超过 50 条时保留高影响度前 20 条', () => {
  const extra = Array.from({ length: 50 }, (_, i) => ({
    ...relation('S', `P${i + 3}`, 'P2'), relationId: `extra-${i}`, expression: `S(p${i + 3},p2)`,
  }))
  const left = { ...relation('S', 'P1', 'P2'), relationId: 'R-01', expression: 'S(p1,p2)' }
  const right = { ...relation('S', 'P2', 'P1'), relationId: 'R-01', expression: 'S(p2,p1)' }
  const report = {
    ...binding, workId: 'work-7',
    versions: [
      { userId: 'alice', draftId: 'draft-a', revision: 1, submissionId: 'sub-a', relations: [...extra, left] },
      { userId: 'bob', draftId: 'draft-b', revision: 1, submissionId: 'sub-b', relations: [right] },
    ],
    comparisons: [{
      leftUserId: 'alice', rightUserId: 'bob', leftDraftId: 'draft-a', rightDraftId: 'draft-b',
      differences: [...extra.map(relation => ({ code: missing, left: relation, right: null })),
        { code: direction, left, right }],
    }],
    diagnostics: { notComparable: [{ reason: '上游不可比' }] },
  }
  const rows = locate(report, report.reportId)
  const result = rankRelationDifferences(report, rows)
  assert.deepEqual(new Set(result.ranking), new Set(rows.map(row => row.key)))
  const { ranked, primary, rest } = differenceWindow(rows, result.ranking)
  assert.ok(ranked)
  assert.deepEqual(primary, [rows.at(-1), ...rows.slice(0, 19)])
  assert.equal(rest.length, 31)
  assert.match(rows[0].note, /平票/)
  const otherRows = locate({ ...report, reportId: 'later-report' }, 'later-report')
  assert.equal(differenceWindow(otherRows, result.ranking).ranked, false)
})

test('没有差异返回空排名，缺少报告绑定或定位键重复时不返回排名', () => {
  const item = row('same-key', ['alice', 'bob'], missing, relation('S', 'P1', 'P2'), null)
  assert.deepEqual(rankRelationDifferences(binding, []), { ...binding, ranking: [] })
  assert.equal(rankRelationDifferences({ ...binding, submissionSetDigest: '' }, [item]), null)
  assert.equal(rankRelationDifferences(binding, [item, item]), null)
})
