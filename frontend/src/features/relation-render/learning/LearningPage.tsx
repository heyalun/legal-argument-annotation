import { Count } from '../paper/Count'
import { useEffect, useRef, useState, type ReactNode } from 'react'
import dictionary from '../../../../../contracts/input/label-dictionary.json'
import { ElementGuide } from '../element-guide/ElementGuide'
import { TeachingLegend } from '../TeachingLegend'
import '../study/study.css'
import './learning.css'
import { anchors, type Jump, type KnowledgePoint } from './knowledge'

type Version = Record<'exampleId'|'standardSetId'|'sRev'|'docId'|'dRev'|'gRev'|'cRev'|'pRev'|'rRev', string>
type Item = { id: string, typeCode: string, quoteHash: string, start16: number, end16: number }
type Detail = {
  version: Version, title: string, reasoningText: string, svg: string, items: Item[],
  coordinateBasis: string, reasoningRange: { start16: number, end16: number }
}
type Summary = Pick<Detail,'version'|'title'> & { count: number }
type Hit = { doc: Detail, item: Item }
type Directory = {
  entries: string[], availableActions: string[], gRev: string, guideVersion: string, dictionaryVersion: string
}
type Progress = { entryKey: string, version: Version|null, itemId: string|null, gRev: string }
type Props = {
  sessionKey: string, grantRevision: string, gRev: string, request: typeof fetch,
  target?: Jump
  resolvePoint?: (target: Jump, signal: AbortSignal) => Promise<KnowledgePoint | null>
  renderGuide?: (directory: Directory, tab: string, explore?: (code: string) => void) => ReactNode
}
const base = '/api/v1/teaching/learning/'
const exampleTab = '示例文书'

export function LearningPage(props: Props) {
  return <Session key={JSON.stringify([props.sessionKey, props.grantRevision, props.gRev, props.target])} {...props}/>
}

function Session({ gRev, request, renderGuide, target, resolvePoint }: Props) {
  const cover = useRef<DOMRect | null>(null)
  const reading = useRef<HTMLElement>(null)
  const shelfY = useRef<number | null>(null)
  const guideRoot = useRef<HTMLDivElement>(null)
  const hitList = useRef<HTMLElement>(null)
  const [point, setPoint] = useState<KnowledgePoint>()
  const [directory, setDirectory] = useState<Directory>()
  const [last, setLast] = useState<Progress>()
  const [tab, setTab] = useState('')
  const [query, setQuery] = useState('')
  const [rows, setRows] = useState<Summary[]>([])
  const [code, setCode] = useState('')
  const [hits, setHits] = useState<Hit[]>([])
  const [doc, setDoc] = useState<Detail>()
  useEffect(() => {
    const page = reading.current
    if (!page || !doc || code || shelfY.current === null) return
    page.scrollIntoView?.({block:'start'})
    const from = cover.current
    cover.current = null
    if (!from || !page.animate || !window.matchMedia?.('(prefers-reduced-motion: no-preference)').matches) return
    const to = page.getBoundingClientRect()
    page.animate([{opacity:.4,transformOrigin:'top left',
      transform:'translate('+(from.left-to.left)+'px,'+(from.top-to.top)+'px) scale('+Math.min(1,from.width/to.width)+')'},
      {opacity:1,transformOrigin:'top left',transform:'none'}],
      {duration:310,easing:'cubic-bezier(.2,.8,.3,1)'})
  },[doc,code])
  const [anchor, setAnchor] = useState('')
  const [selected, select] = useState('')
  const [failure, fail] = useState('')
  const [busy, loading] = useState(false)
  const active = useRef<AbortController | null>(null)
  const life = useRef<AbortController | null>(null)
  const writes = useRef(Promise.resolve())

  function clear() {
    setRows([]); setHits([]); setDoc(undefined); select('')
  }
  function reject(error: unknown) {
    active.current?.abort()
    life.current?.abort()
    clear(); setDirectory(undefined); setQuery(''); setLast(undefined); setCode('')
    fail(error === 404 || error === 403 || error === 401
      ? '当前内容不可访问，请重新进入学习中心。' : '学习材料加载失败，请重新进入。')
  }
  async function get<T>(path: string, signal: AbortSignal, params = {}): Promise<T> {
    const url = base + path + '?' + new URLSearchParams({ gRev, ...params })
    const res = await request(url, { signal, cache: 'no-store' })
    if (!res.ok) throw res.status
    const value = await res.json()
    signal.throwIfAborted()
    return value
  }
  function load(task: (signal: AbortSignal) => Promise<void>) {
    active.current?.abort()
    const { signal } = active.current = new AbortController()
    loading(true); clear()
    task(signal).catch(e => { if (!signal.aborted) reject(e) })
      .finally(() => { if (!signal.aborted) loading(false) })
  }
  function remember(entryKey: string, version: Version|null = null, itemId: string|null = null) {
    if (!directory?.availableActions.includes('PUT')) return
    const signal = life.current!.signal
    writes.current = writes.current.then(async () => {
      signal.throwIfAborted()
      const res = await request(base + 'progress', {
        method: 'PUT', signal, headers: { 'Content-Type': 'application/json', 'Idempotency-Key': crypto.randomUUID() },
        body: JSON.stringify({ entryKey, version, itemId, gRev })
      })
      if (!res.ok) throw res.status
    }).catch(e => { if (!signal.aborted) reject(e) })
  }
  useEffect(() => {
    life.current = new AbortController()
    load(async signal => {
      const d = await get<Directory>('entries', signal)
      if (d.gRev !== gRev || !d.availableActions.includes('GET')) throw 404
      let first = d.entries[0] ?? ''
      if (target) {
        if (!target.knowledgePointId.trim() || !gRev.trim() || target.gRev !== gRev || !resolvePoint) throw 404
        const result = await resolvePoint(target, signal)
        signal.throwIfAborted()
        if (!result || result.gRev !== gRev || result.knowledgePointId !== target.knowledgePointId ||
            !Object.hasOwn(anchors, result.entryKey) || !d.entries.includes(result.entryKey) || !result.code) throw 404
        first = result.entryKey
        setPoint(result)
      }
      const progress = await get<Progress[]>('progress', signal)
      signal.throwIfAborted()
      setLast(progress.filter(p => p.gRev === gRev && d.entries.includes(p.entryKey)).at(-1))
      setDirectory(d)
      setTab(first)
      if (first === exampleTab) browse()
    })
    return () => { active.current?.abort(); life.current?.abort() }
  }, [gRev])

  useEffect(() => {
    if (!point || !directory || busy) return
    const attr = anchors[point.entryKey]
    const matches = Array.from(guideRoot.current?.querySelectorAll<HTMLElement>('[' + attr + ']') ?? [])
      .filter(el => el.getAttribute(attr) === point.code)
    if (matches.length !== 1) return reject(404)
    const el = matches[0]
    el.tabIndex = -1
    el.focus()
    el.scrollIntoView({ block: 'center' })
    setPoint(undefined)
  }, [point, directory, busy])

  useEffect(() => {
    if (code && !busy && !doc) hitList.current?.scrollIntoView({ block: 'start' })
  }, [code, busy, doc])

  async function detail(row: Summary, signal: AbortSignal) {
    const id = encodeURIComponent(row.version.exampleId)
    const d = await get<Detail>('examples/' + id, signal)
    if (d.coordinateBasis !== 'REASONING_LOCAL' || d.version.gRev !== gRev ||
        d.reasoningRange.end16 - d.reasoningRange.start16 !== d.reasoningText.length ||
        !same(row.version, d.version)) throw 404
    const ids = new Set<string>()
    await Promise.all(d.items.map(async item => {
      const { id, start16, end16, quoteHash } = item
      if (!id || ids.has(id) || !Number.isSafeInteger(start16) || !Number.isSafeInteger(end16) ||
          start16 < 0 || end16 <= start16 || end16 > d.reasoningText.length ||
          !/^[0-9a-f]{64}$/.test(quoteHash)) throw 404
      ids.add(id)
      const text = d.reasoningText.slice(start16, end16)
      if (/[\uD800-\uDFFF]/u.test(text)) throw 404
      const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text))
      if (Array.from(new Uint8Array(hash), b => b.toString(16).padStart(2, '0')).join('') !== quoteHash) throw 404
    }))
    signal.throwIfAborted()
    return d
  }
  function browse(q = '') {
    load(async signal => setRows(await get<Summary[]>(q ? 'search' : 'examples', signal, q ? { q } : {})))
  }
  function resume(saved: Progress) {
    if (!directory?.entries.includes(saved.entryKey) || saved.gRev !== gRev) return
    setTab(saved.entryKey); setQuery(''); setCode(''); setAnchor('')
    const version = saved.version
    if (!version) {
      if (saved.entryKey === exampleTab) browse()
      else { active.current?.abort(); loading(false); clear() }
      return
    }
    if (!directory.entries.includes(exampleTab) || version.gRev !== gRev) return reject(404)
    setTab(exampleTab)
    load(async signal => {
      const list = await get<Summary[]>('examples', signal)
      const row = list.find(r=>same(version, r.version))
      if (!row) throw 404
      const current = await detail(row,signal)
      signal.throwIfAborted()
      if (saved.itemId !== null && !current.items.some(i=>i.id===saved.itemId)) throw 404
      setRows(list); setDoc(current); select(saved.itemId ?? '')
    })
  }
  function change(t: string) {
    setTab(t); setCode(''); setQuery(''); remember(t)
    if (t === exampleTab) browse()
    else { active.current?.abort(); loading(false); clear() }
  }
  function explore(typeCode: string) {
    setCode(typeCode)
    load(async signal => {
      const list = await get<Summary[]>('examples', signal, { typeCode })
      const groups = await Promise.all(list.filter(r => r.count).map(async row => {
        const path = 'examples/' + encodeURIComponent(row.version.exampleId) + '/occurrences'
        const result = await get<Pick<Detail,'version'|'items'>>(path, signal, { typeCode })
        const doc = await detail(row, signal)
        const matches = doc.items.filter(item => item.typeCode === typeCode)
        if (!same(result.version, doc.version) || result.items.length !== row.count ||
            matches.length !== row.count || matches.some((item, index) => {
              const hit = result.items[index]
              return hit.id !== item.id || hit.typeCode !== typeCode || hit.start16 !== item.start16 ||
                hit.end16 !== item.end16 || hit.quoteHash !== item.quoteHash
            })) throw 404
        return matches.map(item => ({ doc, item }))
      }))
      signal.throwIfAborted()
      setHits(groups.flat()); setRows(list)
    })
  }
  function open(d: Detail, id = '') {
    setDoc(d); select(id); remember(tab, d.version, id || null)
  }
  function jump(i: number) { setAnchor(hits[i].item.id); open(hits[i].doc, hits[i].item.id) }
  const index = hits.findIndex(h => h.doc === doc && h.item.id === anchor)
  if (!directory) return <p role="status">{failure || '正在读取学习目录…'}</p>
  function readExample(row: Summary, card: HTMLElement) {
    cover.current = card.getBoundingClientRect()
    shelfY.current = window.scrollY
    load(async signal => {
      const d = await detail(row, signal)
      signal.throwIfAborted()
      setRows(rows)
      open(d)
    })
  }
  const canExplore = directory.entries.includes(exampleTab)
  const guide = !tab || tab === exampleTab || code ? null : renderGuide ? renderGuide(directory, tab, canExplore ? explore : undefined)
    : directory.guideVersion !== 'v1.2' || directory.dictionaryVersion !== dictionary.contractVersion
      ? <p>该版本指南尚未加载。</p>
      : tab === '要素类型' ? <ElementGuide explore={canExplore ? explore : undefined}/> : <TeachingLegend/>
  return <div className="study learning">
    <nav aria-label="学习中心">{directory.entries.map(t =>
      <button key={t} aria-pressed={tab === t} onClick={() => change(t)}>{t}</button>)}</nav>
    <p>指南 {directory.guideVersion} · {gRev}{last && <>　上次浏览 · {last.entryKey}　<button disabled={busy} onClick={()=>resume(last)}>继续上次学习</button></>}</p>
    {busy ? <p role="status">正在读取授权示例…</p> : doc ? <section ref={reading} className="study-results paper-reading">
      <button onClick={() => { setDoc(undefined); select('')
        if (!code && shelfY.current !== null) {
          const top = shelfY.current
          requestAnimationFrame(()=>window.scrollTo({top,behavior:'instant'}))
        }
      }}>← 返回{code ? '命中列表' : '示例目录'}</button>
      {code && <div className="study-step">
        <button disabled={index <= 0} onClick={() => jump(index-1)}>上一处</button>
        <strong>{code}　{index+1} / {hits.length}</strong>
        <button disabled={index === hits.length-1} onClick={() => jump(index+1)}>下一处</button>
      </div>}
      <Reading doc={doc} selected={selected} choose={id => open(doc,id)} />
    </section> : code ? <section className="study-results" ref={hitList}>
      <button onClick={() => setCode('')}>← 返回类型详情</button>
      <h2>{code} · {rows.length} 篇授权示例中共 {hits.length} 处</h2>
      <div className="study-list">{hits.map(({doc:d,item:i},n) =>
        <button key={n} onClick={() => jump(n)}>{d.title} · {i.id}　[{i.start16}, {i.end16})　{d.reasoningText.slice(i.start16,i.end16)}</button>)}</div>
    </section> : tab === exampleTab ? <section className="study-results">
      <div className="case-heading">
        <h2>示例文书</h2>
        <span>案例库 / <em>{String(rows.length).padStart(2, '0')}</em></span>
        <form onSubmit={e => { e.preventDefault(); browse(query.trim()) }}>
          <input type="search" placeholder="搜索授权示例" aria-label="搜索授权示例" value={query} onChange={e => setQuery(e.target.value)}/>
          <button>搜索</button>
        </form>
      </div>
      {rows.length > 0 && <article className="case-cover">
        <span>裁判理由研读</span>
        <h3>{rows[0].title}</h3>
        <p>共 <Count value={rows[0].count}/>  个要素</p>
        <button onClick={e => readExample(rows[0],e.currentTarget.closest('article')!)}>开始阅读　→</button>
      </article>}
      {rows.length > 1 && <div className="case-shelf">{rows.map((row, index) =>
        <button key={row.version.exampleId} onClick={e => readExample(row,e.currentTarget)}>
          <em>{String(index + 1).padStart(2, '0')}</em>
          <strong>{row.title}</strong>
          <span>{row.count} 个要素　·　阅读案例 →</span>
        </button>)}</div>}
      {!rows.length && <p>没有符合条件的授权示例。</p>}
    </section> : tab && <div ref={guideRoot} className={tab === '关系类型' ? 'relations' : 'symbols'}>{guide}</div>}
  </div>
}

function same(a: Version,b: Version) {
  return (['exampleId','standardSetId','sRev','docId','dRev','gRev','cRev','pRev','rRev'] as const).every(k => !!a[k] && a[k] === b[k])
}

// Render a passive image. Only numeric proposition rectangles become interactive.
function Reading({ doc, selected, choose }: { doc: Detail, selected: string, choose: (id:string) => void }) {
  const source = new DOMParser().parseFromString(doc.svg, 'image/svg+xml')
  const boxes = Array.from(source.querySelectorAll('[data-node] rect'))
  const viewBox = source.documentElement.getAttribute('viewBox') ?? ''
  const current = doc.items.find(i => i.id === selected)
  const position = current ? doc.items.indexOf(current)+1 : 0
  const mark = useRef<HTMLButtonElement>(null)
  useEffect(() => { mark.current?.scrollIntoView({ block:'nearest' }) }, [doc, selected])
  return <>
    <h2>{doc.title}</h2>
    {doc.items.length > 0 && <div className="paper-progress" role="progressbar" aria-label="当前要素位置"
      aria-valuenow={position} aria-valuemin={0} aria-valuemax={doc.items.length}>
      <span style={{width:100*(position)/doc.items.length+'%'}}/>
    </div>}
    <p>{doc.version.standardSetId} · {doc.version.sRev} · {doc.version.cRev}
      {current && '　' + current.id + ' · ' + current.typeCode + ' · UTF-16 [' + current.start16 + ', ' + current.end16 + ')'}</p>
    <div className="compare">
      <div>{doc.items.map(i => <button key={i.id} ref={i === current ? mark : null}
          aria-pressed={i === current} onClick={() => choose(i.id)}>
        <b>{i.typeCode}</b>　{doc.reasoningText.slice(i.start16,i.end16)}
      </button>)}</div>
      {viewBox ? <svg viewBox={viewBox} aria-label="示例关系图">
        <image width="100%" height="100%" href={'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(doc.svg)}/>
        {boxes.map((r,n) => {
          const group = r.closest('[data-node]')!
          const ids = (group.getAttribute('data-origin') || group.getAttribute('data-node') || '').split(' ')
          const members = doc.items.filter(i => ids.includes(i.id))
          return members.map((i,k) => {
            const width = Number(r.getAttribute('width')) / members.length
            return <rect key={n+'-'+k} role="button" tabIndex={0} aria-label={i.id}
              x={Number(r.getAttribute('x')) + k*width} y={Number(r.getAttribute('y'))}
              width={width} height={Number(r.getAttribute('height'))}
              fill={selected === i.id ? '#ffb00055' : 'transparent'}
              onClick={() => choose(i.id)} onKeyDown={e => {
                if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); choose(i.id) }
              }}/>
          })
        })}
      </svg> : <p>该示例暂无图示。</p>}
    </div>
  </>
}
