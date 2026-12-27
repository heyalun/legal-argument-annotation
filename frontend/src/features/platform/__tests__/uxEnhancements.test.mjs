import assert from 'node:assert/strict'
import test from 'node:test'
import { createServer } from 'vite'

function installStorage() {
  const prevWindow = globalThis.window
  const store = new Map()
  const events = []
  globalThis.window = {
    localStorage: {
      getItem: (key) => (store.has(key) ? store.get(key) : null),
      setItem: (key, value) => { store.set(key, String(value)) },
      removeItem: (key) => { store.delete(key) },
    },
    dispatchEvent: (event) => { events.push(event); return true },
    addEventListener: () => {},
    removeEventListener: () => {},
  }
  return { prevWindow, store, events }
}

function restoreWindow(prevWindow) {
  if (prevWindow === undefined) delete globalThis.window
  else globalThis.window = prevWindow
}

test('阶段进度轨按分工区分待你处理、等待、未解锁与归档只读', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } })
  try {
    const { stageRail, stageResponsible, workStagePath, sectionForState, collectPendingWork } =
      await server.ssrLoadModule('/src/features/platform/workNext.ts')
    const base = { owner: false, pa: false, ra: false, annotateP: false, annotateR: false, manual: false, writable: true, canExport: false }
    assert.equal(stageResponsible(3, { ...base, annotateP: true }), true)
    assert.equal(stageResponsible(2, { ...base, annotateP: true }), true)
    assert.equal(stageResponsible(4, { ...base, pa: true }), true)
    assert.equal(stageResponsible(7, { ...base, owner: true }), false)

    const rail = stageRail(3, { ...base, annotateP: true }, false)
    assert.equal(rail[0].status, 'done')
    assert.equal(rail[3].status, 'current')
    assert.equal(rail[3].statusLabel, '待你处理')
    assert.equal(rail[4].status, 'locked')
    assert.equal(rail[4].statusLabel, '未解锁')

    const waiting = stageRail(3, base, false)
    assert.equal(waiting[3].status, 'waiting')
    assert.equal(waiting[3].statusLabel, '等待他人处理')

    const archived = stageRail(3, { ...base, annotateP: true }, true)
    assert.equal(archived[0].status, 'done')
    assert.equal(archived[3].status, 'archived')
    assert.equal(archived[3].statusLabel, '已归档，仅查阅')
    assert.equal(archived[4].statusLabel, '已归档')

    const finalized = stageRail(7, base, false)
    assert.equal(finalized[7].status, 'done')
    assert.equal(finalized[7].statusLabel, '已完成')

    assert.equal(workStagePath('w_flow_1', 3), '/platform/works/w_flow_1/proposition')
    assert.equal(sectionForState('PENDING_PROPOSITION_ADJUDICATION'), 'compare')
    assert.equal(sectionForState('FINALIZED'), 'export')
    assert.equal(sectionForState('UNKNOWN'), '')

    const me = { userId: 'a', roles: ['TASK_CREATOR', 'PROPOSITION_ANNOTATOR'] }
    const pending = collectPendingWork(me, 'a', [
      { taskId: 't_draft', name: '草稿任务', createdBy: 'a', taskStatus: 'DRAFT', missingForPublish: ['缺少标注员'] },
      { taskId: 't_arch', name: '归档草稿', createdBy: 'a', taskStatus: 'DRAFT', archived: true },
      {
        taskId: 't_pub', name: '发布任务', createdBy: 'other', taskStatus: 'PUBLISHED',
        documents: [{ docId: 'doc_1', title: '示范文书' }],
        works: [
          { workId: 'w_mine', docId: 'doc_1', state: 'PENDING_ELEMENT_ANNOTATION', currentAssignments: { proposition: { annotatorIds: ['a'] }, relation: {} } },
          { workId: 'w_other', docId: 'doc_1', state: 'PENDING_ELEMENT_ANNOTATION', currentAssignments: { proposition: { annotatorIds: ['b'] }, relation: {} } },
          { workId: 'w_rel', docId: 'doc_1', state: 'PENDING_RELATION_ANNOTATION', currentAssignments: { proposition: {}, relation: { annotatorIds: ['a'] } } },
          { workId: 'w_done', docId: 'doc_1', state: 'FINALIZED', currentAssignments: {} },
        ],
      },
    ])
    assert.deepEqual(pending.map((item) => item.key), ['task:t_draft', 'work:t_pub:w_mine'])
    assert.equal(pending[0].title, '补全并发布任务')
    assert.equal(pending[0].actionLabel, '去补全配置')
    assert.equal(pending[1].title, '示范文书')
    assert.equal(pending[1].to, '/platform/works/w_mine/proposition')
    assert.equal(pending[1].actionLabel, '标注并提交命题')
    assert.deepEqual(collectPendingWork(null, 'a', []), [])
  } finally {
    await server.close()
  }
})

test('未读通知与回退申请本地记录按主体与工作项隔离并限制条数', async () => {
  const { prevWindow, store, events } = installStorage()
  const server = await createServer({ server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } })
  try {
    const notification = await server.ssrLoadModule('/src/features/platform/notificationRead.ts')
    const reopen = await server.ssrLoadModule('/src/features/platform/reopenStore.ts')

    assert.equal(notification.unreadCount('u1', [{ notificationId: 'n1' }, { notificationId: 'n2' }]), 2)
    notification.markNotificationRead('u1', 'n1')
    assert.equal(notification.unreadCount('u1', [{ notificationId: 'n1' }, { notificationId: 'n2' }]), 1)
    assert.equal(notification.unreadCount('u2', [{ notificationId: 'n1' }]), 1)
    notification.markNotificationsRead('u1', ['n1', 'n2', 'n2'])
    assert.equal(notification.unreadCount('u1', [{ notificationId: 'n1' }, { notificationId: 'n2' }]), 0)
    assert.ok(events.length >= 2)
    assert.equal(notification.readNotificationIds('').size, 0)

    reopen.rememberReopenRequest({
      requestId: 'r1', workId: 'w/1', reason: '补充遗漏', status: 'SUBMITTED', createdBy: 'u1', createdAt: '2026-12-27T00:00:00Z',
    })
    reopen.rememberReopenRequest({
      requestId: 'r1', workId: 'w/1', status: 'SUBMITTED', createdBy: 'u1', createdAt: '2026-12-27T00:00:01Z',
    })
    let records = reopen.listReopenRequests('w/1')
    assert.equal(records.length, 1)
    assert.equal(records[0].createdAt, '2026-12-27T00:00:01Z')
    records = reopen.updateReopenStatus('w/1', 'r1', 'APPROVED', '2026-12-27T01:00:00Z')
    assert.equal(records[0].status, 'APPROVED')
    assert.equal(reopen.REOPEN_STATUS_LABELS.APPROVED, '已审批，待执行')
    assert.deepEqual(reopen.listReopenRequests('w/2'), [])

    for (let i = 0; i < 25; i += 1) {
      reopen.rememberReopenRequest({
        requestId: `r${i}`, workId: 'w/2', status: 'SUBMITTED', createdBy: 'u1', createdAt: '2026-12-27T00:00:00Z',
      })
    }
    assert.equal(reopen.listReopenRequests('w/2').length, 20)
    assert.ok(store.size >= 2)
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})

test('文书与本地时间辅助函数转换稳定', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } })
  try {
    const reference = await server.ssrLoadModule('/src/features/platform/referenceOptions.ts')
    const time = await server.ssrLoadModule('/src/features/platform/time.ts')

    assert.deepEqual(
      reference.documentOption({ docId: 'doc_1', dRev: 'd2', metadata: { caseName: '买卖合同纠纷', caseNo: '（2026）苏01民终1号' } }),
      { docId: 'doc_1', dRev: 'd2', title: '买卖合同纠纷', caseNo: '（2026）苏01民终1号' },
    )
    const option = reference.documentOption({ docId: 'doc_2', dRev: 'd1', caseNo: '案号' })
    assert.equal(reference.documentOptionLabel(option), '案号 · doc_2 / d1')
    assert.equal(reference.documentOptionLabel({ docId: 'doc_3', dRev: 'd1' }), 'doc_3 / d1')

    assert.equal(time.toLocalDateTimeValue(undefined), '')
    assert.equal(time.toLocalDateTimeValue('not-a-date'), '')
    const iso = time.fromLocalDateTimeValue('2026-12-31T23:59')
    assert.equal(iso, new Date('2026-12-31T23:59').toISOString())
    assert.equal(time.toLocalDateTimeValue(iso), '2026-12-31T23:59')
    assert.equal(time.fromLocalDateTimeValue(''), '')
    assert.equal(time.fromLocalDateTimeValue('bad'), '')
    assert.ok(time.formatLocalDateTimeLabel().length > 0)
  } finally {
    await server.close()
  }
})
