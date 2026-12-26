"""Focused check for the three demo candidate snapshots in the learning center.

Run with Python Playwright against the local Vite server (read-only, no backend).
Pass --shots <dir> to keep wide/narrow screenshots in that directory.
"""
import sys
from pathlib import Path
from playwright.sync_api import sync_playwright

URL = 'http://127.0.0.1:5173/src/features/relation-render/study/'
SHOTS = Path(sys.argv[sys.argv.index('--shots') + 1]) if '--shots' in sys.argv else None


def check_wide(browser):
    page = browser.new_page(viewport={'width': 1366, 'height': 900})
    page.set_default_timeout(6000)
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('request', lambda request: errors.append(request.method + ' ' + request.url)
            if request.method != 'GET' else None)
    page.goto(URL)
    tabs = page.locator('.study > nav button')
    tabs.nth(3).click()
    docs = page.locator('.f9ex nav button')
    docs.first.wait_for()
    assert docs.count() == 6
    texts = docs.all_inner_texts()
    assert texts[0].startswith('01') and '法人住所地' in texts[0]
    assert '参考案例' not in texts[0] and '房屋租赁合同纠纷' in texts[4]
    assert '合同纠纷' in texts[5]

    docs.nth(3).click()
    page.locator('.ex-meta').wait_for()
    meta = page.locator('.ex-meta').inner_text()
    for value in ('w_demo_01', 'dRev-demo-01', 'cRev-demo01-unified', 'P-01', 'ACTIVE', 'gRev-v1.2',
                  '[310, 641)', '0–331', '16 个要素哈希'):
        assert value in meta, (value, meta)
    assert '候选关系快照' in page.locator('.f9ex > p').first.inner_text()
    assert '16 个要素' in page.locator('.ex-columns h3').first.inner_text()

    # 原文 -> 图示 / 图示 -> 原文
    page.locator('[data-id="p_demo01_0008"]').click()
    assert page.locator('[data-id="p_demo01_0008"][aria-pressed=true]').count() == 1
    assert page.locator('[data-node="p_demo01_0008"][aria-pressed=true]').count() == 1
    page.locator('.ex-graph [data-node="p_demo01_0009"]').click()
    assert page.locator('[data-id="p_demo01_0009"][aria-pressed=true]').count() == 1
    assert '已定位 p9' in page.locator('.ex-columns [role=status]').inner_text()

    # 关系候选与依据（折叠面板），不伪造正式版本号
    details = page.locator('details.ex-relations')
    assert details.count() == 1 and '10 条 · 待人工审定 · 非教学发布' in details.locator('summary').inner_text()
    details.locator('summary').click()
    assert page.locator('[data-relation]').count() == 10
    assert 'J(p7, p8)' in page.locator('[data-relation="rc_demo01_01"]').inner_text()
    assert 'A(p14, p13)' in page.locator('[data-relation="rc_demo01_09"]').inner_text()
    assert not page.locator('[data-relation="rc_demo01_11"]').count()
    docs.nth(4).click()
    page.locator('[data-id="p_demo02_0001"]').wait_for()
    if not details.evaluate('e=>e.open'): details.locator('summary').click()
    assert page.locator('[data-relation]').count() == 6
    assert '仅就租期超限' in page.locator('[data-relation="rc_demo02_03"]').inner_text()
    docs.nth(3).click()
    page.locator('[data-id="p_demo01_0001"]').wait_for()
    body = page.locator('body').inner_text()
    assert 'rRev' not in body and 'finalId' not in body and '已发布教学' not in body
    if SHOTS:
        page.screenshot(path=str(SHOTS / 'demo-wide.png'), full_page=True)

    # 切篇：切换文书清除旧定位
    docs.nth(5).click()
    page.locator('[data-id="p_demo03_0001"]').wait_for()
    assert page.locator('.ex-columns [aria-pressed=true]').count() == 0
    assert page.locator('.ex-graph [aria-pressed=true]').count() == 0
    if not details.evaluate('e=>e.open'): details.locator('summary').click()
    assert page.locator('[data-relation]').count() == 4
    assert 'S(M(p4, p3), p5)' in page.locator('[data-relation="rc_demo03_04"]').inner_text()
    assert 'S(p8, p10)' in page.locator('[data-relation="rc_demo03_06"]').inner_text()
    meta3 = page.locator('.ex-meta').inner_text()
    assert 'w_demo_03' in meta3 and 'P-01' in meta3 and '0–344' in meta3
    page.locator('.ex-graph [data-node="p_demo03_0007"]').click()
    assert page.locator('[data-id="p_demo03_0007"][aria-pressed=true]').count() == 1

    # 类型页逐处定位：IS 三篇共 3 处（含非命题，仍可定位）
    tabs.nth(0).click()
    page.locator('[data-element="IS"] button').click()
    hits = page.locator('.study-list button')
    hits.first.wait_for()
    assert hits.count() == 3
    assert '6 篇授权示例中共 3 处' in page.locator('.study-results p[role=status]').inner_text()
    assert all('本案的争议焦点' in text for text in hits.all_inner_texts())
    hits.first.click()
    page.locator('[data-id="p_demo01_0001"][aria-pressed=true]').wait_for()
    assert page.locator('.study-results [data-node="p_demo01_0001"][aria-pressed=true]').count() == 1
    assert '已定位 p1 · 争议焦点' in page.locator('.study-results .ex-columns [role=status]').inner_text()

    # SM-C 三篇共 3 处；第二处落在 demo-02
    page.get_by_text('← 返回命中列表', exact=True).click()
    page.get_by_text('← 返回类型详情', exact=True).click()
    page.locator('[data-element="SM-C"] button').click()
    sc = page.locator('.study-list button')
    sc.first.wait_for()
    assert sc.count() == 3
    assert '涉案商铺租期约定为三十年' in sc.nth(1).inner_text()
    assert '[99, 112)' in sc.nth(1).inner_text()
    sc.nth(1).click()
    page.locator('[data-id="p_demo02_0003"][aria-pressed=true]').wait_for()
    assert page.locator('.study-results [data-node="p_demo02_0003"][aria-pressed=true]').count() == 1
    assert '2 / 3' in page.locator('.study-step strong').inner_text()

    # 同句多命中：demo-01 SF p10/p11 同一句两个命中，不去重
    page.get_by_text('← 返回命中列表', exact=True).click()
    page.get_by_text('← 返回类型详情', exact=True).click()
    page.locator('[data-element="SF"] button').click()
    sf = page.locator('.study-list button')
    sf.first.wait_for()
    assert sf.count() == 15
    first = sf.filter(has_text='[222, 241)')
    second = sf.filter(has_text='[241, 258)')
    assert first.count() == 1 and second.count() == 1
    assert '根据原告提交的欠条和转账记录可以认定，' in first.inner_text()
    assert '被告尚欠原告劳务报酬11000元，' in second.inner_text()
    first.click()
    page.locator('[data-id="p_demo01_0010"][aria-pressed=true]').wait_for()
    page.locator('.study-step button', has_text='下一处').click()
    page.locator('[data-id="p_demo01_0011"][aria-pressed=true]').wait_for()
    assert '/ 15' in page.locator('.study-step strong').inner_text()

    # 合法零命中（GM-O 在已授权示例中 0 处）
    page.get_by_text('← 返回命中列表', exact=True).click()
    page.get_by_text('← 返回类型详情', exact=True).click()
    page.locator('[data-element="GM-O"] button').click()
    assert '6 篇授权示例中共 0 处' in page.locator('.study-results p[role=status]').inner_text()
    assert '这些文书中暂无该类型标注。' in page.locator('.study-results').inner_text()

    # 只读：无写请求、无编辑控件
    assert page.locator('input, textarea, select, [contenteditable=true], form').count() == 0
    assert not errors, errors
    page.close()


def check_narrow(browser):
    page = browser.new_page(viewport={'width': 390, 'height': 844})
    page.set_default_timeout(6000)
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('request', lambda request: errors.append(request.method + ' ' + request.url)
            if request.method != 'GET' else None)
    page.goto(URL)
    page.locator('.study > nav button').nth(3).click()
    docs = page.locator('.f9ex nav button')
    docs.first.wait_for()
    assert docs.count() == 6
    docs.nth(4).click()
    page.locator('.ex-meta').wait_for()
    assert 'w_demo_02' in page.locator('.ex-meta').inner_text()
    page.locator('[data-id="p_demo02_0003"]').click()
    assert page.locator('[data-node="p_demo02_0003"][aria-pressed=true]').count() == 1
    page.locator('details.ex-relations summary').click()
    assert page.locator('[data-relation]').count() == 6
    assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
    assert page.evaluate("document.querySelector('.ex-graph').scrollWidth > document.querySelector('.ex-graph').clientWidth")
    if SHOTS:
        page.screenshot(path=str(SHOTS / 'demo-narrow.png'), full_page=True)
    assert page.locator('input, textarea, select, [contenteditable=true], form').count() == 0
    assert not errors, errors
    page.close()


with sync_playwright() as api:
    browser = api.chromium.launch(channel='msedge')
    check_wide(browser)
    print(1366, 'OK')
    check_narrow(browser)
    print(390, 'OK')
    browser.close()
