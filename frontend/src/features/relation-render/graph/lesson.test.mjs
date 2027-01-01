import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createServer } from 'vite'

const fixture = JSON.parse(readFileSync(new URL('./__fixtures__/formal-graph.sample.json', import.meta.url), 'utf8'))

test('讲解模式只读取可见关系，保留端点、内外层与引文校验边界', async t => {
  const server = await createServer({ server: { middlewareMode: true }, optimizeDeps: { noDiscovery: true } })
  t.after(() => server.close())
  const { formalLesson, lessonOrder, lessonStep } = await server.ssrLoadModule('/src/features/relation-render/graph/lessonModel.ts')
  const { rows, points } = formalLesson(fixture, new Map([
    ['p1', { verified: true, quote: '可核验的原文' }],
    ['p2', { verified: false, quote: '不要展示的引文' }],
  ]))
  assert.equal(points.length, 7)
  assert.equal(points[0].text, '可核验的原文')
  assert.equal(points[1].text, '')
  assert.ok(!points.some(p => p.id === 'p8'))
  const plan = lessonOrder([rows[3], rows[2], rows[0], rows[1], rows[4]], points)
  assert.deepEqual(plan.steps.map(s => s.kind), ['J', 'M', 'S', 'A', 'I'])
  assert.deepEqual([...lessonStep(plan, 0).points], ['p1', 'p2'])
  const matching = lessonStep(plan, 1)
  assert.equal(matching.parts[0].jump, 0)
  assert.equal(matching.parts[1].label, 'p3')
  const objection = lessonStep(plan, 3)
  assert.equal(objection.parts[0].label, 'p5')
  assert.equal(objection.parts[1].jump, 2)
  assert.match(objection.explanation, /第 3 步的支持关系/)
  assert.deepEqual([...objection.relations].sort(), ['R-01', 'R-02', 'R-03', 'R-04'])
  assert.deepEqual([...lessonStep(plan, 4).points], ['p6', 'p7'])
  assert.deepEqual(rows.map(r => r.relationId), ['R-01', 'R-02', 'R-03', 'R-04', 'R-05'])

  // 不靠表达式字符串或端点在数组中的位置推断方向。
  const reversed = { ...rows[1], operands: [...rows[1].operands].reverse(), expression: '#2' }
  const short = lessonOrder([reversed, rows[0]], points)
  assert.deepEqual(lessonStep(short, 1).parts.map(p => p.role), ['个别判断', '一般判断'])
  assert.equal(lessonStep(short, 1).parts[1].label, 'p3')
  assert.equal(lessonOrder([], points), null)
  assert.equal(lessonOrder([rows[0]], points.slice(1)), null)
  assert.equal(lessonOrder([rows[3]], points), null)
  assert.equal(lessonOrder([rows[0], rows[0]], points), null)
  const loop = structuredClone(rows[0])
  loop.operands[0] = { role: 'MEMBER', kind: 'RELATION', id: loop.relationId }
  assert.equal(lessonOrder([loop], points), null)
})
