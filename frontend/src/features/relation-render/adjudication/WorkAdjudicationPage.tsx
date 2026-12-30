import { referenceIds } from '../../platform/relationEvidence'
import { useEffect, useRef, useState } from 'react'
import { useActorId } from '../../../api/useActor'
import { labels, differenceWindow } from './model.ts'
import { read, stillCurrent, type Snapshot } from './read.ts'
import './review.css'

export function WorkAdjudicationPage({workId}:{workId:string}) {
  const actor=useActorId()
  return <Session key={JSON.stringify([actor,workId])} actor={actor} workId={workId}/>
}

function Session({actor,workId}:{actor:string;workId:string}){
  const [data,setData]=useState<Snapshot>()
  const [message,setMessage]=useState('正在核对版本…')
  const [tick,retry]=useState(0)
  useEffect(()=>{
    if(!data) return
    let cancelled=false
    const timer=window.setInterval(async()=>{
      if(!await stillCurrent(actor,data) && !cancelled){
        setData(undefined)
        setMessage('权限或版本已变化，或连接中断。')
      }
    },30000)
    return ()=>{ cancelled=true; window.clearInterval(timer) }
  },[actor,data])
  useEffect(()=>{
    let generation=0
    function reload(){
      const id=++generation
      setData(undefined)
      setMessage('正在核对版本…')
      if(document.hidden) return
      read(actor,workId,()=>generation===id).then(result=>{
        if(id===generation) setData(result)
      }).catch(error=>{
        if(id===generation) setMessage('读取失败，请核对分配、阶段与版本。'+(error.code ?? ''))
      })
    }
    reload()
    document.addEventListener('visibilitychange',reload)
    window.addEventListener('focus',reload)
    return ()=>{
      generation++
      document.removeEventListener('visibilitychange',reload)
      window.removeEventListener('focus',reload)
    }
  },[actor,workId,tick])
  return data?<Board data={data}/>:<div role="status">{message} <button onClick={()=>retry(tick+1)}>重新读取</button></div>
}

function Preflight({data:d}:{data:Snapshot}){
  const {record:r,work:w}=d
  return <section>
    <h3>版本记录 · 定稿时由系统核对草稿与认定</h3>
    <p>报告 {d.reportId ? d.reportId+' · current=true' : '未绑定 · 临时比对，current 未知'}　已排除过期报告 {d.expired} 份</p>
    <p><span className={r.exists === false || !d.linked ? 'badge badge-attention' : 'badge badge-ok'}>认定 {r.exists===false?'尚未保存':d.linked?'同报告、同摘要':'报告或摘要未核实'}</span>　版本 {w.dRev} / {w.gRev} / {d.cRev} / {w.activePRev}　rRev {w.rRev || '未知'}</p>
    <p>待解决 {r.difficultIssues.filter(i=>i.status==='OPEN').length}　待交接 {r.handoverOpenIssues.length}　{d.linked?'认定依据 '+r.items.length+' 条':'当前依据未核实'}</p>
    {[...r.difficultIssues,...r.handoverOpenIssues].map(i=><p key={i.issueId}>{i.status} · {i.issueId} {i.title} {i.sourceAdjudicatorId}</p>)}
    {d.linked && r.items.map(i=><p key={i.recordId}>{i.versionUserIds.join(' / ')} · {i.relationId} · {i.method} {i.sourceSubmissionId || '无来源提交'} · {i.guideClauses.join('、') || '缺条款'} · {i.reason || '缺理由'}</p>)}
    {!d.drafts.length && <p>未发现同版本人裁定草稿，图核查未知</p>}
    {d.drafts.map(g=><p key={g.draftId}>{g.draftId} · 图版本 {g.graphRevision ?? '缺失'} · 最近生成 {g.graphRefreshedRevision ?? '未知'} · 核查版本 {g.graphReviewedRevision ?? '未知'}（{g.graphReviewedBy || '未确认'}）{g.graphDirty!==false && ' · 需核实最新图'}</p>)}
    <small>此处为读取时的记录。最终确认请返回工作项概览。</small>
  </section>
}

export function Board({data:d, ranking}:{data:Snapshot; ranking?:readonly string[]}){
  const panel = useRef<HTMLElement>(null)
  const [filter,setFilter]=useState('')
  const [selected,select]=useState('')
  const {primary,rest,ranked}=differenceWindow(d.rows,ranking)
  const visible=[...primary,...rest].filter(r=>!filter || r.code===filter)
  const link=(r:Snapshot['rows'][number])=><button type="button" key={r.key} aria-pressed={r===focus} onClick={()=>select(r.key)}>
    <b>{labels[r.code]}</b>
    <small>{r.a.userId} ↔ {r.b.userId} · {r.left?.relationId || '—'} / {r.right?.relationId || '—'}</small>
    <small>{r.left?.expression || '未标注'} / {r.right?.expression || '未标注'}</small>
  </button>
  const focus=visible.find(r=>r.key===selected) ?? visible[0]
  const position=visible.indexOf(focus)
  const ids = referenceIds(focus?.left?.signature, focus?.right?.signature)
  useEffect(() => {
    if (!focus) return
    for (const box of panel.current?.querySelectorAll<HTMLElement>('.rr45-active,.rr45-quotes') ?? []) {
      const hit = box.querySelector<HTMLElement>('.rr45-hit')
      if (hit) box.scrollTo?.({top:box.scrollTop + hit.getBoundingClientRect().top - box.getBoundingClientRect().top - 50,
        behavior:window.matchMedia?.('(prefers-reduced-motion: no-preference)').matches?'smooth':'instant'})
    }
  }, [focus?.key])
  return <div className="rr45">
    <div className="rr-summary">{d.versions.length} 份提交 · {d.rows.length ? d.rows.length + ' 处差异' :
      d.versions.length > 1 ? '未发现关系差异' : '仅一份提交，可对照原文核查'}</div>
    <div className="rr45-grid">{d.rows.length > 1 && <aside>
      <h3>差异导航</h3>
      <select aria-label="筛选差异" value={filter} onChange={e=>{setFilter(e.target.value);select('')}}>
        <option value="">全部类型</option>
        {Object.entries(labels).map(([k,l])=><option key={k} value={k}>{l}</option>)}
      </select>
      {!filter && rest.length>0 && <small>{ranked?'按影响度显示前 20 处':'未提供完整影响度排名，按报告顺序显示前 20 处'}</small>}
      {filter ? visible.map(link) : primary.map(link)}
      {!filter && rest.length > 0 && <details open={rest.includes(focus)}>
        <summary>其余 {rest.length} 处差异</summary>
        {rest.map(link)}
      </details>}
      {!visible.length && <p>没有匹配的差异</p>}
    </aside>}<div className="paper-side">
      <article ref={panel}>
      {focus && <section className="rr45-focus">
        {visible.length > 1 && <div className="rr45-pager">
          <b aria-live="polite">当前差异　{position+1} / {visible.length}</b>
          <button type="button" disabled={position===0}
            onClick={()=>select(visible[position-1].key)}>上一处</button>
          <button type="button" disabled={position===visible.length-1}
            onClick={()=>select(visible[position+1].key)}>下一处</button>
        </div>}
        <h3>{labels[focus.code]}　<small>{focus.note}</small></h3>
        <div className="rr45-pair">{[focus.a,focus.b].map(v=>{
          const r=v===focus.a?focus.left:focus.right
          return <div key={v.userId}><b title={r?.relationId}>{v.userId}</b>
            <strong>{r?.expression ?? '未标注该关系'}</strong>
          </div>
        })}</div>
      </section>}
      <div className="rr45-columns" style={{gridTemplateColumns:'repeat('+d.versions.length+',minmax(150px,1fr))'}}>
        {d.versions.map(v=><section key={v.draftId} className={v===focus?.a || v===focus?.b?'rr45-active':''}>
          <h3>{v.userId} · {v.relations.length} 条</h3>
          {v.relations.map(r=><div key={r.relationId} className={r===focus?.left || r===focus?.right?'rr45-hit':'rr45-row'}>
            <span title={r.relationId}>{r.expression}</span></div>)}
          {!v.relations.length && <p>未标注关系</p>}
        </section>)}
      </div>
      <section className="rr45-quote-panel">
        <h3>冻结命题 <small>{d.quotes ? (ids.size ? '已标出本处差异涉及的原句' : '已载入原句') : '原文暂时无法验证，已隐藏'}</small></h3>
        <div className="rr45-quotes">{d.quotes?.map(q=><div className={ids.has(q.elementId) ? 'rr45-hit':'rr45-row'} key={q.elementId}>
          <b title={'原文 [' + q.start16 + ', ' + q.end16 + ')'}>P{q.displayNo}</b><span>{q.text}</span></div>)}</div>
      </section>
    </article></div></div>
    <details className="json-details"><summary>版本与核查记录</summary><Preflight data={d}/></details>
  </div>
}
