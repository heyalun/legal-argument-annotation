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
    <h3>只读预检 · 无法确认认定与草稿一致</h3>
    <p>报告 {d.reportId ? d.reportId+' · current=true' : '未绑定 · 临时比对，current 未知'}　已排除过期报告 {d.expired} 份</p>
    <p>认定 {r.exists===false?'尚未保存':d.linked?'同报告、同摘要':'报告或摘要未核实'}　版本 {w.dRev} / {w.gRev} / {d.cRev} / {w.activePRev}　rRev {w.rRev || '未知'}</p>
    <p>本人 OPEN {r.difficultIssues.filter(i=>i.status==='OPEN').length}　待交接 {r.handoverOpenIssues.length}　{d.linked?'认定依据 '+r.items.length+' 条':'当前依据未核实'}</p>
    {[...r.difficultIssues,...r.handoverOpenIssues].map(i=><p key={i.issueId}>{i.status} · {i.issueId} {i.title} {i.sourceAdjudicatorId}</p>)}
    {d.linked && r.items.map(i=><p key={i.recordId}>{i.versionUserIds.join(' / ')} · {i.relationId} · {i.method} {i.sourceSubmissionId || '无来源提交'} · {i.guideClauses.join('、') || '缺条款'} · {i.reason || '缺理由'}</p>)}
    {!d.drafts.length && <p>未发现同版本人裁定草稿，图核查未知</p>}
    {d.drafts.map(g=><p key={g.draftId}>{g.draftId} · 图版本 {g.graphRevision ?? '缺失'} · 最近生成 {g.graphRefreshedRevision ?? '未知'} · 核查版本 {g.graphReviewedRevision ?? '未知'}（{g.graphReviewedBy || '未确认'}）{g.graphDirty!==false && ' · 需核实最新图'}</p>)}
    <small>仅展示读取时的记录。图核查与未决疑难仍需独立核实，本页不提供定稿。</small>
  </section>
}

export function Board({data:d, ranking}:{data:Snapshot; ranking?:readonly string[]}){
  const panel = useRef<HTMLElement>(null)
  const [collapsed, collapse] = useState(false)
  const [filter,setFilter]=useState('')
  const [selected,select]=useState('')
  const {primary,rest,ranked}=differenceWindow(d.rows,ranking)
  const visible=[...primary,...rest].filter(r=>!filter || r.code===filter)
  const link=(r:Snapshot['rows'][number])=><button key={r.key} aria-pressed={r===focus} onClick={()=>{select(r.key); collapse(false)}}>
    {r.a.userId}　↔　{r.b.userId}<small>{r.left?.relationId || '缺失'} / {r.right?.relationId || '缺失'}</small>
  </button>
  const focus=visible.find(r=>r.key===selected) ?? visible[0]
  const position=visible.indexOf(focus)
  const ids=new Set([focus?.a,focus?.b].flatMap(v=>v?.relations.flatMap(r=>
    r===focus?.left || r===focus?.right ? r.signature.operands : []) ?? []))
  useEffect(() => {
    if (collapsed || !focus) return
    for (const box of panel.current?.querySelectorAll<HTMLElement>('.rr45-active,.rr45-quotes') ?? []) {
      const hit = box.querySelector<HTMLElement>('.rr45-hit')
      if (hit) box.scrollTo?.({top:box.scrollTop + hit.getBoundingClientRect().top - box.getBoundingClientRect().top - 50,
        behavior:window.matchMedia?.('(prefers-reduced-motion: no-preference)').matches?'smooth':'instant'})
    }
  }, [focus?.key,collapsed])
  return <main className="rr45">
    <header><div><small>工作项　{d.work.workId}　 /　{d.work.activePRev}</small>
      <h2>关系裁定 <span>只读</span></h2></div>
      <b>{d.versions.length} 份提交　·　{d.rows.length} 处成对差异</b></header>
    <div className="rr45-grid"><aside>
      <h3>差异导航</h3>
      <select aria-label="筛选差异" value={filter} onChange={e=>{setFilter(e.target.value);select('')}}>
        <option value="">全部类型</option>
        {Object.entries(labels).map(([k,l])=><option key={k} value={k}>{l}</option>)}
      </select>
      {!filter && rest.length>0 && <small>{ranked?'按影响度显示前 20 处':'未提供完整影响度排名，按报告顺序显示前 20 处'}</small>}
      {Object.entries(labels).map(([k,l])=>{
        const group=visible.filter(r=>r.code===k)
        const first=filter?group:primary.filter(r=>r.code===k)
        const more=filter?[]:rest.filter(r=>r.code===k)
        return group.length>0 && <details key={k+filter} open={first.length>0 || k===focus?.code}>
          <summary>{l} · {group.length}</summary>
          {first.map(link)}
          {!!more.length && <details open={more.includes(focus)}><summary>其余 {more.length} 处</summary>{more.map(link)}</details>}
        </details>
      })}
      {!visible.length && <p>没有匹配的差异</p>}
    </aside><div className="paper-side">
      <button type="button" aria-expanded={!collapsed} onClick={()=>collapse(!collapsed)}>{collapsed?'展开':'收起'}差异详情</button>
      <div className="paper-fold" data-closed={collapsed} inert={collapsed}><article ref={panel}>
      {focus && <section className="rr45-focus">
        <div className="rr45-pager">
          <b aria-live="polite">当前差异　{position+1} / {visible.length}</b>
          <button type="button" disabled={position===0}
            onClick={()=>select(visible[position-1].key)}>上一处</button>
          <button type="button" disabled={position===visible.length-1}
            onClick={()=>select(visible[position+1].key)}>下一处</button>
        </div>
        <h3>{labels[focus.code]}　<small>{focus.note}</small></h3>
        <div className="rr45-pair">{[focus.a,focus.b].map(v=>{
          const r=v===focus.a?focus.left:focus.right
          return <div key={v.userId}><b>{v.userId}　{r?.relationId}</b>
            <strong>{r?.expression ?? '此侧缺失'}</strong>
            {r && <div className="paper-branches" key={focus.key} aria-label="关系及端点">
              <b>{r.signature.type}</b>
              {r.signature.operands.map((operand,i)=><span key={i}>{operand}</span>)}
            </div>}</div>
        })}</div>
      </section>}
      <div className="rr45-columns" style={{gridTemplateColumns:'repeat('+d.versions.length+',minmax(150px,1fr))'}}>
        {d.versions.map(v=><section key={v.draftId} className={v===focus?.a || v===focus?.b?'rr45-active':''}>
          <h3>{v.userId}</h3><small>{v.draftId}@{v.revision}</small>
          <small>提交 {v.submissionId || 'submissionId 缺失'}</small>
          {v.relations.map(r=><div key={r.relationId} className={r===focus?.left || r===focus?.right?'rr45-hit':'rr45-row'}>
            <small>{r.relationId}</small>{r.expression}</div>)}
          {!v.relations.length && <p>空关系集</p>}
        </section>)}
      </div>
      <section className="rr45-quotes"><h3>冻结引文　<small>{d.quotes?'原文校验一致 · UTF-16':'版本、区间或哈希无法验证，已隐藏'}</small></h3>
        {d.quotes?.map(q=><div className={ids.has('P'+q.elementId)?'rr45-hit':'rr45-row'} key={q.elementId}>
          <b>{q.elementId}</b>　{q.text}　<small>[{q.start16}, {q.end16})</small></div>)}
      </section>
      <Preflight data={d}/>
    </article></div></div></div>
  </main>
}
