import { useMemo } from 'react'
import { GraphLesson } from './GraphLesson'
import { GraphLine, GraphSymbol } from './GraphMarks'
import { buildDrawing, CATEGORY_COLORS, type Drawing, type GraphResponse, type QuoteCheck } from './graphModel'
import { formalLesson, type LessonStep } from './lessonModel'

type Props = { data: GraphResponse; drawing: Drawing; quotes: Map<string, QuoteCheck> | null }

export function FormalGraphLesson({ data, drawing, quotes }: Props) {
  const lesson = useMemo(() => formalLesson(data, quotes), [data, quotes])
  // 仅在打开讲解后才展开被折叠的图，不改原图的位置与持久化状态。
  const expanded = useMemo(() => {
    let chart: Drawing | undefined
    return () => chart ??= drawing.hiddenBusinessIds.size
      ? buildDrawing(data.renderInput, data.layout, { nodeOffsets: drawing.displayOffsets })
      : drawing
  }, [data, drawing])
  if (data.layout.cycle || data.renderInput.cycle?.length) return null
  return <GraphLesson {...lesson} title={data.renderInput.meta.caseNo} figureLabel={id => {
    const group = expanded().legend.find(g => g.expressions.some(item => item.relationId === id))
    return group && '[' + group.index + ']'
  }}>
    {step => <FormalDiagram chart={expanded()} step={step}/>}
  </GraphLesson>
}

function FormalDiagram({ chart, step }: { chart: Drawing; step: LessonStep }) {
  const numbers = new Map(chart.legend.map(group => [group.relationNodeId, group.index]))
  const active = step.row.relationId
  return <>
    {chart.routes.map((route, i) => {
      const { edge } = route
      const color = CATEGORY_COLORS[edge.style.category]
      const current = edge.relationIds.includes(active)
      return <g key={i} stroke={color} fill={color} strokeWidth={current ? 3 : 2}
        data-gl={current ? 'current' : edge.relationIds.some(id => step.relations.has(id)) ? 'related' : 'other'}>
        <GraphLine route={route}/>
      </g>
    })}
    {chart.nodes.map(node => {
      const ids = node.originNodeIds.length ? node.originNodeIds : [node.id]
      const current = ids.includes(active)
      const related = ids.some(id => step.relations.has(id) || step.points.has(id))
      const number = numbers.get(node.id)
      return <g key={node.id} data-gl={current ? 'current' : related ? 'related' : 'other'}>
        <GraphSymbol node={node}/>
        {number && <text x={node.x + node.width + 4} y={node.y - 5} fontSize={13}
          fill={CATEGORY_COLORS[node.style.category]}>[{number}]</text>}
      </g>
    })}
  </>
}
