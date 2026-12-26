import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'

test('FR-F9-04 关系、图例编号、方向和符号速查一致', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const { TeachingLegend } = await server.ssrLoadModule('/src/features/relation-render/TeachingLegend.tsx')
    const html = renderToStaticMarkup(createElement(TeachingLegend))
    const svg = await readFile(new URL('./teaching.svg', import.meta.url), 'utf8')
    assert.match(html, /<img [^>]*teaching\.svg/)
    assert.doesNotMatch(html, /<(button|input|form|textarea|select)\b|contenteditable/i)
    const rows = html.match(/<article\b[^>]*>.*?<\/article>/g) ?? []
    const edges = [...svg.matchAll(/<g [^>]*data-edge=[^>]*><title>(.*?)<\/title>(.*?)<\/g>/g)]
    const cases = [
      [1, 'J 组合', 'J(p1,p2)', '无向', 0],
      [1, 'M 匹配', 'M(J(p1,p2),p3)', '个别 → 一般', 1],
      [2, 'S 支持', 'S(M(J(p1,p2),p3),p4)', '支持者 → 被支持命题', 1],
      [3, 'A 反对', 'A(p5,S(M(J(p1,p2),p3),p4))', '反对者 → 被反对者', 1],
      [4, 'I 同一', 'I(p6,p7)', '无向', 0],
    ]
    assert.equal(rows.length, cases.length)
    cases.forEach(([index, name, expression, direction, arrows], i) => {
      assert.ok(rows[i].split('>', 1)[0].includes(' data-relation-code="' + name[0] + '"'), name)
      assert.ok(rows[i].includes('[' + index + ']　' + name) && rows[i].includes(direction), name)
      assert.ok(svg.includes('>' + expression + '</text>') && html.includes(expression), expression)
      const paths = edges.filter(edge => edge[1] === expression)
      assert.ok(paths.length > 0)
      assert.equal(paths.filter(edge => edge[2].includes('<polygon')).length, arrows, name)
    })
    assert.match(svg, />p6\/p7<\/text>/)
    assert.deepEqual([...html.matchAll(/<th scope="row">(.*?)<\/th>/g)].map(m => m[1]),
      ['矩形', '圆形', '●', '○', '⊕', '框内 /'])
    assert.match(html, /<td>J 组合.*无向.*M 匹配.*箭头<\/td>/)
  } finally {
    await server.close()
  }
})
