import assert from 'node:assert/strict'
import test from 'node:test'
import { matchesQuote, sourceSpans } from '../discussion/model.ts'

test('引用按裁判理由中的 UTF-16 区间和版本定位，不能回退到同文搜索', () => {
  const source = { text: '甲方。😀甲方。', dRev: 'D-2' }
  const quote = { text: '甲方。', dRev: 'D-2', start16: 5, end16: 8 }
  assert.equal(matchesQuote(source, quote), true)
  assert.equal(matchesQuote({ ...source, dRev: 'D-3' }, quote), false)
  assert.equal(matchesQuote({ ...source, text: '甲方。😀乙方。' }, quote), false)
  assert.equal(matchesQuote(source, { ...quote, end16: 100 }), false)
  assert.equal(matchesQuote(source, { ...quote, start16: -3 }), false)
})

test('整句快选以已有切分为准，保留分句空隙和原始换行', () => {
  const text = '甲，乙。\r\n 丙。'
  const units = [{ start16: 0, end16: 4 }, { start16: 7, end16: 9 }]
  const spans = sourceSpans({ text, units })
  const segments = spans.map(s => text.slice(s.start16, s.end16))
  assert.deepEqual(segments, ['甲，乙。', '\r\n ', '丙。'])
  assert.equal(segments.join(''), text)
})

test('未统一切分时的标点快选保留原文与末尾无标点文字', () => {
  const text = '第一句？！第二句；第三句\n末句'
  const segments = sourceSpans({ text, units: [] }).map(s => text.slice(s.start16, s.end16))
  assert.deepEqual(segments, ['第一句？！', '第二句；', '第三句\n', '末句'])
  assert.equal(segments.join(''), text)
})
