import { Fragment, useLayoutEffect, useRef, useState } from 'react'
import { newIdempotencyKey } from '../../api/client'
import { addElement, availableLabels, mergeElements, relabel, renumber, splitElement,
  type AnnotationSource, type Element } from './model'
import './proposition.css'

type Props = {
  source: AnnotationSource
  elements: Element[]
  onChange: (elements: Element[]) => void
  readOnly?: boolean
}

const newElementId = () => 'p_' + newIdempotencyKey()

export function PropositionEditor({ source, elements, onChange, readOnly = false }: Props) {
  const original = useRef<HTMLTextAreaElement>(null)
  const [reading, setReading] = useState(false)
  const [tool, setTool] = useState<{left:number;top:number} | null>(null)
  const mirror = useRef<HTMLDivElement>(null)
  const list = useRef<HTMLDivElement>(null)
  const [current, setCurrent] = useState('')
  function sync() {
    const area = original.current!, copy = mirror.current!
    copy.style.width = area.clientWidth+'px'
    copy.style.height = area.clientHeight+'px'
    copy.scrollTop = area.scrollTop
    setTool(null)
    const marks = Array.from(copy.querySelectorAll('mark'))
    const next = marks.find(m => m.offsetTop + m.offsetHeight > area.scrollTop)
    if (!next || reading || area.scrollHeight <= area.clientHeight) return
    const row = list.current?.querySelectorAll('article')[marks.indexOf(next)]
    if (row && list.current && list.current.scrollHeight > list.current.clientHeight)
      list.current.scrollTop += row.getBoundingClientRect().top-list.current.getBoundingClientRect().top-50
  }
  function create() {
    setTool(null)
    edit(() => {
      if (!original.current) return elements
      return addElement(source, elements, { start16: original.current.selectionStart,
        end16: original.current.selectionEnd }, newElementId())
    })
  }
  const [message, setMessage] = useState('')
  const [splitAt, setSplitAt] = useState<Record<string, string>>({})
  useLayoutEffect(() => {
    const area = original.current
    if (!area || typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(sync)
    observer.observe(area)
    return () => observer.disconnect()
  }, [reading])
  const labels = availableLabels(source)
  const ordered = renumber(elements)
  function edit(operation: () => Element[]) {
    if (readOnly) return
    try {
      onChange(operation())
      setMessage('')
    } catch (error) {
      setMessage(error instanceof Error ? error.message : String(error))
    }
  }
  return <section className="proposition-editor" data-proposition-editor data-reading={reading}>
    <div className="panel">
      <h2>裁判理由原文</h2>
      <p className="muted">{source.dRev} · {source.gRev} · {source.cRev}</p>
      <button type="button" className="btn" aria-pressed={reading} onClick={()=>{setReading(!reading);setTool(null)}}>
        {reading?'退出专注阅读':'专注阅读'}
      </button>
      <div className="paper-source">
        <div ref={mirror} className="paper-mirror" aria-hidden="true">
          {ordered.map((item,i)=><Fragment key={item.elementId}>
            {source.reasoningText.slice(ordered[i-1]?.end16 ?? 0,item.start16)}<mark data-current={current===item.elementId}>{source.reasoningText.slice(item.start16,item.end16)}</mark>
          </Fragment>)}{source.reasoningText.slice(ordered.at(-1)?.end16 ?? 0)}
        </div>
      <textarea onScroll={sync} onPointerDown={()=>{setTool(null);setCurrent('')}}
        onKeyDown={()=>setTool(null)} onBlur={e=>{if (!e.relatedTarget?.closest('.paper-selection')) setTool(null)}}
        onPointerUp={e=>{
          const area = e.currentTarget, box = area.getBoundingClientRect()
          const left = Math.max(0,Math.min(area.clientWidth-120,e.clientX-box.left-52))
          const top = e.clientY-box.top
          requestAnimationFrame(()=>{
            if (area === document.activeElement && area.selectionStart !== area.selectionEnd && !readOnly)
              setTool({left,top:top>62?top-58:top+18})
          })
        }} ref={original} readOnly className="proposition-original" aria-label="裁判理由原文"
        value={source.reasoningText} />
      {tool && !readOnly && <button className="btn paper-selection" type="button" style={tool}
        onMouseDown={e=>e.preventDefault()} onClick={create}>＋ 建立要素</button>}
      </div>
      {!readOnly && <button className="btn btn-secondary" type="button" onClick={create}>将选中的原文建立为要素</button>}
      {reading && message && <p role="alert">{message}</p>}
      <details>
        <summary>统一切割版（{source.cutUnits.length} 个单元）</summary>
        <ol>{source.cutUnits.map((unit) => <li key={unit.unitId}>
          {source.reasoningText.slice(unit.start16, unit.end16)} [{unit.start16}, {unit.end16})
        </li>)}</ol>
      </details>
    </div>
    <div ref={list} className="panel">
      <h2>要素列表（{ordered.length}）</h2>
      {!reading && message && <p className="notice notice-error" role="alert">{message}</p>}
      {readOnly && <p className="muted">当前版本只读。</p>}
      {ordered.map((element, index) => <article className="proposition-element" key={element.elementId}>
        <div className="proposition-element-header">
          <strong>{element.displayNo}</strong>
          <span className="muted">[{element.start16}, {element.end16})</span>
          <button className="btn btn-ghost" type="button" onClick={() => {
            setCurrent(element.elementId)
            original.current?.focus()
            const mark = mirror.current?.querySelectorAll('mark')[index]
            if (original.current && mark) original.current.scrollTop = mark.offsetTop-original.current.clientHeight/3
            original.current?.setSelectionRange(element.start16, element.end16)
          }}>定位原文</button>
        </div>
        <p>{source.reasoningText.slice(element.start16, element.end16)}</p>
        <label>标签
          <select value={element.typeCode} disabled={readOnly} onChange={(event) => {
            const code = event.target.value
            edit(() => ordered.map((item) => item.elementId === element.elementId ? relabel(item, code) : item))
          }}>
            <option value="">待补标签</option>
            {labels.map((label) => <option key={label.code} value={label.code}>
              {label.code} · {label.nameZh}
            </option>)}
          </select>
        </label>
        <label>人工保留理由
          <input value={element.reason ?? ''} disabled={readOnly} onChange={(event) => {
            const reason = event.target.value
            edit(() => ordered.map((item) => item.elementId === element.elementId ? { ...item, reason } : item))
          }} />
        </label>
        {!readOnly && <div className="proposition-element-actions">
          <input aria-label={'拆分位置 ' + element.displayNo} type="number"
            min={element.start16 + 1} max={element.end16 - 1}
            placeholder="UTF-16 拆分点" value={splitAt[element.elementId] ?? ''}
            onChange={(event) => setSplitAt({ ...splitAt, [element.elementId]: event.target.value })} />
          <button className="btn btn-secondary" type="button" onClick={() => edit(() =>
            splitElement(source, ordered, element.elementId, Number(splitAt[element.elementId]),
              [newElementId(), newElementId()]))}>拆分</button>
          <button className="btn btn-secondary" type="button"
            disabled={!ordered[index + 1] || ordered[index + 1].start16 !== element.end16}
            onClick={() => edit(() => mergeElements(ordered,
              [element.elementId, ordered[index + 1].elementId], newElementId()))}>与下一项合并</button>
          <button className="btn btn-ghost" type="button" onClick={() => edit(() =>
            renumber(ordered.filter((item) => item.elementId !== element.elementId)))}>删除</button>
        </div>}
      </article>)}
      {ordered.length === 0 && <p className="muted">尚未建立要素。</p>}
    </div>
  </section>
}
