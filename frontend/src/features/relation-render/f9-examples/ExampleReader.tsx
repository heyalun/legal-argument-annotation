import { useLayoutEffect, useRef, useState } from 'react'
import { examples, types, type ExampleDocument } from './examples'
import './examples.css'

export function Examples({ documents = examples }: { documents?: ExampleDocument[] } = {}) {
  const [doc, change] = useState(documents[0])
  return <section className="f9ex" aria-label="示例文书">
    <header>
      <strong>法律论证研习　/　示例文书</strong>
      <span>指南 v1.2 修订版{doc.candidate ? ' · 候选快照（待人工审定）' : ''}</span>
    </header>
    <nav aria-label="示例文书">
      {documents.map((entry, index) =>
        <button key={entry.documentId} aria-pressed={doc === entry} onClick={() => change(entry)}>
          <small>{String(index + 1).padStart(2, '0')}</small>{entry.title}
        </button>)}
    </nav>
    <Reader key={doc.documentId} doc={doc} />
  </section>
}

export function Reader({ doc, initialId = '' }: { doc: ExampleDocument; initialId?: string }) {
  const graph = useRef<HTMLDivElement>(null)
  const original = useRef<HTMLDivElement>(null)
  const [selected, select] = useState(initialId)
  const [nodes, setNodes] = useState<string[]>([])
  const current = doc.items.find(item => item.id === selected)
  const candidate = doc.candidate

  // Only checked-in SVG produced by Generate.java / GenerateCandidates.java. Never insert user-supplied markup.
  useLayoutEffect(() => {
    const host = graph.current!
    host.innerHTML = doc.svg
    const svg = host.querySelector('svg')
    if (!svg) return
    const linked: string[] = []
    svg.style.width = svg.viewBox.baseVal.width + 'px'
    for (const item of doc.items) {
      const node = host.querySelector<SVGGElement>('[data-node="' + item.id + '"]')
      if (!node) continue
      linked.push(item.id)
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
    setNodes(linked)
    return () => host.replaceChildren()
  }, [doc])

  useLayoutEffect(() => {
    for (const node of graph.current!.querySelectorAll('[data-node][role="button"]')) {
      node.setAttribute('aria-pressed', String(node.getAttribute('data-node') === selected))
    }
  }, [selected])

  return <>
    <h2>{doc.question}</h2>
    <p><span className="badge badge-locked">只读</span> {candidate
      ? '脱敏教学示例 · 候选关系快照（非正式定稿，待人工审定）'
      : '合成教学文书'}　选取原文或图中命题框，查看对应位置。键盘可用 Tab、回车或空格。</p>
    {candidate && <p className="ex-meta">
      <span>{candidate.workId} · {candidate.dRev} · {candidate.cRev} · {candidate.pRev}（{candidate.pRevStatus} / seq {candidate.pRevSequence}）· {candidate.gRev}</span>
      <span>裁判理由全文 [{candidate.reasoningRange.start16}, {candidate.reasoningRange.end16}) · 本文局部区间 0–{candidate.reasoningLength16} · 局部 UTF-16 半开 [start16, end16) · 已校验 {candidate.coverage.quoteHashVerified} 个要素哈希</span>
    </p>}
    <div className={candidate ? 'ex-columns ex-candidate' : 'ex-columns'}>
      <section ref={original}>
        <h3>说理原文 <small>{doc.items.length} {candidate ? '个要素' : '个命题'}</small></h3>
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
          ? nodes.includes(current.id) ? '已定位 p' + current.displayNo + ' · ' + types[current.typeCode]
            : '此处无图节点，请对照原文标注' : '请选择命题'}</small></h3>
        {candidate && <small className="ex-scroll-hint">图示较宽，可在图内横向滑动查看完整关系与表达式 →</small>}
        <div className="ex-graph" ref={graph} />
      </section>
    </div>
    {candidate && <details className="ex-relations">
      <summary>关系候选与依据　<small>{candidate.relations.length} 条 · 待人工审定 · 非教学发布</small></summary>
      <ol>
        {candidate.relations.map(relation => <li key={relation.id} data-relation={relation.id}>
          <div className="ex-rel-head">
            <code>{relation.expression}</code>
            <span>{relation.kind} {relation.kindNameZh}</span>
            <small>{relation.basis === 'GUIDE_EXAMPLE' ? '指南示例适配' : '候选结构'}</small>
          </div>
          <p>{relation.rationale}</p>
          {relation.reviewNote && <p className="ex-review"><strong>需人工审定：</strong>{relation.reviewNote}</p>}
          <small className="ex-rel-src">{relation.id} · {relation.guideRefs.join('；')}</small>
        </li>)}
      </ol>
      {candidate.reviewItems.length > 0 && <div className="ex-review-list">
        <h4>待人工审定的语义</h4>
        <ul>{candidate.reviewItems.map((item, index) => <li key={index}>{item}</li>)}</ul>
      </div>}
      {candidate.gaps.length > 0 && <div className="ex-gaps">
        <h4>明确缺口</h4>
        <ul>{candidate.gaps.map((gap, index) => <li key={index}>{gap}</li>)}</ul>
      </div>}
    </details>}
  </>
}
