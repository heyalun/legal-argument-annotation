// 从 frontend 目录运行 node --test src/features/relation-render/element-guide/element-guide.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'

test('要素字典、教学内容、成对辨析及只读输出', async () => {
  const { labels } = JSON.parse(readFileSync('../contracts/input/label-dictionary.json', 'utf8'))
  const server = await createServer({ server: { middlewareMode: true }, optimizeDeps: { noDiscovery: true } })
  try {
    const base = '/src/features/relation-render/element-guide/'
    const { ElementGuide } = await server.ssrLoadModule(base + 'ElementGuide.tsx')
    const { lessons } = await server.ssrLoadModule(base + 'lessons.ts')
    const html = renderToStaticMarkup(createElement(ElementGuide))
    const codes = labels.map(l => l.code).sort()
    assert.equal(new Set(codes).size, codes.length)
    assert.deepEqual(Object.keys(lessons).sort(), codes)
    assert.deepEqual([...html.matchAll(/data-element="([^"]+)"/g)].map(m => m[1]).sort(), codes)
    for (const { code, nameZh, definition } of labels) {
      const card = html.split('data-element="' + code + '"')[1].split('</article>')[0]
      assert.equal(lessons[code].length, 4)
      for (const text of [nameZh, definition, ...lessons[code]]) {
        assert.ok(text.trim() && card.includes(text), code + ' 缺少 ' + text)
      }
    }
    for (const pair of ['GM-O/GM-L', 'SM/SM-C']) {
      const card = html.split('data-pair="' + pair + '"')[1].split('</article>')[0]
      for (const code of pair.split('/')) assert.ok(card.includes(lessons[code][1]))
      assert.match(card, /<strong>.+<\/strong>/)
    }
    assert.doesNotMatch(html, /<(input|button|form|textarea|select)|contenteditable/i)
  } finally {
    await server.close()
  }
})
