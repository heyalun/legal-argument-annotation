import test from 'node:test'
import assert from 'node:assert/strict'
import { findSentences, nativeOffset, rowName, sentenceRows, sourceOffset } from './sentenceRows.ts'

const source = {
  reasoningText: '甲。乙。丙。',
  cutUnits: [0, 2, 4].map(start16 => ({start16, end16: start16 + 2})),
}
const parts = rows => rows.map(row => source.reasoningText.slice(row.start16, row.end16))

test('空稿直接显示统一分句，不会自动写入任何命题或标签', () => {
  const rows = sentenceRows(source, [])
  assert.deepEqual(parts(rows), ['甲。', '乙。', '丙。'])
  assert.deepEqual(rows.map(rowName), ['分句 1', '分句 2', '分句 3'])
  assert.equal(rows.some(row => row.item), false)
})

test('跨句精确选区或合并后保留两侧，删除标注后按原始边界恢复', () => {
  const item = {start16: 1, end16: 4, id: 'original'}
  const rows = sentenceRows(source, [item])
  assert.deepEqual(parts(rows), ['甲', '。乙。', '丙。'])
  assert.equal(rowName(rows[1]), '分句 1–2')
  assert.equal(rows[1].item, item)
  assert.deepEqual(parts(sentenceRows(source, [])), ['甲。', '乙。', '丙。'])
})

test('切开同一单元后，每个子区间都保留自己的标注，未标注部分无空隙', () => {
  const rows = sentenceRows(source, [{start16: 2, end16: 3}, {start16: 3, end16: 4}])
  assert.deepEqual(parts(rows), ['甲。', '乙', '。', '丙。'])
  assert.deepEqual(rows.map(row => row.unit), [1, 2, 2, 3])
  assert.equal(parts(rows).join(''), source.reasoningText)
})

test('精确选择回写原文的 UTF-16 偏移，包括 CRLF、换行后的首字和增补汉字', () => {
  const text = '甲\r\n乙\r\n𠮷'
  assert.deepEqual([0,1,2,3,4,6].map(offset => sourceOffset(text,offset)), [0,1,3,4,6,8])
  assert.deepEqual([0,1,3,4,6,8].map(offset => nativeOffset(text,offset)), [0,1,2,3,4,6])
})

test('原文中的金额和分句号分别查找，合并后仍能通过原分句号定位', () => {
  const rows = sentenceRows(source, [{start16:0,end16:4}])
  assert.deepEqual(findSentences('1100乙。',rows,'1100'), [rows[0]])
  assert.deepEqual(findSentences(source.reasoningText,rows,'#2'), [rows[0]])
  assert.deepEqual(findSentences(source.reasoningText,rows,'丙'), [rows[1]])
  assert.deepEqual(findSentences(source.reasoningText,rows,'#12'), [])
  assert.deepEqual(findSentences(source.reasoningText,rows,'  '), [])
})
