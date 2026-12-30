import { useLayoutEffect, useRef, useState } from 'react'
import dictionary from '../../../../../contracts/input/label-dictionary.json'
import { ElementGuide } from '../element-guide/ElementGuide'
import { TeachingLegend } from '../TeachingLegend'
import { Examples, Reader } from '../f9-examples/ExampleReader'
import { learningExamples, type ExampleDocument } from '../f9-examples/examples'
import './study.css'

// Local preview only. Each revision packages the reasoning text, annotations
// and trusted generated SVG together. Never accept remote SVG or infer grants.
const guide = 'v1.2'
type StudyDocument = ExampleDocument & { revision: string; guide: string }
const sample: StudyDocument[] = learningExamples.map(doc => ({
  ...doc, revision: doc.revision ?? '示例版 1', guide,
}))
// null denotes denied access. An authorized query may return an empty list.
type Scope = { documents: StudyDocument[] | null, version: string }
const tabs = ['要素类型', '关系类型', '图示符号', '示例文书']

export function Study({ documents = sample, version = guide }: Partial<Scope>) {
  if (version !== guide) return <p>当前指南版本的学习材料尚未加载。</p>
  const available = documents?.filter(doc => doc.guide === version) ?? null
  const key = JSON.stringify([version, available?.map(doc => [doc.documentId, doc.revision])])
  return <Session key={key} documents={available} />
}

function Session({ documents }: Pick<Scope, 'documents'>) {
  const [tab, switchTab] = useState(0)
  const [code, explore] = useState('')
  const [position, locate] = useState('')
  const root = useRef<HTMLDivElement>(null)
  const label = dictionary.labels.find(entry => entry.code === code)
  // Offsets are zero-based UTF-16 [start,end) within this doc.text only.
  const hits = documents?.flatMap(doc => doc.items.filter(item => item.typeCode === code)
    .map(item => ({ doc, item, key: JSON.stringify([
      doc.guide, doc.documentId, doc.revision, item.id, item.start, item.end,
    ]) }))) ?? []
  const index = hits.findIndex(hit => hit.key === position)
  const active = hits[index]
  const denied = <p className="notice notice-readonly" role="status">暂无示例文书访问权限。</p>
  const lastCode = useRef('')
  const lastHit = useRef('')

  useLayoutEffect(() => {
    const host = root.current!
    const target = tab === 2 ? '.rr-legend caption'
      : tab === 1 ? '.rr-notes' : !code && lastCode.current
        ? '[data-element="' + lastCode.current + '"] button' : ''
    const back = code && !position && lastHit.current
      ? Array.from(host.querySelectorAll<HTMLButtonElement>('.study-list button'))
        .find(button => button.value === lastHit.current) : undefined
    const node = back || (target && host.querySelector<HTMLElement>(target))
    if (node) {
      node.focus({ preventScroll: true })
      node.scrollIntoView({ block: 'center' })
    } else window.scrollTo(0, 0)
    lastCode.current = code
    lastHit.current = position
  }, [tab, code, position])

  return <div className="study" ref={root}>
    <nav aria-label="学习中心">
      {tabs.map((title, n) => <button key={title} aria-pressed={tab === n}
        onClick={() => { switchTab(n); explore(''); locate('') }}>{title}</button>)}
    </nav>
    {tab === 0 && !label && <ElementGuide explore={explore} />}
    {tab === 0 && label && <section className="study-results">
      <button onClick={() => { if (active) locate(''); else explore('') }} data-back>
        返回{active ? '命中列表' : '类型详情'}
      </button>
      <h2>{label.code} · {label.nameZh}</h2>
      {documents === null ? denied : active ? <>
        <div className="study-step">
          <button disabled={!index} onClick={() => locate(hits[index - 1].key)}>上一处</button>
          <strong>{active.doc.title}　{index + 1} / {hits.length}</strong>
          <button disabled={index === hits.length - 1} onClick={() => locate(hits[index + 1].key)}>下一处</button>
        </div>
        <p>指南 {guide} · {active.doc.revision} · {active.item.id} · 说理原文 UTF-16 [{active.item.start}, {active.item.end})</p>
        <div className="f9ex">
          <Reader key={active.key} doc={active.doc} initialId={active.item.id} />
        </div>
      </> : <>
        <p role="status">指南 {guide} · {documents.length} 篇授权示例中共 {hits.length} 处</p>
        {!hits.length && <p>这些文书中暂无该类型标注。</p>}
        <div className="study-list">
          {hits.map(({ key, doc, item }, n) =>
            <button key={key} value={key} onClick={() => locate(key)}>
              <strong>{n + 1}　{doc.title} · p{item.displayNo}　[{item.start}, {item.end})</strong>
              {doc.text.slice(item.start, item.end)}
            </button>)}
        </div>
      </>}
    </section>}
    {(tab === 1 || tab === 2) && <TeachingLegend />}
    {tab === 3 && (documents === null ? denied : documents.length ? <Examples documents={documents} /> : <p role="status">当前指南下暂无示例文书。</p>)}
  </div>
}
