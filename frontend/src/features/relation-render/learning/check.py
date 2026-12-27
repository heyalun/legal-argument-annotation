"""From frontend with local Vite on port 5189. In-memory teaching responses only."""
from playwright.sync_api import sync_playwright
import json
from pathlib import Path

contract = json.loads((Path(__file__).resolve().parents[5] /
                       'contracts/relation-render/learning.json').read_text(encoding='utf8'))
assert contract['versionFields'] == ['exampleId','standardSetId','sRev','docId','dRev','gRev','cRev','pRev','rRev']
assert contract['itemFields'] == ['id','typeCode','start16','end16','quoteHash']
assert contract['coordinateBasis'] == 'REASONING_LOCAL'
assert contract['apiPrefix'] == '/api/v1/teaching/learning'


fixture = """
import React from '/node_modules/.vite/deps/react.js'
import Client from '/node_modules/.vite/deps/react-dom_client.js'
import '/src/styles.css'
import '/src/features/relation-render/paper/theme.css'
import {knowledgePointHref,learningJump} from '/src/features/relation-render/learning/knowledge.ts'
import {LearningPage} from '/src/features/relation-render/learning/LearningPage.tsx'
import svg from '/src/features/relation-render/f9-examples/venue.svg?raw'
const root = Client.createRoot(document.body)
const entries = ['要素类型','关系类型','图示符号','示例文书']
window.writes = []
window.mount = (sessionKey, grantRevision, gRev='G1',target) => {
  const request = async (path, options) => {
    const { pathname, searchParams } = new URL(path,location.origin)
    const route = pathname.split('/learning/')[1]
    if (searchParams.has('userId')) throw Error()
    if (options.method === 'PUT') {
      if (route !== 'progress' || !options.headers['Idempotency-Key']) throw Error()
      writes.push(JSON.parse(options.body))
      return new Response()
    }
    if (route === 'progress') return Response.json(grantRevision.startsWith('resume')
      ? [{entryKey:'示例文书',gRev,itemId:'P-home',version:{exampleId:'0',standardSetId:'教学标准',
        sRev:'s1',docId:'doc0',dRev:grantRevision==='resume-old'?'old':'d1',cRev:'c1',pRev:'p1',rRev:'r1',gRev}}]
      : [{entryKey:'关系类型',gRev,version:null,itemId:null}])
    if (route === 'entries') return Response.json({ gRev, entries, guideVersion:gRev==='G1'?'v1.2':'vNext',
      dictionaryVersion:'v1.4', availableActions:['GET','PUT'] })
    if (grantRevision === 'revoked') return new Response('', {status:404})
    const docs = ['甲','乙'].map((name,n) => ({
      version:{exampleId:String(n),standardSetId:'教学标准',sRev:'s1',docId:'doc'+n,dRev:'d1',cRev:'c1',pRev:'p1',rRev:'r1',gRev},
      title:name+'篇 · '+sessionKey, reasoningText:'😀合同成立。合同成立。依法履行。应当付款。', coordinateBasis:'REASONING_LOCAL',
      reasoningRange:{start16:65,end16:87}, svg,
      items:[{id:'U0',typeCode:'Non-O',start16:0,end16:2},
        {id:'P-company',typeCode:'SF',start16:2,end16:7},{id:'P-home',typeCode:'SF',start16:7,end16:12},
        {id:'P-rule',typeCode:'GM-L',start16:12,end16:17},{id:'P-court',typeCode:'SM',start16:17,end16:22}]
    }))
    for (const doc of docs) for (const item of doc.items) {
      const quote = doc.reasoningText.slice(item.start16,item.end16)
      const hash = await crypto.subtle.digest('SHA-256',new TextEncoder().encode(quote))
      item.quoteHash = Array.from(new Uint8Array(hash),b=>b.toString(16).padStart(2,'0')).join('')
    }
    if (grantRevision === 'tampered') docs[0].items[0].quoteHash = '0'.repeat(64)
    if (route === 'search' && searchParams.get('q') === 'slow')
      await new Promise(resolve => window.release = resolve)
    if (route === 'examples' || route === 'search') return Response.json(docs
      .filter(d => d.title.includes(searchParams.get('q') || ''))
      .map(({version,title,items}) => ({version,title,count:items.filter(i =>
        !searchParams.has('typeCode') || i.typeCode===searchParams.get('typeCode')).length})))
    const d=docs[Number(route.split('/')[1])]
    return Response.json(route.endsWith('occurrences') ?
      {version:d.version,items:d.items.filter(i=>i.typeCode===searchParams.get('typeCode'))}:d)
  }
  const resolvePoint = async t => grantRevision==='deny' ? null : {...t, entryKey:'关系类型',
    code:grantRevision==='unknown'?'?':'M', gRev:grantRevision==='stale'?'G0':gRev}
  root.render(React.createElement(LearningPage, {sessionKey,grantRevision,gRev,request,target,resolvePoint}))
}
window.link = knowledgePointHref('G1',new Set(['kp_1']))
window.follow = (grant,href) => {
  const target=learningJump(new URLSearchParams(href.split('?')[1]))
  mount('学员一',grant,'G1',target)
}
mount('学员一','active')
"""

print('launching',flush=True)
with sync_playwright() as api:
    browser = api.chromium.launch(channel='msedge',timeout=12000,args=['--no-proxy-server'])
    p = browser.new_page(viewport={'width':1120,'height':760})
    print('loaded',flush=True)
    p.set_default_timeout(5000)
    p.on('pageerror', lambda err: print(err))
    p.route('**/fixture', lambda route: route.fulfill(content_type='text/html', body='<html><body></body></html>'))
    p.goto('http://127.0.0.1:5189/fixture')
    p.evaluate("window.$RefreshReg$=()=>{};window.$RefreshSig$=()=>t=>t;window.__vite_plugin_react_preamble_installed__=true")
    p.evaluate("document.body.replaceChildren()")
    p.add_script_tag(type='module', content=fixture)
    def click(name):
        print(name,flush=True)
        p.get_by_role('button',name=name,exact=True).click()
    def see(s):
        p.get_by_text(s).first.wait_for()
    see('要素类型知识库')
    see('上次浏览 · 关系类型')
    assert p.evaluate("writes.length === 0")
    assert p.evaluate("link('other') === undefined")
    p.evaluate("const a=document.createElement('a');a.href=link('kp_1');a.textContent='查看知识点';document.body.append(a)")
    p.get_by_text('查看知识点').click()
    p.evaluate("follow('valid',location.hash)")
    p.wait_for_function("document.activeElement.dataset.relationCode==='M'")
    for grant, url in [('deny','location.hash'),('stale','location.hash'),('unknown','location.hash'),
                       ('duplicate',"location.hash+'&gRev=G1'"),('wrong',"location.hash.replace('G1','G2')")]:
        p.evaluate(f"follow('{grant}',{url})")
        see('当前内容不可访问')
        assert not p.locator('[data-relation-code]').count()
        p.evaluate("mount('学员一','active')")
        see('要素类型知识库')
    assert p.evaluate('writes.length === 0')
    click('关系类型')
    see('按编号读图')
    click('图示符号')
    see('符号速查')
    click('示例文书')
    p.locator('input').fill('甲')
    click('搜索')
    see('甲篇')
    assert '乙篇' not in p.inner_text('body')
    click('开始阅读　→')
    click('P-home')
    see('[7, 12)')
    click('要素类型')
    p.locator('[data-element="SF"] button').click()
    see('共 4 处')
    p.locator('.study-list button').first.click()
    see('[2, 7)')
    click('下一处')
    see('[7, 12)')
    p.screenshot(path='positions.png', full_page=True)
    click('下一处')
    see('乙篇')
    click('← 返回命中列表')
    click('示例文书')
    p.locator('input').fill('slow')
    click('搜索')
    p.wait_for_function('!!window.release')
    p.evaluate("mount('学员二','active')")
    see('要素类型知识库')
    p.evaluate("release()")
    click('示例文书')
    see('甲篇 · 学员二')
    assert '学员一' not in p.inner_text('body')
    p.evaluate("mount('学员二','active','G2')")
    see('该版本指南尚未加载')
    assert '要素类型知识库' not in p.inner_text('body')
    p.evaluate("mount('学员二','revoked')")
    see('要素类型知识库')
    assert '学员二' not in p.inner_text('body')
    click('示例文书')
    see('当前内容不可访问')
    assert '合同成立' not in p.inner_text('body')
    assert p.evaluate("writes.some(w=>w.itemId==='P-home') && writes.every(w=>!w.userId)")
    p.screenshot(path='revoked.png')
    p.evaluate("mount('学员二','tampered')")
    see('要素类型知识库')
    click('示例文书')
    p.locator('.case-shelf button').filter(has_text='甲篇').click()
    see('当前内容不可访问')
    assert '合同成立' not in p.inner_text('body')
    count = p.evaluate('writes.length')
    p.evaluate("mount('学员二','resume')")
    see('要素类型知识库')
    click('继续上次学习')
    see('[7, 12)')
    assert p.evaluate('writes.length') == count
    p.evaluate("mount('学员二','resume-old')")
    see('要素类型知识库')
    click('继续上次学习')
    see('当前内容不可访问')
    assert '合同成立' not in p.inner_text('body')
    assert p.evaluate('writes.length') == count
    print('PASS four entries, search, graph, repeated positions, switch, revoke, progress, resume')
    browser.close()
