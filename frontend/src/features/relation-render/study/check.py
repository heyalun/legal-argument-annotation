"""Run with Python Playwright and Edge against local Vite. No production data."""
from pathlib import Path
from playwright.sync_api import sync_playwright

url = 'http://127.0.0.1:5173/src/features/relation-render/study/'
fixture = """
const root = createRoot(document.getElementById('study'))
const quote = '被告应支付报酬。'
const make = (documentId, start, count) => ({
  documentId, guide: 'v1.2', revision: 'a', title: documentId,
  text: (start ? '😀' + '甲'.repeat(start - 2) : '') + quote.repeat(count),
  svg: '', items: Array.from({length: count}, (_, n) => ({
    documentId, id: 'P-' + n, typeCode: 'SM', displayNo: n + 1,
    start: start + n * 8, end: start + n * 8 + 8
  }))
})
const docs = [make('甲篇',65,2), make('乙篇',0,1)]
window.show = (revision, version='v1.2') => root.render(createElement(Study, {
  documents: revision === 0 ? [] : revision ? docs.map(doc => ({...doc, revision})) : null, version
}))
show('a')
"""


def check(browser, width):
    page = browser.new_page(viewport={'width': width, 'height': 900})
    page.set_default_timeout(5000)
    errors = []
    page.on('pageerror', lambda e: errors.append(str(e)))
    page.on('request', lambda r: errors.append(r.url) if r.method != 'GET' else None)
    click = lambda text: page.get_by_text(text, exact=True).click()
    find = page.locator
    page.goto(url)
    click('关系类型')
    assert find('.rr-notes article').count() == 5
    click('图示符号')
    assert find('caption').is_visible()
    click('示例文书')
    find('.f9ex nav button').nth(1).click()
    find('[data-id]').first.click()
    assert find('svg [aria-pressed=true]').count() == 1
    find('.f9ex nav button').last.click()
    assert not find('.f9ex [data-id][aria-pressed=true]').count()
    click('要素类型')
    find('[data-element="SM"] button').click()
    find('.study-list button').nth(1).click()
    assert find('[data-node="P-result"][aria-pressed=true]').count() == 1
    assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
    page.screenshot(path=str(Path.cwd() / f'study-{width}.png'), full_page=True)
    find('[data-node="P-mail"]').click()
    assert find('[data-id="P-mail"][aria-pressed=true]').count() == 1
    click('上一处')
    assert find('[data-id="P-court"][aria-pressed=true]').count() == 1
    if width == 390:
        assert not errors, errors
        page.close()
        return

    def replace(route):
        response = route.fetch()
        script = response.text()
        i = script.index("createRoot(document.")
        route.fulfill(response=response, body=script[:i] + fixture)

    page.route('**/study/*html-proxy*', replace)
    page.reload()
    sm = find('[data-element="SM"] button')
    sm.click()
    hits = find('.study-list button')
    assert [row.splitlines()[0].split('[')[1] for row in hits.all_inner_texts()] == [
        '65, 73)', '73, 81)', '0, 8)']
    assert all('被告应支付报酬。' in row for row in hits.all_inner_texts())
    hits.nth(1).click()
    assert find('[data-id="P-1"][aria-pressed=true]').is_visible()
    assert '无图节点' in find('[role=status]').inner_text()
    click('← 返回命中列表')
    assert hits.nth(1).evaluate('el => el === document.activeElement')
    click('← 返回类型详情')
    assert sm.evaluate('el => el === document.activeElement')
    find('[data-element="IS"] button').click()
    assert '共 0 处' in find('[role=status]').inner_text()
    click('← 返回类型详情')
    for revision in ('b', None):
        sm.click()
        hits.first.click()
        page.evaluate('revision => show(revision)', revision)
        sm.wait_for()
        assert not find('[data-id]').count()
    sm.click()
    assert '访问权限' in find('[role=status]').inner_text()
    assert '被告应支付报酬' not in find('body').inner_text()
    page.evaluate("show(0)")
    sm.click()
    assert '0 篇授权示例中共 0 处' in find('[role=status]').inner_text()
    click('示例文书')
    assert '暂无示例文书' in find('[role=status]').inner_text()
    assert not find('.f9ex').count()
    page.evaluate("show('b','old')")
    page.get_by_text('尚未加载', exact=False).wait_for()
    assert not errors, errors
    page.close()


with sync_playwright() as api:
    browser = api.chromium.launch(channel='msedge')
    for size in (1366, 390):
        check(browser, size)
        print(size, 'OK')
    browser.close()
