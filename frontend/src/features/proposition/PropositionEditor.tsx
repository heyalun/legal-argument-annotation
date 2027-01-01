import { useLayoutEffect, useMemo, useRef, useState, type MouseEventHandler } from 'react'
import { newIdempotencyKey } from '../../api/client'
import { elementGroup } from '../../elementGroup'
import { confirmAction } from '../platform/confirm'
import { ActionHint } from '../platform/ActionHint'
import { addElement, availableLabels, mergeElements, relabel, renumber, splitElement, validInterval,
  type AnnotationSource, type Element, type Interval } from './model'
import { initialElements } from './writeFlow'
import { findSentences, nativeOffset, rowName, sentenceRows, sourceOffset, type SentenceRow } from './sentenceRows'
import './proposition.css'

type Props = {
  source: AnnotationSource
  elements: Element[]
  onChange: (elements: Element[]) => void
  readOnly?: boolean
  busy?: boolean
  initialStart?: number
  jump?: { start16: number }
}

const newElementId = () => 'p_' + newIdempotencyKey()
const groups = [
  ['other', '非命题要素'], ['fact', '事实判断'], ['specific', '个别规范判断'], ['general', '一般规范判断'],
] as const

function excerpt(source: AnnotationSource, range: Interval) {
  return source.reasoningText.slice(range.start16, range.end16)
}

function revealSentence(box: HTMLDivElement | null, selector: string) {
  const active = box?.querySelector<HTMLElement>(selector)
  if (!box || !active) return
  const area = box.getBoundingClientRect(), target = active.getBoundingClientRect()
  if (target.top < area.top || target.bottom > area.bottom) {
    box.scrollTop += target.top - area.top - Math.max(0, (area.height - target.height) / 2)
  }
}

function SentenceFinder({ text, rows, at, onLocate, busy }: {
  text: string; rows: SentenceRow[]; at?: number; onLocate: (start?: number) => void; busy?: boolean
}) {
  const [query, setQuery] = useState('')
  const matches = useMemo(() => findSentences(text, rows, query), [text, rows, query])
  if (rows.length <= 10 && text.length <= 650) return null
  const index = matches.findIndex(r => r.start16 === at)
  function move(reverse: boolean) {
    if (!matches.length || busy) return
    const other = index === -1 ? (reverse ? matches.length - 1 : 0)
      : (index + (reverse ? -1 : 1) + matches.length) % matches.length
    onLocate(matches[other].start16)
  }
  function search(value: string) {
    setQuery(value)
    onLocate(findSentences(text, rows, value)[0]?.start16)
  }
  return <div className="pp-finder" role="search" aria-label="分句定位">
    <input type="search" value={query} aria-label="查找原文或按分句号定位" placeholder="查找原文或输入 #12 跳到分句"
      disabled={busy} onChange={event => search(event.target.value)} onKeyDown={event => {
        if (event.nativeEvent.isComposing) return
        if (event.key === 'Enter') { event.preventDefault(); move(event.shiftKey) }
        if (event.key === 'Escape') { event.preventDefault(); search('') }
      }} />
    <span role="status">{!query.trim() ? '' : !matches.length ? '未找到'
      : index === -1 ? matches.length + ' 处' : (index + 1) + ' / ' + matches.length}</span>
    <button type="button" disabled={busy || !matches.length} aria-label="上一个匹配分句" onClick={() => move(true)}>↑</button>
    <button type="button" disabled={busy || !matches.length} aria-label="下一个匹配分句" onClick={() => move(false)}>↓</button>
  </div>
}

export function CutPreview({source, onOpen, busy, onCapture, jump}: {
  jump?: { start16: number }
  onCapture?: MouseEventHandler<HTMLButtonElement>
  source: AnnotationSource; onOpen?: (start: number) => void; busy?: boolean
}) {
  const rows = useMemo(() => sentenceRows(source, []), [source])
  const [hit, setHit] = useState<number>()
  useLayoutEffect(() => { if (jump) setHit(jump.start16) }, [jump])
  const list = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => revealSentence(list.current, '[aria-current="location"]'), [hit, jump])
  return <>
    <SentenceFinder text={source.reasoningText} rows={rows} at={hit} onLocate={setHit} busy={busy} />
    <div ref={list} className="pp-sentences pp-preview" aria-label="已切分的裁判理由">
    {source.cutUnits.map((unit, index) => {
      const text = <><span className="pp-unit">分句 {index + 1}</span>
        <span className="pp-text">{excerpt(source, unit)}</span></>
      const current = hit === unit.start16 ? 'location' : undefined
      return onOpen ? <button aria-current={current} key={unit.unitId} type="button" className="pp-row" disabled={busy}
        onClickCapture={onCapture} onClick={() => onOpen(unit.start16)}>{text}<span className="pp-hint">选择</span></button>
        : <div key={unit.unitId} aria-current={current} className="pp-row">{text}</div>
    })}
    </div>
  </>
}

export function PropositionEditor({ source, elements, onChange, readOnly = false, busy = false, initialStart, jump }: Props) {
  const ordered = useMemo(() => renumber(elements), [elements])
  const rows = useMemo(() => sentenceRows(source, ordered), [source, ordered])
  const labels = useMemo(() => availableLabels(source), [source])
  const [position, setPosition] = useState(initialStart ?? rows.find(r => !r.item?.typeCode)?.start16 ?? 0)
  const [mode, setMode] = useState<'label' | 'split' | 'select'>('label')
  const [range, setRange] = useState<Interval | null>(null)
  const [error, setError] = useState('')
  const [previous, setPrevious] = useState<{elements: Element[]; start: number} | null>(null)
  const list = useRef<HTMLDivElement>(null)
  const original = useRef<HTMLTextAreaElement>(null)
  const index = Math.max(0, rows.findIndex(row => row.start16 <= position && row.end16 > position))
  const row = rows[index], next = rows[index + 1]
  const item = row?.item
  const missing = rows.filter(r => !r.item?.typeCode).length
  const labeled = rows.length - missing
  const chosen = labels.find(l => l.code === item?.typeCode)
  const text = row ? excerpt(source, row) : ''
  const selectionText = mode === 'split' ? text : source.reasoningText

  const precise = mode === 'select' && range && range.start16 < range.end16 ? range : null
  const hit = precise && ordered.find(el => el.start16 < precise.end16 && precise.start16 < el.end16)
  const same = hit && precise && hit.start16 === precise.start16 && hit.end16 === precise.end16
  const hitLabel = hit && labels.find(label => label.code === hit.typeCode)

  // A textarea normalizes CRLF, while the stored document keeps both code units.
  useLayoutEffect(() => {
    const field = original.current
    if (!field || mode !== 'select' || !row) return
    const start = nativeOffset(selectionText, row.start16)
    const end = nativeOffset(selectionText, row.end16)
    function sync() {
      if (!field) return
      const start16 = sourceOffset(selectionText, field.selectionStart)
      const end16 = sourceOffset(selectionText, field.selectionEnd)
      setRange(prev => prev?.start16 === start16 && prev.end16 === end16 ? prev : {start16, end16})
      setError('')
    }
    field.addEventListener('select', sync)
    field.addEventListener('selectionchange', sync)
    field.focus({preventScroll: true})
    field.setSelectionRange(start, end)
    sync()
    if (field.scrollHeight > field.clientHeight) {
      // Measure the wrapped prefix at the same width, including hard line breaks.
      const measure = field.cloneNode(false) as HTMLTextAreaElement
      measure.setAttribute('aria-hidden', 'true')
      measure.style.cssText = 'position:absolute;visibility:hidden;height:0;min-height:0;width:' +
        field.offsetWidth + 'px;overflow-y:scroll;pointer-events:none'
      measure.value = field.value.slice(0, start)
      field.after(measure)
      field.scrollTop = Math.max(0, measure.scrollHeight - field.clientHeight * 0.42)
      measure.remove()
    }
    return () => {
      field.removeEventListener('select', sync)
      field.removeEventListener('selectionchange', sync)
    }
  }, [mode, selectionText, row?.start16, row?.end16])

  // Keep the active sentence in its own scroller, without moving the page.
  useLayoutEffect(() => {
    revealSentence(list.current, '[aria-pressed="true"]')
  }, [position, mode, ordered.length, jump])

  function locate(at: number) {
    setPosition(at); setMode('label'); setRange(null); setError('')
  }
  // Jump in place. The editor, unsaved changes and undo history must survive.
  const lastJump = useRef(jump)
  useLayoutEffect(() => {
    if (jump && jump !== lastJump.current) locate(jump.start16)
    lastJump.current = jump
  }, [jump])
  function apply(change: () => Element[], at = row.start16) {
    if (readOnly || busy) return
    try {
      const updated = change()
      setPrevious({ elements, start: row.start16 })
      onChange(updated)
      locate(at)
    } catch (e) { setError(e instanceof Error ? e.message : String(e)) }
  }
  function ensure(data: Element[], part: SentenceRow) {
    return part.item ? data : addElement(source, data, {start16: part.start16, end16: part.end16}, newElementId())
  }
  function label(code: string) {
    if (item?.typeCode === code) return
    apply(() => ensure(ordered, row).map(el => el.start16 === row.start16 ? relabel(el, code) : el))
  }
  function nextMissing() {
    const target = rows.slice(index + 1).find(r => !r.item?.typeCode) ?? rows.find(r => !r.item?.typeCode)
    if (target) locate(target.start16)
  }
  function selectMode(value: typeof mode) {
    setMode(value); setRange(null); setError('')
  }
  function pick(area: HTMLTextAreaElement) {
    setRange({ start16: sourceOffset(selectionText, area.selectionStart), end16: sourceOffset(selectionText, area.selectionEnd) })
    setError('')
  }
  async function split() {
    if (!range) return
    const points = [...new Set([range.start16, range.end16])].filter(n => n > 0 && n < text.length)
    if (!points.length) { setError('请在这句话中间点击，或拖选其中一部分。'); return }
    if (item?.typeCode && !await confirmAction('拆分会清除 P' + item.displayNo + ' 的标签，请为新要素分别标注。', {title:'拆分要素', confirmLabel:'确认拆分'})) return
    apply(() => {
      let data = ensure(ordered, row)
      for (const point of points) {
        const offset = row.start16 + point
        const target = data.find(el => el.start16 < offset && el.end16 > offset)!
        data = splitElement(source, data, target.elementId, offset, [newElementId(), newElementId()])
      }
      return data
    }, row.start16 + Math.min(range.start16, text.length - 1))
  }
  async function merge() {
    if (!next) return
    const affected = [item, next.item].filter(el => el?.typeCode).map(el => 'P' + el!.displayNo)
    if (affected.length && !await confirmAction('合并后需重新标注。将清除 ' + affected.join('、') + ' 的原标签。', {title:'合并相邻要素', confirmLabel:'确认合并'})) return
    apply(() => {
      const data = ensure(ensure(ordered, row), next)
      const id = (at: number) => data.find(el => el.start16 === at)!.elementId
      return mergeElements(data, [id(row.start16), id(next.start16)], newElementId())
    })
  }
  function create() {
    if (!range || !validInterval(source.reasoningText, range)) return setError('请在原文中拖选一段文字。')
    if (hit) return locate(hit.start16)
    apply(() => addElement(source, ordered, range, newElementId()), range.start16)
  }
  if (!row) return <p className="notice notice-warn">当前版本没有可用的切分单元。</p>

  return <section className="pp-workbench" data-proposition-editor aria-label="命题标注工作台">
    <div className="pp-source">
      <header className="pp-line">
        <h3>裁判理由</h3>
        <span className="pp-hint">统一切分 {source.cutUnits.length} 句 · 已标 {labeled} 个要素
          {ordered.length > labeled && ' · 待补标签 ' + (ordered.length - labeled)}
        </span>
        {!readOnly && <button type="button" className="pp-link" title="将选中的原文建立为要素"
          disabled={busy} aria-pressed={mode === 'select'} onClick={() => selectMode(mode === 'select' ? 'label' : 'select')}>
          {mode === 'select' ? '返回分句' : '精确选文'}</button>}
      </header>
      {mode === 'label' && <SentenceFinder text={source.reasoningText} rows={rows} at={row.start16}
        busy={busy} onLocate={at => { if (at !== undefined) locate(at) }} />}
      {mode === 'select' && !readOnly ? <div className="pp-precise">
        <p>在原文中拖选文字，可精确到字或跨句选择。</p>
        <textarea ref={original} aria-label="裁判理由原文" className="pp-original" readOnly value={source.reasoningText} />
        <button type="button" className="btn btn-secondary" disabled={busy || !precise}
          onClick={create}>{hit ? '定位已有要素 P' + hit.displayNo : '建立要素并选择类型'}</button>
        {hit && !same && <p className="notice notice-error" role="alert">选区与 P{hit.displayNo} 重叠。可重新选文，或定位该要素后拆分。</p>}
        {error && <p className="notice notice-error" role="alert">{error}</p>}
      </div> : <div ref={list} className="pp-sentences" aria-label="分句与已标要素">
        {rows.map((part, i) => {
          const el = part.item, label = labels.find(l => l.code === el?.typeCode)
          return <button key={el?.elementId ?? 'u' + part.start16} type="button" className="pp-row"
            aria-pressed={index === i} onClick={() => locate(part.start16)} disabled={busy}>
            <span className="pp-unit">{rowName(part)}{el && <small>P{el.displayNo}</small>}</span>
            <span className="pp-text">{excerpt(source, part)}</span>
            <span className="pp-tag" data-element={el?.typeCode ? elementGroup(el.typeCode) : undefined}>
              {label ? label.code + ' · ' + label.nameZh : el ? '待补标签' : readOnly ? '未标注' : '待标注'}
            </span>
          </button>
        })}
      </div>}
    </div>
    <div className="pp-inspector">
      {mode === 'select' ? <>
        <header className="pp-line"><h3>选区预览</h3>
          {precise && <span className="pp-hint">原文区间 [{precise.start16}, {precise.end16})</span>}
        </header>
        <div className="pp-quote pp-selection" aria-live="polite">
          {precise ? excerpt(source, precise) : '请在原文中拖选文字。'}
        </div>
        {hit && <>
          <span className="pp-tag" data-element={hitLabel ? elementGroup(hitLabel.code) : undefined}>
            P{hit.displayNo} · {hitLabel ? hitLabel.code + ' · ' + hitLabel.nameZh : '待补标签'}
          </span>
          {!same && <div className="pp-quote">{excerpt(source, hit)}</div>}
        </>}
        {!hit && precise && <p className="pp-hint">建立要素不会改变统一分句。</p>}
      </> : <>
      <header className="pp-line">
        <h3>{readOnly ? '要素详情' : '标注面板'}</h3>
        <span className="pp-hint">{rowName(row)}{item && ' · P' + item.displayNo}</span>
        <div className="pp-nav">
          <button type="button" aria-label="上一段" disabled={!index || busy} onClick={() => locate(rows[index - 1].start16)}>‹</button>
          <button type="button" aria-label="下一段" disabled={!next || busy} onClick={() => locate(next.start16)}>›</button>
        </div>
      </header>
      <div className="pp-quote" aria-live="polite">{text}</div>
      {readOnly ? <>
        <span className="pp-tag" data-element={chosen && elementGroup(chosen.code)}>
          {chosen ? chosen.code + ' · ' + chosen.nameZh : '未标注'}</span>
        {item?.reason && <p>保留理由　{item.reason}</p>}
        <ActionHint state="readonly">当前版本只读，可切换分句查看标注</ActionHint>
      </> : mode === 'split' ? <div className="pp-split">
        <p>点击字间设置切点，或拖选一段单独拆出。统一分句保持不变。</p>
        <textarea autoFocus aria-label="在分句中选择切点" readOnly value={text}
          onSelect={e => pick(e.currentTarget)} onClick={e => pick(e.currentTarget)}
          onKeyUp={e => pick(e.currentTarget)} />
        {range && <p className="pp-pieces">{[text.slice(0,range.start16), text.slice(range.start16,range.end16), text.slice(range.end16)]
          .map((part,i) => part && <span key={i}>{part}</span>)}</p>}
        <div className="pp-line">
          <button className="btn btn-primary" type="button" disabled={!range || busy} onClick={split}>确认拆分</button>
          <button className="btn" type="button" disabled={busy} onClick={() => selectMode('label')}>取消</button>
        </div>
        {error && <p className="notice notice-error" role="alert">{error}</p>}
      </div> : <>
        <div className="pp-line pp-legend">
          <strong>选择要素类型</strong>
          <button type="button" className="pp-link" disabled={busy || !missing}
            onClick={nextMissing}>{missing ? '下一处待标注（' + missing + '）' : '全部已标注'}</button>
        </div>
        <div className="pp-groups">
          {groups.map(([key,title]) => {
            const options = labels.filter(l => elementGroup(l.code) === key)
            if (!options.length) return null
            return <div key={key} role="group" aria-label={title} data-element={key}>
              <h4>{title}</h4>
              <div>{options.map(l => <button key={l.code} type="button" disabled={busy}
                aria-pressed={chosen?.code === l.code} onClick={() => label(l.code)}>
                <b>{l.code}</b>{l.nameZh}</button>)}</div>
            </div>
          })}
        </div>
        {mode === 'label' && <>
          <div className="pp-line pp-tool-scope">
            <span>拆分和合并只影响当前草稿，统一分句不变。</span>
            <small className="pp-coordinates">原文区间 [{row.start16}, {row.end16})</small>
          </div>
          <div className="pp-tools" role="group" aria-label="调整草稿要素">
            <button type="button" disabled={busy || !!item && !chosen} onClick={() => label('')}>{item ? '清除标签' : '先编号'}</button>
            <button type="button" disabled={busy || text.length < 2} onClick={() => selectMode('split')}>拆分要素</button>
            <button type="button" disabled={busy || !next} onClick={merge}>与下一项合并</button>
            {item && <button type="button" className="pp-delete" disabled={busy} onClick={async () => {
              if (await confirmAction('删除 P' + item.displayNo + ' 后保留原分句，后续要素将自动重新编号。', {
                title:'删除要素',confirmLabel:'删除',danger:true
              })) apply(() => renumber(ordered.filter(el => el.elementId !== item.elementId)))
            }}>删除</button>}
            {previous && <button type="button" disabled={busy} onClick={() => {
              onChange(previous.elements); locate(previous.start); setPrevious(null)
            }}>撤销上一步</button>}
          </div>
          {item ? <label className="pp-reason">保留理由
            <input value={item.reason ?? ''} disabled={busy} placeholder="可选" onChange={e => {
              const value = e.target.value
              onChange(ordered.map(el => el === item ? {...el,reason:value} : el))
              setPrevious(null)
            }} />
          </label> : !ordered.length && !!source.cutUnits.length && <button type="button"
            className="pp-link" disabled={busy} onClick={() => apply(() => initialElements(source))}>为全部分句预先编号</button>}
          {error && <p className="notice notice-error" role="alert">{error}</p>}
        </>}
      </>}
      {(readOnly || mode === 'split') && <small className="pp-coordinates">原文区间 [{row.start16}, {row.end16})</small>}
      </>}
    </div>
  </section>
}
