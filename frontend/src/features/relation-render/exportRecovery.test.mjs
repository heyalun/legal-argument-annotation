import test from 'node:test'
import assert from 'node:assert/strict'
import { unzipSync, strFromU8 } from 'fflate'
import { digest, withGuide } from './exportRecovery.ts'

test('含指南副本保留原始字节，拒绝错版、未绑定、缺章节和摘要冲突', async () => {
  const blob = new Blob(['abc'])
  const hash = await digest(blob)
  const guide = {gRev:'g',status:'BOUND',boundBy:'private',sections:{
    ELEMENT_TYPES:'要素',RELATION_TYPES:'关系',DIAGRAM_SYMBOLS:'图示',
  }}
  const result = await withGuide(blob,hash,guide,'g')
  const zip = unzipSync(new Uint8Array(await result.arrayBuffer()))
  assert.equal(strFromU8(zip['original.zip']),'abc')
  const snapshot = JSON.parse(strFromU8(zip['guide-sections.json']))
  assert.deepEqual(snapshot.sections,guide.sections)
  assert.equal(snapshot.boundBy,undefined)
  for (const patch of [{status:'DRAFT'},{sections:{}},{gRev:'old'}]) {
    await assert.rejects(withGuide(blob,hash,{...guide,...patch},'g'),/绑定章节/)
  }
  await assert.rejects(withGuide(blob,'0'.repeat(64),guide,'g'),/校验失败/)
})
