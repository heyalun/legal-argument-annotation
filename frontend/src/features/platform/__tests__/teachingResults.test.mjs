// 从 frontend 目录运行：node --test src/features/platform/__tests__/teachingResults.test.mjs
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

test('教学页在输入域页面下方接入 F12/F13 只读结果区，未选主体时提示选择主体', async () => {
  const prevWindow = installWindow('#/teaching')
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { default: App } = await server.ssrLoadModule('/src/App.tsx')
    const html = renderToStaticMarkup(createElement(App))
    assert.ok(html.includes('data-teaching-section="f12-f13-results"'))
    assert.ok(html.includes('4. 教学结果（F12 比对报告与差异讲解 · F13 班级学情）'))
    assert.ok(html.includes('请先在页面右上角选择操作主体'))
    assert.ok(html.includes('请先在页面右上角填写操作人 ID'))

    const { TeachingResultsSection } = await server.ssrLoadModule(
      '/src/features/platform/pages/TeachingResultsSection.tsx',
    )
    const sectionHtml = renderToStaticMarkup(
      createElement(TeachingResultsSection, { actorId: '' }),
    )
    assert.ok(sectionHtml.includes('data-teaching-section="f12-f13-results"'))
    assert.ok(sectionHtml.includes('4. 教学结果'))
    assert.equal(sectionHtml.includes('刷新教学结果'), false)
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})
