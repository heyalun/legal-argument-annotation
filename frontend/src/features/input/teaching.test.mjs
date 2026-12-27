// 从 frontend 目录运行：node --test src/features/input/teaching.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToReadableStream } from 'react-dom/server'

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

test('#/teaching 路由已替换为真实 F10/F11 教学页，不再渲染页面占位', async () => {
  const prevWindow = installWindow('#/teaching')
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { default: App } = await server.ssrLoadModule('/src/App.tsx')
    const stream = await renderToReadableStream(createElement(App))
    await stream.allReady
    const html = await new Response(stream).text()
    assert.ok(html.includes('data-teaching-page="f10-f11"'))
    assert.ok(html.includes('教学支持 · 练习与作答'))
    assert.ok(html.includes('请先登录以查看班级和练习'))
    assert.equal(html.includes('页面占位'), false)
  } finally {
    await server.close()
    restoreWindow(prevWindow)
  }
})
