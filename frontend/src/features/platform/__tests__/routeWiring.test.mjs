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

test('平台路由将 #/platform/input 与工作项 input 子路由接入输入域真实页面', async () => {
  const prevWindow = installWindow('#/platform/input')
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { default: App } = await server.ssrLoadModule('/src/App.tsx')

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
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})
