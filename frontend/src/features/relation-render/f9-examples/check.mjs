// Run from frontend with Vite running. Pass the installed playwright-core module path.
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'

const { chromium } = await import(pathToFileURL(process.argv[2]).href)
const browser = await chromium.launch({ channel: 'chrome' })
try {
  const page = await browser.newPage({ viewport: { width: 1400, height: 900 } })
  page.setDefaultTimeout(4500)
  page.on('pageerror', error => console.error(error))
  await page.goto('http://127.0.0.1:5173/src/features/relation-render/f9-examples/')
  const tabs = page.locator('.f9ex nav button')
  await tabs.first().waitFor()
  assert.equal(await tabs.count(), 3)
  const data = await page.evaluate(async () => {
    const { examples, occurrences } = await import('./examples.ts')
    return { examples, facts: occurrences('SF') }
  })
  const items = data.examples.flatMap(doc => doc.items)
  assert.deepEqual(new Set(items.map(i => i.typeCode)), new Set(['SF','GF','SM','GM-L','GM-I']))
  assert.equal(data.facts.length, items.filter(i => i.typeCode === 'SF').length)
  const repeated = data.facts.filter(i => i.text.includes('本人签收') && i.documentId === 'parcel')
  assert.equal(repeated.length, 1)
  const parcel = data.examples[1]
  assert.equal(parcel.text.split('配送系统显示“本人签收”').length, 3)
  const relations = new Set()
  for (const [index, doc] of data.examples.entries()) {
    await tabs.nth(index).click()
    await page.locator('[data-id="' + doc.items[0].id + '"]').waitFor()
    assert.equal(await page.locator('.ex-columns [aria-pressed=true]').count(), 0)
    assert.equal(doc.items.map(i => doc.text.slice(i.start, i.end)).join(''), doc.text)
    for (const label of await page.locator('svg text').allTextContents()) {
      if (/^[SJAM]\(/.test(label)) relations.add(label[0])
    }
    const rows = page.locator('[data-id]')
    for (const [i, item] of doc.items.entries()) {
      const node = page.locator('[data-node="' + item.id + '"]')
      assert.equal(await rows.nth(i).locator('span').textContent(), doc.text.slice(item.start, item.end))
      await rows.nth(i).click()
      assert.equal(await node.getAttribute('aria-pressed'), 'true')
      await rows.nth((i+1) % doc.items.length).click()
      await node.press(i % 2 ? 'Space' : 'Enter')
      assert.equal(await rows.nth(i).getAttribute('aria-pressed'), 'true')
      assert.equal(await page.locator('.ex-columns [aria-pressed=true]').count(), 2)
    }
    await page.locator(`[data-node="${doc.items[1].id}"]`).click()
    assert.equal(await rows.nth(1).getAttribute('aria-pressed'), 'true')
    await page.screenshot({ path: 'wide' + index + '.png', fullPage:true })
  }
  assert.equal(relations.size, 4)
  await page.setViewportSize({ width:390, height:844 })
  await tabs.nth(1).click()
  await page.locator('[data-id="P-pattern"]').press('Enter')
  const target = page.locator('[data-node="P-pattern"]')
  assert.equal(await target.getAttribute('aria-pressed'), 'true')
  const box = await target.boundingBox()
  assert.ok(box.x >= 0 && box.x + box.width <= 390 && box.y >= 0 && box.y + box.height <= 844)
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.screenshot({ path:'narrow.png', fullPage:true })
  await page.locator('[data-node="P-log"]').click()
  assert.equal(await page.locator('[data-id="P-log"]').getAttribute('aria-pressed'), 'true')
  console.log('PASS', items.length, 'propositions', [...relations])
} finally {
  await browser.close()
}
