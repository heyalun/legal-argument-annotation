import { useId } from 'react'
import type { Layout } from './workflow'

const colors: Record<string,string> = {
  SUPPORT:'#04765c', OBJECTION:'#ca263c', MATCH:'#215fc4', COMBINATION:'#215fc4',
  IDENTITY:'#a64b08', NON_PROPOSITION:'#8795a7'
}
type Box = Layout['nodes'][number]
const cx = (n: Box) => n.x + n.width/2
const cy = (n: Box) => n.y + n.height/2

// 布局中的有向边可能合并两段，仍须经过关系符号，并将箭头截在目标边框。
function tip(a: Box, b: Box) {
  const dx = cx(a)-cx(b), dy = cy(a)-cy(b)
  const scale = b.style.shape === 'CIRCLE' ? Math.hypot(dx,dy)*2/b.width
    : Math.max(Math.abs(dx)*2/b.width, Math.abs(dy)*2/b.height)
  return [cx(b)+dx/(scale || 1), cy(b)+dy/(scale || 1)]
}

// Only reorder equal-sized preview symbols within the same row for direct links to a common
// target. Official coordinates, nested relations and folded/cyclic projections stay untouched.
function reviewNodes(layout: Layout) {
  const nodes = layout.nodes.filter(n => n.visible)
  if (!layout.preview || layout.fold.folded || layout.cycle || layout.edges.length < 2) return nodes
  const byId = new Map(nodes.map(node => [node.id, node]))
  const lanes = new Map<string, {symbol: Box; source: Box}[]>()
  for (const edge of layout.edges) {
    const source = byId.get(edge.from), target = byId.get(edge.to), symbol = byId.get(edge.relationNodeId || '')
    if (!source || !target || !symbol || symbol === source || symbol === target || symbol.style.shape !== 'CIRCLE'
      || source.style.shape === 'CIRCLE' || target.style.shape === 'CIRCLE' || !edge.arrow) return nodes
    const key = JSON.stringify([target.id, source.y, symbol.y, symbol.width, symbol.height])
    if (!lanes.has(key)) lanes.set(key,[])
    lanes.get(key)!.push({symbol,source})
  }
  const offsets = new Map<string, number>()
  for (const group of lanes.values()) {
    if (group.length < 2) continue
    const xs = group.map(v => v.symbol.x).sort((a,b) => a-b)
    group.sort((a,b) => cx(a.source)-cx(b.source) || a.symbol.x-b.symbol.x)
    for (const [i,pair] of group.entries()) {
      if (offsets.has(pair.symbol.id)) return nodes
      offsets.set(pair.symbol.id, xs[i])
    }
  }
  return nodes.map(n => offsets.has(n.id) ? { ...n, x:offsets.get(n.id)! } : n)
}

export function GraphPreview({ layout }: { layout: Layout }) {
  const id = useId()
  const nodes = reviewNodes(layout)
  const byId = new Map(nodes.map(n => [n.id,n]))
  const width = Math.max(0,...nodes.map(n => n.x+n.width))+24
  const height = Math.max(0,...nodes.map(n => n.y+n.height))+24
  const cycleNodes = new Set(layout.cycle?.nodeIds ?? [])
  const cycleLinks = new Set(layout.cycle?.linkIds ?? [])
  const hasCycle = Boolean(layout.cycle)
  return <div style={{overflow:'auto', maxHeight:480}}>
    {hasCycle && <p className="notice notice-warn" role="status" data-cycle-warning="true" style={{margin:'0 0 6px'}}>
      结构存在循环，请检查关系方向；当前预览已高亮环节点与边，不满足导出条件。
    </p>}
    <svg role="img" aria-label="本人草稿预览" width={width} height={height}
      style={{display:'block', margin:'auto', opacity:.85}}>
      {layout.edges.map((e,i) => {
        const a = byId.get(e.from), b = byId.get(e.to)
        if (!a || !b) return null
        const mid = byId.get(e.relationNodeId ?? '')
        const via = mid && mid !== a && mid !== b ? mid : a
        const ink = colors[e.style.category] ?? '#344963'
        const marker = id + '-' + i
        const cycleEdge = cycleLinks.has(e.id) || cycleNodes.has(e.from) || cycleNodes.has(e.to)
        const points = [cx(a),cy(a),cx(via),cy(via),...tip(via,b)].join(' ')
        return <g key={e.id} data-edge={e.id} data-cycle={cycleEdge ? 'true' : undefined}>
          <defs><marker id={marker} markerWidth="6" markerHeight="6" refX="6" refY="3" orient="auto">
            <path d="M0 0L6 3L0 6Z" fill={ink}/>
          </marker></defs>
          {cycleEdge && <polyline fill="none" stroke="#b45309" strokeWidth="7" opacity=".45" points={points}/>}
          <polyline fill="none" stroke={ink} strokeWidth={cycleEdge ? 3 : 2} strokeDasharray={e.style.dashed ? '5 4' : undefined}
            points={points}
            markerEnd={e.arrow ? 'url(#'+marker+')' : undefined}/>
        </g>
      })}
      {nodes.map(n => {
        const c = n.style.category, ink = colors[c] ?? '#19314b'
        const cycleNode = cycleNodes.has(n.id)
        return <g key={n.id} transform={'translate('+cx(n)+' '+cy(n)+')'} fill={ink} textAnchor="middle"
          data-node={n.id} data-cycle={cycleNode ? 'true' : undefined}>
          <title>{n.label}</title>
          {cycleNode && (n.style.shape === 'CIRCLE'
            ? <circle r={n.width/2 + 6} fill="none" stroke="#b45309" strokeWidth="3"/>
            : <rect x={-n.width/2 - 5} y={-n.height/2 - 5} width={n.width + 10} height={n.height + 10}
                fill="none" stroke="#b45309" strokeWidth="3"/>)}
          {n.style.shape === 'CIRCLE' ? <>
            <circle r={n.width/2} fill={c === 'SUPPORT' ? ink : 'white'} stroke={ink} strokeWidth="2"/>
            {(c === 'MATCH' || c === 'COMBINATION') && <path d="M-10 0H10 M0 -10V10" stroke={ink} strokeWidth="3"/>}
          </> : <>
            <rect x={-n.width/2} y={-n.height/2} width={n.width} height={n.height}
              stroke={ink} strokeDasharray={n.style.dashed ? '5 4' : undefined} fill="white"/>
            <text y="5">{n.label}</text>
          </>}
        </g>
      })}
    </svg>
    {layout.fold.folded && <p>部分节点已折叠，请对照完整关系列表核查。</p>}
  </div>
}
