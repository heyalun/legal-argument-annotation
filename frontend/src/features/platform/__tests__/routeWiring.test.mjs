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
    assert.ok((await renderRoute()).includes('系统首页'))
    const { AccountContext } = await server.ssrLoadModule('/src/features/platform/access.ts')
    const { DashboardPage } = await server.ssrLoadModule('/src/features/platform/pages/DashboardPage.tsx')
    const { RouterProvider } = await server.ssrLoadModule('/src/router.tsx')
    const dashboardHtml = renderToStaticMarkup(createElement(RouterProvider, null,
      createElement(AccountContext.Provider, { value: { roles: ['TASK_CREATOR'] } }, createElement(DashboardPage))))
    assert.equal(dashboardHtml.includes('账号管理'), false)
    assert.ok(dashboardHtml.includes('系统首页'))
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
    assert.deepEqual(WORK_SECTIONS.map(s => s.suffix), [
      'input', 'proposition', 'compare', 'relation', 'relation-adjudication', 'graph', 'export',
    ])
    assert.equal(sectionDescriptions.input, '核对分句与统一版本')
    assert.equal(sectionDescriptions.compare, '核对差异与比对报告')
    assert.equal(sectionDescriptions.export, '导出多种格式文件')
    assert.equal(sectionDescriptions.proposition, '查看分句与要素标签')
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
    const { WorkDetailPage } = await server.ssrLoadModule('/src/features/platform/pages/WorkDetailPage.tsx')
    const { WorkContext } = await server.ssrLoadModule('/src/features/platform/workNavigation.ts')
    const { stages } = await server.ssrLoadModule('/src/features/platform/stages.ts')
    const render = (state, roleOverrides = {}, workOverrides = {}) => {
      const workId = 'w_demo_01'
      const rights = { writable: true, manual: true, ...roleOverrides }
      const work = {
        workId, state, etag: '"work-1"', requiredProposition: 2, requiredRelation: 2,
        submittedProposition: 0, submittedRelation: 0,
        assignment: {current: { relation: { annotatorIds: ['r1','r2'], adjudicatorId: 'ra' } }},
        ...workOverrides,
      }
      const value = { work, rights, step: stages.findIndex(row => row[0] === state), visible: () => false,
        loading: false, refresh: () => {} }
      return renderToStaticMarkup(createElement(RouterProvider, null,
        createElement(WorkContext.Provider, { value }, createElement(WorkDetailPage, {workId}))))
    }
    for (const role of ['ra','owner','pa']) {
      const html = render('PENDING_RELATION_ADJUDICATION', {[role]:true})
      assert.equal(html.includes('提交回退申请'), role === 'ra')
      assert.equal(html.includes('审批回退申请'), role === 'owner')
      assert.equal(html.includes('执行回退'), role === 'pa')
      assert.equal(html.includes('确认关系定稿'), role === 'ra')
      assert.doesNotMatch(html, /<summary>[^<]*(人员分配|关系定稿|回退申请)/)
    }
    assert.doesNotMatch(render('FINALIZED', {ra:true}), /回退申请/)
    assert.doesNotMatch(render('PENDING_RELATION_ANNOTATION', {ra:true, manual:false}), /确认进入关系裁定/)

    const annotateHtml = render('PENDING_RELATION_ANNOTATION', {annotateR:true})
    assert.match(annotateHtml, /前往关系标注/)
    assert.ok(annotateHtml.includes('#/platform/works/w_demo_01/relation'))
    const adjudicateHtml = render('PENDING_RELATION_ADJUDICATION', {ra:true})
    assert.ok(adjudicateHtml.includes('#/platform/works/w_demo_01/relation-adjudication'))
    assert.match(adjudicateHtml, /前往关系裁定/)
    assert.match(adjudicateHtml, /确认无关系定稿/)
    assert.match(adjudicateHtml, /保存最终关系草稿/)
    assert.match(adjudicateHtml, /确认关系定稿/)
    const propositionHtml = render('PENDING_ELEMENT_ANNOTATION', {annotateP:true})
    assert.match(propositionHtml, /前往命题标注/)
    assert.ok(propositionHtml.includes('#/platform/works/w_demo_01/proposition'))
    assert.doesNotMatch(propositionHtml, /前往关系标注/)
    const judgeHtml = render('PENDING_PROPOSITION_ADJUDICATION', {pa:true})
    assert.match(judgeHtml, /填写裁定稿/)
    assert.ok(judgeHtml.includes('#/platform/works/w_demo_01/proposition'))
    assert.ok(judgeHtml.includes('#/platform/works/w_demo_01/compare'))
    assert.match(judgeHtml, /确认冻结命题集/)
    for (const html of [annotateHtml, adjudicateHtml, propositionHtml, judgeHtml]) {
      assert.doesNotMatch(html, /个人草稿 ID draftId|提交草稿|确认进入命题裁定|确认进入关系裁定/)
    }
    for (const [state, role, field, text] of [
      ['PENDING_ELEMENT_ANNOTATION', 'pa', 'submittedProposition', '确认进入命题裁定'],
      ['PENDING_RELATION_ANNOTATION', 'ra', 'submittedRelation', '确认进入关系裁定'],
    ]) {
      const waiting = render(state, {[role]:true}, {[field]:1})
      const ready = render(state, {[role]:true}, {[field]:2})
      assert.ok(waiting.includes(text) && ready.includes(text))
      assert.match(waiting, /id="advance-control"[^>]*disabled/)
      assert.doesNotMatch(ready, /id="advance-control"[^>]*disabled/)
    }
    const missing = render('PENDING_PROPOSITION_ADJUDICATION', {pa:true}, {
      assignment: {current: {relation: {annotatorIds: ['r1'], adjudicatorId:'ra'}}},
    })
    assert.match(missing, /<button[^>]*disabled[^>]*>确认冻结命题集/)
    assert.match(missing, /还缺 1 名关系标注员/)
    const owner = render('PENDING_ELEMENT_ANNOTATION', {owner:true}, {
      assignment: {current: {relation: {annotatorIds: ['r1'], adjudicatorId:'ra'}}},
    })
    assert.match(owner, /冻结命题前还缺 1 名关系标注员/)
    assert.match(owner, /aria-pressed="true"[^>]*>关系轮/)
    assert.doesNotMatch(owner, /<summary>[^<]*人员分配/)
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})
