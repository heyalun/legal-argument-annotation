// 从 frontend 目录运行：node --test src/features/platform/__tests__/taskPickers.test.mjs
import assert from 'node:assert/strict'
import test from 'node:test'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'

function installWindow(hash) {
  const prevWindow = globalThis.window
  globalThis.window = {
    location: { hash, pathname: '/', search: '' },
    localStorage: {
      getItem: () => '',
      setItem: () => {},
      removeItem: () => {},
    },
    addEventListener: () => {},
    removeEventListener: () => {},
  }
  return prevWindow
}

function restoreWindow(prevWindow) {
  if (prevWindow === undefined) delete globalThis.window
  else globalThis.window = prevWindow
}

test('任务配置选项标签覆盖指南状态、账号角色与角色过滤', async () => {
  const server = await createServer({
    server: { middlewareMode: true, hmr: false },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const reference = await server.ssrLoadModule('/src/features/platform/referenceOptions.ts')
    assert.equal(reference.guideStatusLabel('BOUND'), '已绑定')
    assert.equal(reference.guideStatusLabel('PENDING_CONFIRM'), '待确认绑定')
    assert.equal(reference.guideStatusLabel('SUPERSEDED'), '已被替代')
    assert.equal(reference.guideStatusLabel(undefined), '')
    assert.equal(
      reference.guideOptionLabel({ gRev: 'gRev_1', title: '指南', versionNumber: '1.2', status: 'BOUND' }),
      '指南 · 1.2 · 已绑定 · gRev_1',
    )
    assert.equal(reference.guideOptionLabel({ gRev: 'gRev_2' }), 'gRev_2')
    assert.equal(
      reference.actorOptionLabel({ userId: 'u_ann1', roles: ['PROPOSITION_ANNOTATOR'] }),
      'u_ann1（命题标注员）',
    )
    assert.equal(
      reference.actorOptionLabel({ userId: 'u_dual', roles: ['PROPOSITION_ANNOTATOR', 'RELATION_ADJUDICATOR'] }),
      'u_dual（命题标注员、关系裁定者）',
    )
    assert.equal(reference.actorOptionLabel({ userId: 'u_x', roles: ['UNKNOWN_ROLE'] }), 'u_x（UNKNOWN_ROLE）')
    assert.equal(reference.actorOptionLabel({ userId: 'u_none' }), 'u_none')
    const actors = [
      { userId: 'u_ann1', roles: ['PROPOSITION_ANNOTATOR'] },
      { userId: 'u_dual', roles: ['PROPOSITION_ANNOTATOR', 'RELATION_ADJUDICATOR'] },
      { userId: 'u_rel1', roles: ['RELATION_ANNOTATOR'] },
    ]
    assert.deepEqual(reference.actorsWithRole(actors, 'PROPOSITION_ANNOTATOR').map((a) => a.userId), ['u_ann1', 'u_dual'])
    assert.deepEqual(reference.actorsWithRole(actors, 'RELATION_ADJUDICATOR').map((a) => a.userId), ['u_dual'])
    assert.deepEqual(reference.actorsWithRole(actors, 'PROPOSITION_ADJUDICATOR'), [])
  } finally {
    await server.close()
  }
})

test('指南与账号选择框以下拉/勾选呈现，并保留已保存但不在目录中的值', async () => {
  const prevWindow = installWindow('#/platform/tasks')
  const server = await createServer({
    server: { middlewareMode: true, hmr: false },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { RouterProvider } = await server.ssrLoadModule('/src/router.tsx')
    const { GuidePicker } = await server.ssrLoadModule('/src/features/platform/pages/GuidePicker.tsx')
    const { AnnotatorPicker, AdjudicatorPicker } = await server.ssrLoadModule(
      '/src/features/platform/pages/ActorPickers.tsx',
    )
    const wrap = (child) => renderToStaticMarkup(createElement(RouterProvider, null, child))
    const actors = [
      { userId: 'u_ann1', roles: ['PROPOSITION_ANNOTATOR'] },
      { userId: 'u_ann2', roles: ['PROPOSITION_ANNOTATOR'] },
      { userId: 'u_adj', roles: ['PROPOSITION_ADJUDICATOR'] },
      { userId: 'u_dual', roles: ['PROPOSITION_ADJUDICATOR', 'RELATION_ADJUDICATOR'] },
    ]
    const guides = [
      { gRev: 'gRev_1', title: '指南', versionNumber: '1.2', status: 'BOUND' },
      { gRev: 'gRev_2', title: '草稿指南', status: 'PENDING_CONFIRM' },
    ]

    const noValue = wrap(createElement(GuidePicker, { id: 'g', value: '', onChange: () => {}, guides }))
    assert.ok(noValue.includes('<select'))
    assert.ok(noValue.includes('未绑定（发布前需选择已绑定的指南）'))
    assert.ok(noValue.includes('指南 · 1.2 · 已绑定 · gRev_1'))
    assert.ok(noValue.includes('草稿指南 · 待确认绑定 · gRev_2'))
    assert.ok(noValue.includes('发布任务前须选择状态为「已绑定」的指南版本'))
    assert.ok(noValue.includes('#/platform/input'))

    const bound = wrap(createElement(GuidePicker, { id: 'g', value: 'gRev_1', onChange: () => {}, guides }))
    assert.ok(bound.includes('已选已绑定指南 gRev_1'))

    const pending = wrap(createElement(GuidePicker, { id: 'g', value: 'gRev_2', onChange: () => {}, guides }))
    assert.ok(pending.includes('当前状态：待确认绑定'))

    const unknown = wrap(createElement(GuidePicker, { id: 'g', value: 'gRev_old', onChange: () => {}, guides }))
    assert.ok(unknown.includes('gRev_old（当前已选，未在已导入指南中）'))

    const annotators = wrap(
      createElement(AnnotatorPicker, {
        id: 'a',
        actors,
        role: 'PROPOSITION_ANNOTATOR',
        value: ['u_ann1', 'u_ghost'],
        onChange: () => {},
        hint: '发布任务需至少 2 名命题标注员。',
      }),
    )
    assert.ok(annotators.includes('u_ann1（命题标注员）'))
    assert.ok(annotators.includes('u_ann2（命题标注员）'))
    assert.equal(annotators.includes('u_adj（命题裁定者）'), false)
    assert.ok(annotators.includes('u_ghost（当前已选，未在启用账号中）'))
    assert.ok(annotators.includes('type="checkbox"'))
    assert.ok(annotators.includes('checked=""'))
    assert.ok(annotators.includes('发布任务需至少 2 名命题标注员。'))

    const empty = wrap(
      createElement(AnnotatorPicker, {
        id: 'a',
        actors: [],
        role: 'RELATION_ADJUDICATOR',
        value: [],
        onChange: () => {},
      }),
    )
    assert.ok(empty.includes('暂无可选账号，请先在「账号管理」创建并分配标注员角色。'))

    const adjudicator = wrap(
      createElement(AdjudicatorPicker, {
        id: 'j',
        actors,
        role: 'RELATION_ADJUDICATOR',
        value: 'u_dual',
        onChange: () => {},
      }),
    )
    assert.ok(adjudicator.includes('待分配（不指定）'))
    assert.ok(adjudicator.includes('value="u_dual"'))
    assert.equal(adjudicator.includes('u_ann1'), false)

    const unknownAdjudicator = wrap(
      createElement(AdjudicatorPicker, {
        id: 'j',
        actors,
        role: 'PROPOSITION_ADJUDICATOR',
        value: 'u_old',
        onChange: () => {},
      }),
    )
    assert.ok(unknownAdjudicator.includes('u_old（当前已选，未在启用账号中）'))
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})

test('选入文书改为按已导入文书勾选列表，高级 JSON 仅作兜底入口', async () => {
  const prevWindow = installWindow('#/platform/tasks')
  const server = await createServer({
    server: { middlewareMode: true, hmr: false },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { RouterProvider } = await server.ssrLoadModule('/src/router.tsx')
    const { DocumentFields } = await server.ssrLoadModule(
      '/src/features/platform/pages/DocumentFields.tsx',
    )
    const options = [
      { docId: 'doc_1', dRev: 'd1', title: '示范文书一', caseNo: '(2026)苏01民初1号' },
      { docId: 'doc_2', dRev: 'd1' },
    ]
    const value = JSON.stringify([{ docId: 'doc_1', dRev: 'd1', title: '示范文书一' }])
    const html = renderToStaticMarkup(
      createElement(RouterProvider, null, createElement(DocumentFields, { value, onChange: () => {}, options })),
    )
    assert.ok(html.includes('从已导入文书选择'))
    assert.ok(html.includes('示范文书一 · (2026)苏01民初1号 · doc_1 / d1'))
    assert.ok(html.includes('示范文书一 · doc_1 / d1'))
    assert.ok(html.includes('（已选）'))
    assert.ok(html.includes('disabled=""'))
    assert.ok(html.includes('已选 1 份文书，发布任务至少需要 1 份。'))
    assert.ok(html.includes('aria-label="移除文书 1"'))
    assert.ok(html.includes('高级：手动录入 JSON'))
    assert.ok(html.includes('#/platform/input'))
    assert.equal(html.includes('<textarea'), false)

    const second = renderToStaticMarkup(
      createElement(RouterProvider, null, createElement(DocumentFields, { value: '[{"docId":"doc_2","dRev":"d1"}]', onChange: () => {}, options })),
    )
    assert.ok(second.includes('doc_2 / d1'))
    assert.ok(second.includes('已选 1 份文书'))
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})
