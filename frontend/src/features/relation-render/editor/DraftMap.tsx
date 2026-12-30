import { useId, useRef, useState } from 'react'
import { keyOf, names, type Endpoint, type Kind, type Point, type Row } from './model'

type Position = {x:number; y:number}
type Node = Position & {key:string; label:string; title:string; kind?:Kind}
type Props = {
  points:readonly Point[]; rows:Row[]; levels:Map<string,number>
  selected:string[]; available:Endpoint[]; pick:(endpoint:Endpoint)=>void
  prompt:string; disabled:boolean
}
const symbols = {S:'●', A:'○', J:'⊕', M:'⊕', I:'/'}
const colors = {S:'#04765c', A:'#b3263d', J:'#215fc4', M:'#215fc4', I:'#904b12'}

export function DraftMap({points,rows,levels,selected,available,pick,prompt,disabled}:Props) {
  const marker = useId()
  const canvas = useRef<HTMLDivElement>(null)
  const [zoom, setZoom] = useState(1)
  const related = new Set(selected)
  const highlighted = new Set<string>()
  for (const row of rows) {
    const key = keyOf({kind:'RELATION',id:row.relationId})
    const keys = [key, ...row.operands.map(keyOf)]
    if (keys.some(k => selected.includes(k))) {
      highlighted.add(key)
      keys.forEach(k => related.add(k))
    }
  }
  const [positions, move] = useState<Map<string,Position>>(new Map())
  const drag = useRef<{key:string; pointer:number; start:Position; origin:Position; moved:boolean} | null>(null)
  const slots = new Map<number,number>()
  const nodes = new Map<string,Node>()
  function add(key:string, depth:number, label:string, title:string, kind?:Kind) {
    const index = slots.get(depth) ?? 0
    slots.set(depth,index+1)
    const pos = {x:84+depth*172,y:44+index*78}
    nodes.set(key,{key,...pos,label,title,kind})
  }
  const premises = new Set(rows.flatMap(r=>r.operands.filter(o=>o.role!=='TARGET').map(keyOf)))
  const targets = new Set(rows.flatMap(r=>r.operands.filter(o=>o.role==='TARGET').map(keyOf)))
  const last = Math.max(0,...levels.values())+1
  for (const p of points) {
    const key=keyOf({kind:'PROPOSITION',id:p.id})
    if (!premises.has(key) && !targets.has(key)) {
      nodes.set(key,{ key, x:0, y:0, label:'p'+p.seq+' · '+p.type, title:p.text })
      continue
    }
    add(key,targets.has(key) && !premises.has(key) ? last : 0,'p'+p.seq+' · '+p.type,p.text)
  }
  for (const r of rows) add(keyOf({kind:'RELATION',id:r.relationId}),levels.get(r.relationId)!,
    '#'+r.seq+' '+names[r.kind],r.expression,r.kind)
  // Keep the initial lanes separate from all presentation-only drag offsets.
  const bottom=new Map<number,number>()
  const relationLevel = (row: Row) => levels.get(row.relationId) ?? 0
  const sourceY = (row: Row) => {
    const inputs = row.operands.filter(o => o.role !== 'TARGET')
    return inputs.reduce((sum, o) => sum + (nodes.get(keyOf(o))?.y ?? 0),0)/Math.max(1,inputs.length)
  }
  // Within a column, follow the order of premises rather than the order in which arrows were saved.
  for (const row of [...rows].sort((a,b) => relationLevel(a)-relationLevel(b) || sourceY(a)-sourceY(b))) {
    const n=nodes.get(keyOf({kind:'RELATION',id:row.relationId}))!
    n.y=Math.max(bottom.get(n.x) ?? 44,sourceY(row))
    bottom.set(n.x,n.y+82)
  }
  // Keep unconnected elements in compact rows below the graph, never in the path of a connector.
  const free = Array.from(nodes.values()).filter(n => !n.kind && !premises.has(n.key) && !targets.has(n.key))
  const occupied = Array.from(nodes.values()).filter(n => n.kind || premises.has(n.key) || targets.has(n.key))
  const baseline = occupied.length ? Math.max(...occupied.map(n => n.y)) + 88 : 44
  free.forEach((node,i) => { node.x = 84 + (i % 3)*165; node.y = baseline + Math.floor(i/3)*65 })
  const all = Array.from(nodes.values())
  for (const node of all) Object.assign(node,positions.get(node.key))
  const width = Math.max(400,...all.map(n=>n.x+100))
  const height = Math.max(160,...all.map(n=>n.y+48))
  const candidates = new Map(available.map(o=>[keyOf(o),o]))
  return <article className="rr-map">
    <header><strong>草稿图 · {prompt}</strong>
      <button type="button" onClick={()=>move(new Map())}>还原布局</button></header>
    <small>点选节点可选端点，拖动仅调整布局。</small>
    <div className="paper-tools" role="toolbar" aria-label="草稿图视图">
      <button type="button" onClick={()=>setZoom(Math.max(.2, zoom-.1))} aria-label="缩小草稿图">−</button>
      <button type="button" onClick={()=>setZoom(1)}>{Math.round(zoom*100)}%</button>
      <button type="button" onClick={()=>setZoom(Math.min(2, zoom+.1))} aria-label="放大草稿图">＋</button>
      <button type="button" onClick={()=>setZoom(Math.min(1,(canvas.current!.clientWidth-4)/width,352/height))}>适应窗口</button>
      <button type="button" disabled={!selected.length} onClick={()=>{
        const node = nodes.get([...selected].reverse().find(Boolean) ?? ''), el = canvas.current
        if (el && node) el.scrollTo({left:node.x*zoom-el.clientWidth/2,top:node.y*zoom-el.clientHeight/2,
          behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth'})
      }}>定位选中</button>
    </div>
    <div ref={canvas} className="rr-canvas"><div style={{zoom,position:'relative',width,height}}>
      <svg aria-hidden="true" width={width} height={height}>
        <defs>{Object.entries(colors).map(([k,color])=><marker key={k} id={marker+k}
          markerWidth="6" markerHeight="6" refX="6" refY="3" orient="auto">
          <path d="M0 0L6 3L0 6Z" fill={color}/></marker>)}</defs>
        {rows.map(r=>{
          const rel=nodes.get(keyOf({kind:'RELATION',id:r.relationId}))!
          return r.operands.map(o=>{
            const other=nodes.get(keyOf(o))
            if (!other) return null
            const directed=o.role==='TARGET'
            const [a,b]=directed?[rel,other]:[other,rel]
            const dx=a.x-b.x,dy=a.y-b.y
            const scale=b.kind && b.kind!=='I' ? Math.hypot(dx,dy)/20 : Math.max(Math.abs(dx)/61,Math.abs(dy)/20)
            return <line data-lit={highlighted.has(rel.key)} data-muted={!!selected.length && !highlighted.has(rel.key)} key={rel.key+other.key} x1={a.x} y1={a.y} x2={b.x+dx/Math.max(1,scale)}
              y2={b.y+dy/Math.max(1,scale)} stroke={colors[r.kind]} strokeWidth="2"
              markerEnd={directed?'url(#'+marker+r.kind+')':undefined}/>
          })
        })}
      </svg>
      {all.map(n=>{
        const option=candidates.get(n.key)
        const canPick=!disabled && !!option
        const circle=n.kind && n.kind!=='I'
        return <button key={n.key} type="button" className="rr-node" data-muted={!!selected.length && !related.has(n.key)} title={n.title}
          style={{left:n.x,top:n.y,color:n.kind?colors[n.kind]:undefined}}
          aria-label={n.label} aria-pressed={selected.includes(n.key)} aria-disabled={!canPick}
          data-circle={!!circle} onPointerDown={e=>{
            if (e.button!==0 || !e.isPrimary) return
            e.currentTarget.setPointerCapture(e.pointerId)
            drag.current={key:n.key,pointer:e.pointerId,start:{x:e.clientX,y:e.clientY},origin:n,moved:false}
          }} onPointerMove={e=>{
            const d=drag.current
            if (!d || d.key!==n.key || d.pointer!==e.pointerId || !e.buttons) return
            const dx=e.clientX-d.start.x,dy=e.clientY-d.start.y
            if (!d.moved && Math.hypot(dx,dy)<5) return
            d.moved=true
            move(prev=>new Map(prev).set(n.key,{x:Math.max(66,d.origin.x+dx/zoom),y:Math.max(25,d.origin.y+dy/zoom)}))
          }} onPointerCancel={()=>{drag.current=null}} onClick={e=>{
            const moved=e.detail!==0 && drag.current?.moved
            drag.current=null
            if (!moved && canPick) pick(option)
          }}>
          {n.kind ? <><b>{symbols[n.kind]}</b><span>{n.label}</span></> : n.label}
        </button>
      })}
    </div></div>
  </article>
}
