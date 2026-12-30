import { test } from 'node:test'
import assert from 'node:assert/strict'
import { personalReceipt, readReceipt } from '../receipt.ts'

const state = 'PENDING_ELEMENT_ANNOTATION'
const own = { workId: 'w', ownerId: 'a', kind: 'PROPOSITION', operation: 'ANNOTATE_PROPOSITION', submitted: true }

test('同轮提交只匹配本人、当前文书和标注用途，补交草稿仍待处理', () => {
  assert.equal(personalReceipt('a', 'w', state, [own]), 'submitted')
  assert.equal(personalReceipt('b', 'w', state, [own]), 'pending')
  assert.equal(personalReceipt('a', 'other', state, [own]), 'pending')
  assert.equal(personalReceipt('a', 'w', state, [{ ...own, operation: 'ADJUDICATE_PROPOSITION' }]), 'pending')
  assert.equal(personalReceipt('a', 'w', state, [own, { ...own, submitted: false }]), 'pending')
})

test('关系回执仅对当前冻结版本有效', () => {
  const drafts = [{ ...own, kind: 'RELATION', operation: 'ANNOTATE_RELATION', boundPRev: 'p1' }]
  const check = rev => personalReceipt('a', 'w', 'PENDING_RELATION_ANNOTATION', drafts, rev)
  assert.equal(check('p1'), 'submitted')
  assert.equal(check('p2'), 'pending')
  assert.equal(check(null), 'unknown')
})

test('切换主体、请求失败、阶段改变时不推断提交结果，裁定阶段不取个人回执', async () => {
  const check = request => readReceipt('a', 'w', state, request)
  assert.equal(await check(async () => { throw Error() }), 'unknown')
  assert.equal(await check(async () => ({ state, workId: 'w', actorId: 'b', drafts: [own] })), 'unknown')
  assert.equal(await check(async () => ({ state: 'FINALIZED', workId: 'w', actorId: 'a', drafts: [own] })), 'unknown')
  assert.equal(await readReceipt('a', 'w', 'PENDING_PROPOSITION_ADJUDICATION', assert.fail), 'pending')
})

test('手动推进只在全员有效提交后提示裁定者，个人草稿区分开始和继续', async () => {
  const request = submittedProposition => async () => ({
    workId: 'w', state, actorId: 'a', submittedProposition, requiredProposition: 2,
    drafts: [{ ...own, submitted: false }],
  })
  assert.equal(await readReceipt('a', 'w', state, request(1), true), 'editing')
  assert.equal(await readReceipt('a', 'w', state, request(2), true), 'advance')
  assert.equal(await readReceipt('a', 'w', state, request(2)), 'editing')
})
