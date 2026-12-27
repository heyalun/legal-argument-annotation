// 从 frontend 目录运行：node --test src/features/platform/__tests__/routeWiring.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToReadableStream, renderToStaticMarkup } from 'react-dom/server'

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

test('平台路由将各域真实页面接入工作项路由，未知 section 回退概览入口', async () => {
  const prevWindow = installWindow('#/platform')
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { default: App } = await server.ssrLoadModule('/src/App.tsx')

    const renderRoute = async () => {
      const stream = await renderToReadableStream(createElement(App))
      await stream.allReady
      return new Response(stream).text()
    }
    assert.ok((await renderRoute()).includes('平台总览'))
    const { AccountContext } = await server.ssrLoadModule('/src/features/platform/access.ts')
    const { DashboardPage } = await server.ssrLoadModule('/src/features/platform/pages/DashboardPage.tsx')
    const { RouterProvider } = await server.ssrLoadModule('/src/router.tsx')
    const dashboardHtml = renderToStaticMarkup(createElement(RouterProvider, null,
      createElement(AccountContext.Provider, { value: { roles: ['TASK_CREATOR'] } }, createElement(DashboardPage))))
    assert.equal(dashboardHtml.includes('账号管理'), false)
    assert.ok(dashboardHtml.includes('平台总览'))
    assert.ok(dashboardHtml.includes('标注流程'))
    assert.equal(dashboardHtml.includes('>可用<'), false)
    assert.equal(dashboardHtml.includes('部分可用'), false)
    assert.ok(dashboardHtml.includes('导入指南与裁判文书'))
    assert.equal(dashboardHtml.includes('已接入真实页面'), false)
    assert.equal(dashboardHtml.includes('（甲）'), false)
    assert.equal(dashboardHtml.includes('Idempotency-Key'), false)
    assert.equal(dashboardHtml.includes('待乙接入'), false)
    assert.equal(dashboardHtml.includes('教学支持（占位）'), false)
    assert.equal(dashboardHtml.includes('平台骨架已接'), false)

    globalThis.window.location.hash = '#/platform/input'
    const prepHtml = await renderRoute()
    assert.ok(prepHtml.includes('data-input-page="prep"'))
    assert.ok(prepHtml.includes('输入准备 · 指南与文书导入'))
    assert.equal(prepHtml.includes('页面占位'), false)

    globalThis.window.location.hash = '#/platform/works/w_demo_01/input'
    const cutHtml = await renderRoute()
    assert.ok(cutHtml.includes('data-input-page="work-cut"'))
    assert.ok(cutHtml.includes('data-work-id="w_demo_01"'))
    assert.ok(cutHtml.includes('切分对齐'))
    assert.equal(cutHtml.includes('页面占位'), false)

    globalThis.window.location.hash = '#/platform/works/w_demo_01/proposition'
    const propositionHtml = await renderRoute()
    assert.ok(propositionHtml.includes('data-proposition-page="work"'))
    assert.ok(propositionHtml.includes('data-work-id="w_demo_01"'))
    assert.ok(propositionHtml.includes('命题标注'))
    assert.equal(propositionHtml.includes('页面占位'), false)

    globalThis.window.location.hash = '#/platform/works/w_demo_01/relation'
    const relationHtml = await renderRoute()
    assert.ok(relationHtml.includes('请先选择主体和工作项'))
    assert.equal(relationHtml.includes('页面占位'), false)

    globalThis.window.location.hash = '#/platform/accounts'
    const accountsHtml = await renderRoute()
    assert.ok(accountsHtml.includes('账号管理'))
    assert.ok(accountsHtml.includes('创建账号'))
    assert.ok(accountsHtml.includes('ACCOUNT_MANAGE'))

    globalThis.window.location.hash = '#/platform/backup'
    const backupHtml = await renderRoute()
    assert.ok(backupHtml.includes('整场备份与恢复'))
    assert.ok(backupHtml.includes('下载完整备份 JSON'))

    globalThis.window.location.hash = '#/platform/works/w_demo_01/graph'
    const graphHtml = await renderRoute()
    assert.ok(graphHtml.includes('data-graph-page="work"'))
    assert.ok(graphHtml.includes('data-work-id="w_demo_01"'))
    assert.equal(graphHtml.includes('页面占位'), false)

    globalThis.window.location.hash = '#/platform/works/w_demo_01/unknown'
    const unknownHtml = await renderRoute()
    assert.ok(unknownHtml.includes('未知工作项页面'))
    assert.ok(unknownHtml.includes('section=unknown'))
    assert.ok(unknownHtml.includes('#/platform/works/w_demo_01'))
    assert.equal(unknownHtml.includes('页面占位'), false)

    const { WORK_SECTIONS } = await server.ssrLoadModule(
      '/src/features/platform/pages/WorkDetailPage.tsx',
    )
    const sectionDescriptions = Object.fromEntries(
      WORK_SECTIONS.map((s) => [s.suffix, s.description]),
    )
    assert.equal(sectionDescriptions.input, '切割校验与统一切割版')
    assert.equal(sectionDescriptions.compare, '查看两轮差异并保存比对报告')
    assert.equal(sectionDescriptions.export, '导出多种格式文件')
    assert.equal(sectionDescriptions.proposition, '提交命题草稿与裁定依据')
    assert.equal(sectionDescriptions.relation, '编辑并提交关系草稿')
    assert.equal(sectionDescriptions.graph, '查看正式论证图示')
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})

test('关系与命题标注轮旧草稿提交入口改为引导至各自标注页，裁定轮不提供原表单', async () => {
  const prevWindow = installWindow('#/platform/works/w_demo_01/relation')
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { RouterProvider } = await server.ssrLoadModule('/src/router.tsx')
    const { WorkflowActions } = await server.ssrLoadModule(
      '/src/features/platform/pages/WorkflowActions.tsx',
    )
    const render = (state, roleOverrides = {}) =>
      renderToStaticMarkup(
        createElement(
          RouterProvider,
          null,
          createElement(WorkflowActions, {
            rights: { writable: true, pa: true, ra: true, manual: true, annotateP: true, annotateR: true, ...roleOverrides },
            workId: 'w_demo_01',
            state,
            etag: '"work-1"',
            onChanged: () => {},
          }),
        ),
      )

    for (const role of ['ra','owner','pa']) {
      const html = render('PENDING_RELATION_ADJUDICATION', {ra:false,owner:false,pa:false,[role]:true})
      assert.equal(html.includes('第一步：提交回退申请'),role === 'ra')
      assert.equal(html.includes('第二步：任务创建者审批'),role === 'owner')
      assert.equal(html.includes('第三步：命题裁定者执行回退'),role === 'pa')
      assert.equal(html.includes('确认关系定稿'),role === 'ra')
    }
    assert.equal(render('FINALIZED').includes('回退申请'),false)
    assert.equal(render('PENDING_RELATION_ANNOTATION',{manual:false}).includes('人工确认推进'),false)

    const annotateHtml = render('PENDING_RELATION_ANNOTATION')
    assert.ok(annotateHtml.includes('前往关系标注页'))
    assert.ok(annotateHtml.includes('#/platform/works/w_demo_01/relation'))
    assert.ok(annotateHtml.includes('人工确认推进'))
    assert.equal(annotateHtml.includes('个人草稿 ID draftId'), false)
    assert.equal(annotateHtml.includes('提交草稿'), false)

    const adjudicateHtml = render('PENDING_RELATION_ADJUDICATION')
    assert.equal(adjudicateHtml.includes('前往关系标注页'), false)
    assert.equal(adjudicateHtml.includes('#/platform/works/w_demo_01/relation-adjudication'), true)
    assert.ok(adjudicateHtml.includes('前往关系裁定页'))
    assert.ok(adjudicateHtml.includes('确认本次为无关系定稿'))
    assert.equal(adjudicateHtml.includes('个人草稿 ID draftId'), false)
    assert.equal(adjudicateHtml.includes('提交草稿'), false)
    assert.ok(adjudicateHtml.includes('保存最终关系草稿'))
    assert.equal(adjudicateHtml.includes('人工确认推进'), false)
    assert.ok(adjudicateHtml.includes('确认关系定稿'))

    const propositionHtml = render('PENDING_ELEMENT_ANNOTATION')
    assert.ok(propositionHtml.includes('前往命题标注页'))
    assert.ok(propositionHtml.includes('#/platform/works/w_demo_01/proposition'))
    assert.ok(propositionHtml.includes('人工确认推进'))
    assert.equal(propositionHtml.includes('个人草稿 ID draftId'), false)
    assert.equal(propositionHtml.includes('提交草稿'), false)
    assert.equal(propositionHtml.includes('前往关系标注页'), false)

    const propositionAdjudicationHtml = render('PENDING_PROPOSITION_ADJUDICATION')
    assert.ok(propositionAdjudicationHtml.includes('前往命题标注页'))
    assert.ok(propositionAdjudicationHtml.includes('#/platform/works/w_demo_01/proposition'))
    assert.ok(propositionAdjudicationHtml.includes('不提供个人草稿提交入口'))
    assert.equal(propositionAdjudicationHtml.includes('人工确认推进'), false)
    assert.equal(propositionAdjudicationHtml.includes('个人草稿 ID draftId'), false)
    assert.equal(propositionAdjudicationHtml.includes('提交草稿'), false)
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})
