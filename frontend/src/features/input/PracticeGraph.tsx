import { useId, useMemo } from 'react'
import { names, type Kind, type Point, type Endpoint, type Row } from '../relation-render/editor/model'
import { GraphLesson } from '../relation-render/graph/GraphLesson'
import type { LessonStep } from '../relation-render/graph/lessonModel'

type Relation = Pick<Row, 'kind' | 'relationId' | 'expression' | 'seq' | 'operands'>
type Node = {
  id: string; title: string; label: string; kind?: Kind
  x: number; y: number; width: number; rank: number
}
type Edge = { from: Node; to: Node; kind: Kind; relationId: string; arrow: boolean; lane?: number }
const inks = { S:'#13705c', A:'#b63249', J:'#315fbe', M:'#7041a2', I:'#865128' }

function layout(points: Point[], rows: Relation[]) {
  const nodes = new Map<string, Node>()
  const edges: Edge[] = []
  const aliases = new Map<string, string>()
  const byId = new Map(rows.map(r => [r.relationId, r]))
  const root = (id: string) => {
    while (aliases.has(id)) id = aliases.get(id)!
    return id
  }
  // 同一关系共用一个命题框，后续关系沿用该框。
  for (const row of rows) {
    if (row.kind !== 'I') continue
    const ids = row.operands.map(o => o.id)
    for (const id of ids.slice(1)) {
      if (root(id) !== root(ids[0])) aliases.set(root(id), root(ids[0]))
    }
  }
  const used = new Set(rows.flatMap(r => r.operands.filter(o => o.kind === 'PROPOSITION').map(o => o.id)))
  for (const p of points) {
    if (!used.has(p.id)) continue
    const id = 'p:' + root(p.id)
    const prev = nodes.get(id)
    const label = (prev ? prev.label + ' / ' : '') + 'p' + p.seq
    const title = (prev ? prev.title + '\n' : '') + 'p' + p.seq + ' · ' + p.type + ' ' + p.text
    nodes.set(id,{id,label,title,kind:prev ? 'I' : undefined,x:0,y:0,width:Math.max(70,label.length*9+24),rank:0})
  }
  const combined = (r: Relation) => r.kind === 'M' && r.operands.find(o => o.role === 'SOURCE' &&
    o.kind === 'RELATION' && byId.get(o.id)?.kind === 'J')
  for (const r of rows) {
    if (r.kind === 'I' || combined(r)) continue
    const id = 'r:' + r.relationId
    nodes.set(id,{id,kind:r.kind,title:r.expression,label:'#'+r.seq,x:0,y:0,width:26,rank:0})
  }
  function endpoint(o: Endpoint, parent: Kind) {
    if (o.kind === 'PROPOSITION') return nodes.get('p:' + root(o.id))
    const inner = byId.get(o.id)
    // 匹配作为支持的依据时，从被匹配的一般判断引出支持箭头。
    if (inner?.kind === 'M' && parent === 'S') {
      const target = inner.operands.find(m => m.role === 'TARGET')
      if (target) return nodes.get('p:' + root(target.id))
    }
    const group = inner && combined(inner)
    return nodes.get('r:' + (group ? group.id : o.id))
  }
  for (const r of rows) {
    if (r.kind === 'I') continue
    const group = combined(r)
    const symbol = nodes.get('r:' + (group ? group.id : r.relationId))
    if (!symbol) continue
    for (const o of r.operands) {
      const n = endpoint(o,r.kind)
      if (!n || n === symbol) continue
      const arrow = o.role === 'TARGET'
      edges.push({from:arrow ? symbol : n,to:arrow ? n : symbol,kind:r.kind,relationId:r.relationId,arrow})
    }
  }
  // 从结论往下安排层级。循环草稿仍允许预览，回边从侧面绕行。
  const rest = new Set(nodes.values())
  let cycle = false
  while (rest.size) {
    const ready = [...rest].filter(n => !edges.some(e => e.from === n && rest.has(e.to)))
    if (!ready.length) {
      cycle = true
      ready.push(rest.values().next().value!)
    }
    for (const n of ready) {
      rest.delete(n)
      for (const e of edges) if (e.to === n && rest.has(e.from)) e.from.rank = Math.max(e.from.rank,n.rank+1)
    }
  }
  const layers: Node[][] = []
  for (const n of nodes.values()) (layers[n.rank] ??= []).push(n)
  // 将指向支持节点的反对关系放在主链右侧，避免遮住支持线。
  const objections = new Set(edges.filter(e => e.kind === 'A' && e.arrow && e.to.kind === 'S').map(e => e.from))
  const span = (layer: Node[]) => layer.reduce((w,n) => w+n.width+56,0)
  const mainWidth = Math.max(180,...layers.map(layer => span(layer.filter(n => !objections.has(n)))))
  let width = mainWidth
  layers.forEach((layer,i) => {
    let x = (mainWidth-span(layer.filter(n => !objections.has(n))))/2
    let side = mainWidth
    for (const n of layer) {
      if (objections.has(n)) {
        n.x = side+18
        side += 74
        width = Math.max(width,side)
      } else {
        n.x = x+28+n.width/2
        x += n.width+56
      }
      n.y = 34+i*68
    }
  })
  for (const e of edges) {
    if (objections.has(e.from) && e.from.rank === e.to.rank+1) e.from.y = e.to.y
  }
  let lanes = 0
  for (const e of edges) if (e.from.rank !== e.to.rank+1) e.lane = width+16*lanes++
  const pointId = (id: string) => 'p:' + root(id)
  const symbolId = (id: string) => {
    const r = byId.get(id)!
    const group = combined(r)
    return r.kind === 'I' ? pointId(r.operands[0].id) : 'r:' + (group ? group.id : id)
  }
  return {nodes:[...nodes.values()],edges,width:width+16*lanes,height:layers.length*68+8,cycle,pointId,symbolId}
}

function PracticeMarks({graph,step}:{graph:ReturnType<typeof layout>;step?:LessonStep}) {
  const uid = useId()
  const current = step && graph.symbolId(step.row.relationId)
  const related = new Set<string>()
  step?.points.forEach(id => related.add(graph.pointId(id)))
  step?.relations.forEach(id => related.add(graph.symbolId(id)))
  return <>
    <defs>{Object.entries(inks).map(([k,ink]) =>
      <marker key={k} id={uid+k} markerWidth="7" markerHeight="7" refX="7" refY="3.5" orient="auto">
        <path d="M0 0 L7 3.5 L0 7 Z" fill={ink}/>
      </marker>)}</defs>
    {graph.edges.map(({from:a,to:b,kind,arrow,lane,relationId},i) => {
      const end = b.y+(b.id.startsWith('p:') ? 17 : 13)
      let path = lane === undefined
        ? 'M'+a.x+' '+a.y+' V'+(a.y-31)+' H'+b.x+' V'+end
        : 'M'+a.x+' '+a.y+' V'+(a.y-29)+' H'+lane+' V'+(b.y+28)+' H'+b.x+' V'+end
      if (lane !== undefined && kind === 'A' && !arrow && a.id.startsWith('p:') &&
          !graph.nodes.some(n => n.y === a.y && n.x > a.x)) {
        path = 'M'+a.x+' '+a.y+' H'+lane+' V'+(b.y+28)+' H'+b.x+' V'+b.y
      } else if (lane === undefined && a.y === b.y) {
        path = 'M'+a.x+' '+a.y+' H'+(b.x+13)
      } else if (lane === undefined && arrow && a.x !== b.x) {
        const dx = b.x-a.x, dy = b.y-a.y
        const ratio = b.id.startsWith('p:') ? Math.min(17/Math.abs(dy),(b.width/2+1)/Math.abs(dx)) : 13/Math.hypot(dx,dy)
        path = 'M'+a.x+' '+a.y+' L'+(b.x-dx*ratio)+' '+(b.y-dy*ratio)
      }
      const tone = step && (relationId === step.row.relationId ? 'current' : step.relations.has(relationId) ? 'related' : 'other')
      return <path key={i} data-gl={tone} d={path} fill="none" stroke={inks[kind]} strokeWidth={tone === 'current' ? 2.6 : 2}
        markerEnd={arrow ? 'url(#'+uid+kind+')' : undefined}/>
    })}
    {graph.nodes.map(n => {
      const ink = n.kind ? inks[n.kind] : '#243651'
      const tone = step && (current === n.id ? 'current' : related.has(n.id) ? 'related' : 'other')
      return <g key={n.id} data-gl={tone} transform={'translate('+n.x+' '+n.y+')'} fill={ink} textAnchor="middle">
        <title>{n.title}</title>
        {n.id.startsWith('p:') ? <>
          <rect x={-n.width/2} y="-16" width={n.width} height="32" fill="white" stroke={ink} strokeWidth="1.6"/>
          <text y="5">{n.label}</text>
        </> : <>
          <circle r="12" fill={n.kind === 'S' ? ink : 'white'} stroke={ink} strokeWidth="2"/>
          {(n.kind === 'M' || n.kind === 'J') && <path d="M-7 0H7 M0 -7V7" stroke={ink} strokeWidth="2"/>}
          <text x="17" y="-10" textAnchor="start" fontSize="12">{n.label}</text>
        </>}
      </g>
    })}
  </>
}

export function PracticeGraph({points,rows}:{points:Point[];rows:Relation[]}) {
  const graph = useMemo(() => layout(points,rows),[points,rows])
  const lessonPoints = useMemo(() => points.map(p => ({...p, label: 'p'+p.seq})), [points])
  if (!rows.length) return <p className="tp-hint">添加关系后，这里会实时显示论证图。</p>
  return <div className="practice-graph">
    <div className="practice-canvas" tabIndex={0} aria-label="关系图，可滚动查看">
      <svg viewBox={`0 0 ${graph.width} ${graph.height}`} style={{width:graph.width, maxWidth:graph.width <= 440 ? '100%' : undefined, height:'auto'}} role="img" aria-label={'当前作答关系图，共 '+rows.length+' 条关系'}>
        <PracticeMarks graph={graph}/>
      </svg>
    </div>
    <div className="practice-key">
      {graph.cycle ? <p className="notice notice-warn" role="status">存在循环，请核对关系方向。</p> :
        <GraphLesson title="教学练习" points={lessonPoints} rows={rows}
          figureLabel={id => graph.nodes.find(node => node.id === graph.symbolId(id))?.label}>
          {step => <PracticeMarks graph={graph} step={step}/>}
        </GraphLesson>}
      {rows.map(r => <div key={r.relationId}>
        <b data-relation={r.kind}>#{r.seq} {names[r.kind]}</b>
        <span>{r.expression}</span>
      </div>)}
    </div>
  </div>
}
