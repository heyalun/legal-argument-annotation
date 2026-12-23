import { useLayoutEffect, useRef, useState } from 'react'
import { examples, types } from './examples'
import './examples.css'

type Example = typeof examples[number]

export function Examples() {
  const [doc, change] = useState(examples[0])
  return <section className="f9ex" aria-label="示例文书">
    <header><strong>法律论证研习　/　示例文书</strong><span>指南 v1.2 修订版</span></header>
    <nav aria-label="合成教学文书">
      {examples.map((entry, index) =>
        <button key={entry.documentId} aria-pressed={doc === entry} onClick={() => change(entry)}>
          <small>0{index + 1}</small>{entry.title}
        </button>)}
    </nav>
    <Reader key={doc.documentId} doc={doc} />
  </section>
}

function Reader({ doc }: { doc: Example }) {
  const graph = useRef<HTMLDivElement>(null)
  const original = useRef<HTMLDivElement>(null)
  const [selected, select] = useState('')
  const current = doc.items.find(item => item.id === selected)

  // Only checked-in SVG produced by Generate.java. Never insert user-supplied markup.
  useLayoutEffect(() => {
    const host = graph.current!
    host.innerHTML = doc.svg
    const svg = host.querySelector('svg')!
    svg.style.width = svg.viewBox.baseVal.width + 'px'
    for (const item of doc.items) {
      const node = host.querySelector<SVGGElement>('[data-node="' + item.id + '"]')!
      node.setAttribute('role', 'button')
      node.setAttribute('tabindex', '0')
      node.setAttribute('aria-label', 'p' + item.displayNo + ' ' + types[item.typeCode])
      node.onclick = () => {
        select(item.id)
        original.current?.querySelector('[data-id="' + item.id + '"]')
          ?.scrollIntoView({ block: 'nearest' })
      }
      node.onkeydown = event => {
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault()
          node.dispatchEvent(new MouseEvent('click'))
        }
      }
    }
    return () => host.replaceChildren()
  }, [doc])

  useLayoutEffect(() => {
    for (const node of graph.current!.querySelectorAll('[data-node][role="button"]')) {
      node.setAttribute('aria-pressed', String(node.getAttribute('data-node') === selected))
    }
  }, [selected])

  return <>
    <h2>{doc.question}</h2>
    <p>合成教学文书 · 只读　选取原文或图中命题框，查看对应位置。键盘可用 Tab、回车或空格。</p>
    <div className="ex-columns">
      <section ref={original}>
        <h3>说理原文 <small>{doc.items.length} 个命题</small></h3>
        {doc.items.map(item =>
          <button key={item.id} data-id={item.id} aria-pressed={selected === item.id}
            onClick={() => {
              select(item.id)
              graph.current?.querySelector('[data-node="' + item.id + '"]')
                ?.scrollIntoView({ block: 'nearest', inline: 'center' })
            }}>
            <b>p{item.displayNo}</b><small>{item.typeCode}　{types[item.typeCode]}</small>
            <span>{doc.text.slice(item.start, item.end)}</span>
          </button>)}
      </section>
      <section>
        <h3>论证图示 <small role="status">{current
          ? '已定位 p' + current.displayNo + ' · ' + types[current.typeCode] : '请选择命题'}</small></h3>
        <div className="ex-graph" ref={graph} />
      </section>
    </div>
  </>
}
