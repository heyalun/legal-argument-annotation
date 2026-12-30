// 从 frontend 目录运行：node --test src/features/input/teaching.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToReadableStream } from 'react-dom/server'

function installWindow(hash) {
  const prevWindow = globalThis.window
  globalThis.window = {
    location: { hash, pathname: '/', search: '' },
    localStorage: {
      getItem: (key) => (key === 'la.sessionToken' ? 'test-session-token' : ''),
      setItem: () => {},
      removeItem: () => {},
    },
    addEventListener: () => {},
    removeEventListener: () => {},
  }
  return prevWindow
}

function restoreWindow(prevWindow) {
  if (prevWindow === undefined) {
    delete globalThis.window
  } else {
    globalThis.window = prevWindow
  }
}

test('#/teaching 路由已替换为真实 F10/F11 教学页，不再渲染页面占位', async () => {
  const prevWindow = installWindow('#/teaching')
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { default: App } = await server.ssrLoadModule('/src/App.tsx')
    const stream = await renderToReadableStream(createElement(App))
    await stream.allReady
    const html = await new Response(stream).text()
    assert.ok(html.includes('data-teaching-page="f10-f11"'))
    assert.ok(html.includes('教学支持 · 练习与作答'))
    assert.ok(html.includes('请先登录以查看班级和练习'))
    assert.equal(html.includes('页面占位'), false)
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})

test('教师标准和学生作答共用区间检查，允许相邻，标出包含、交叉和重复', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const { overlappingElements } = await server.ssrLoadModule('/src/features/input/PracticeAnnotationEditor.tsx')
    const range = (elementId, start16, end16) => ({elementId, start16, end16})
    const left = range('left', 0, 21)
    const right = range('right', 21, 33)
    assert.equal(overlappingElements([]).size, 0)
    assert.equal(overlappingElements([right, left]).size, 0)
    const rows = [right, range('one', 2, 3), left, range('two', 16, 18), range('dup', 2, 3)]
    assert.deepEqual(overlappingElements(rows), new Set(['left', 'one', 'two', 'dup']))
    assert.deepEqual(overlappingElements([...rows, range('cross', 20, 22)]),
      new Set(['left', 'one', 'two', 'dup', 'right', 'cross']))
    assert.equal(rows[0], right)
  } finally {
    await server.close()
  }
})

test('学生作答页按原文分句生成可点选区间并与演示标注对齐', async () => {
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const logic = await server.ssrLoadModule('/src/features/input/teachingPracticeLogic.ts')
    const text =
      '本案争议焦点为被告是否应支付剩余劳务报酬。原告提交欠条和转账记录，被告尚欠原告劳务报酬11000元，被告应向原告支付该11000元。'
    const units = logic.splitReasoningUnits(text)
    assert.equal(units.length, 4)
    assert.deepEqual(
      units.map((u) => [u.start16, u.end16]),
      [
        [0, 21],
        [21, 33],
        [33, 50],
        [50, 66],
      ],
    )
    assert.equal(units.map((u) => u.text).join(''), text)
    assert.ok(units[0].text.includes('争议焦点'))
    assert.ok(units[1].text.includes('欠条'))
    assert.ok(units[3].text.endsWith('。'))

    const elements = units.map((u, i) => ({
      elementId: `p_${i + 1}`,
      displayNo: i + 1,
      start16: u.start16,
      end16: u.end16,
      typeCode: ['IS', 'SF', 'SF', 'SM'][i],
    }))
    const relations = [
      {
        relationId: 'r_1',
        kind: 'S',
        seq: 1,
        expression: 'S(p2, p3)',
        operands: [
          { role: 'SOURCE', kind: 'PROPOSITION', id: 'p_2', ordinal: 1 },
          { role: 'TARGET', kind: 'PROPOSITION', id: 'p_3', ordinal: 2 },
        ],
      },
    ]
    const readable = logic.relationReadable(relations[0], elements, relations, text)
    assert.ok(readable.includes('S(p2, p3)'))
    assert.ok(readable.includes('原告提交欠条'))
    assert.ok(readable.includes('被告尚欠原告'))
    assert.ok(logic.truncateQuote('a'.repeat(40), 10).endsWith('…'))
    assert.ok(logic.relationHint('M').includes('个别'))
  } finally {
    await server.close()
  }
})

test('教师发布练习时最大提交次数可修改并在「仅一次」下自动切换策略', async () => {
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const logic = await server.ssrLoadModule('/src/features/input/teachingPracticeLogic.ts')
    assert.equal(logic.nextAttemptPolicy('SINGLE', '5'), 'MULTI_BEST')
    assert.equal(logic.nextAttemptPolicy('SINGLE', '1'), 'SINGLE')
    assert.equal(logic.nextAttemptPolicy('MULTI_LATEST', '5'), 'MULTI_LATEST')
    assert.equal(logic.nextAttemptPolicy('SINGLE', ''), 'SINGLE')
    assert.equal(logic.resolveMaxAttempts('SINGLE', '5'), 1)
    assert.equal(logic.resolveMaxAttempts('MULTI_BEST', '5'), 5)
    assert.equal(logic.resolveMaxAttempts('MULTI_BEST', '99'), 10)
    assert.equal(logic.resolveMaxAttempts('MULTI_LATEST', '0'), 1)
    assert.equal(logic.resolveMaxAttempts('MULTI_BEST', ''), 1)
  } finally {
    await server.close()
  }
})
