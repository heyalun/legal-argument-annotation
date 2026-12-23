// 从 frontend 目录运行：node --test src/features/platform/__tests__/routeWiring.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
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
  if (prevWindow === undefined) {
    delete globalThis.window
  } else {
    globalThis.window = prevWindow
  }
}

test('平台路由将输入域页面接入路由，工作项入口标注真实页面与占位页', async () => {
  const prevWindow = installWindow('#/platform')
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { default: App } = await server.ssrLoadModule('/src/App.tsx')

    const dashboardHtml = renderToStaticMarkup(createElement(App))
    assert.ok(dashboardHtml.includes('平台总览'))
    assert.ok(dashboardHtml.includes('已接入真实页面'))
    assert.ok(dashboardHtml.includes('部分接入'))
    assert.equal(dashboardHtml.includes('平台骨架已接'), false)

    globalThis.window.location.hash = '#/platform/input'
    const prepHtml = renderToStaticMarkup(createElement(App))
    assert.ok(prepHtml.includes('data-input-page="prep"'))
    assert.ok(prepHtml.includes('输入准备（F1 指南与文书导入）'))
    assert.equal(prepHtml.includes('页面占位'), false)

    globalThis.window.location.hash = '#/platform/works/w_demo_01/input'
    const cutHtml = renderToStaticMarkup(createElement(App))
    assert.ok(cutHtml.includes('data-input-page="work-cut"'))
    assert.ok(cutHtml.includes('data-work-id="w_demo_01"'))
    assert.ok(cutHtml.includes('切分对齐（F3）'))
    assert.equal(cutHtml.includes('页面占位'), false)

    globalThis.window.location.hash = '#/platform/works/w_demo_01/proposition'
    const propositionHtml = renderToStaticMarkup(createElement(App))
    assert.ok(propositionHtml.includes('data-proposition-page="work"'))
    assert.ok(propositionHtml.includes('data-work-id="w_demo_01"'))
    assert.ok(propositionHtml.includes('命题标注'))
    assert.equal(propositionHtml.includes('页面占位'), false)

    const { WORK_SECTIONS } = await server.ssrLoadModule(
      '/src/features/platform/pages/WorkDetailPage.tsx',
    )
    const sectionStatus = Object.fromEntries(WORK_SECTIONS.map((s) => [s.suffix, s.status]))
    assert.equal(sectionStatus.input, '已接入真实页面')
    assert.equal(sectionStatus.compare, '已接入真实页面')
    assert.equal(sectionStatus.export, '已接入真实页面')
    assert.equal(sectionStatus.proposition, '部分接入（只读查看）')
    assert.equal(sectionStatus.relation, '占位页')
    assert.equal(sectionStatus.graph, '占位页')
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})
