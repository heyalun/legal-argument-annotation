
import { names, depthWarning, type Point, type Row } from './model'

type Branch = Pick<Row,'kind'|'operands'> & {seq?:number}

export function Tree({row,rows,points,depth}: {
  row: Branch; rows: Row[]; points: readonly Point[]; depth: number
}) {
  function children(parent: Branch) {
    return <ul>{parent.operands.map((o,i) => {
      const p = o.kind === 'PROPOSITION' && points.find(x => x.id === o.id)
      const r = o.kind === 'RELATION' && rows.find(x => x.relationId === o.id)
      const role = o.role === 'MEMBER' ? '成员' : ({
        M:['个别','一般'], S:['支持者','被支持者'], A:['反对者','被反对者']
      } as Record<string,string[]>)[parent.kind]?.[o.role === 'SOURCE' ? 0 : 1]
      return <li key={i}><small>{role}　</small>
        {p ? 'p'+p.seq+' · '+p.type : r ? <><b>#{r.seq} {r.kind} {names[r.kind]}</b>{children(r)}</> : '引用失效'}
      </li>
    })}</ul>
  }
  return <details className="rr-tree" open={row.seq === undefined ? true : undefined}>
    <summary>{row.seq ? '结构树' : '待保存结构树'} · {depth} 层 {depthWarning(depth)}</summary>
    <b>{row.seq && '#'+row.seq} {row.kind} {names[row.kind]}</b>{children(row)}
  </details>
}
