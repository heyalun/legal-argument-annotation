import { names, type Point, type Row } from '../editor/model'
import type { GraphResponse, QuoteCheck, RenderInputEdge } from './graphModel'

export type LessonRow = Pick<Row, 'kind' | 'relationId' | 'expression' | 'operands'>
export type LessonPoint = Pick<Point, 'id' | 'type' | 'text'> & { label: string }

// 讲解使用原始关系的角色与顺序。共用一个图形的 J、M 仍是两个步骤。
export function formalLesson(data: GraphResponse, quotes: Map<string, QuoteCheck> | null) {
  const { nodes, edges } = data.renderInput
  const inputs = new Map<string, RenderInputEdge[]>()
  const relations = new Set(nodes.filter(node => node.kind === 'RELATION').map(node => node.id))
  for (const edge of edges) {
    const list = inputs.get(edge.to) ?? []
    list.push(edge)
    inputs.set(edge.to, list)
  }
  const points: LessonPoint[] = []
  const rows: LessonRow[] = []
  for (const node of nodes) {
    if (node.kind === 'PROPOSITION') {
      const check = quotes?.get(node.id)
      points.push({ id: node.id, type: node.typeCode ?? '', label: node.label,
        text: check?.verified ? check.quote ?? '' : '' })
    } else if (node.kind === 'RELATION' && node.relationKind) {
      rows.push({
        relationId: node.id, kind: node.relationKind, expression: node.expression ?? node.label,
        operands: (inputs.get(node.id) ?? []).sort((a, b) => a.ordinal - b.ordinal).map(edge => ({
          id: edge.from, role: edge.role, kind: relations.has(edge.from) ? 'RELATION' : 'PROPOSITION',
        })),
      })
    }
  }
  return { rows, points }
}

// 仅沿显式引用从内到外走一遍，不把相邻箭头推断为新关系。
export function lessonOrder(rows: readonly LessonRow[], points: readonly LessonPoint[]) {
  const byId = new Map(rows.map(row => [row.relationId, row]))
  const byPoint = new Map(points.map(point => [point.id, point]))
  const steps: LessonRow[] = []
  const positions = new Map<string, number>()
  const visiting = new Set<string>()
  function visit(row: LessonRow): boolean {
    const { relationId, operands, kind } = row
    if (positions.has(relationId)) return true
    if (visiting.has(relationId) || operands.length < 2) return false
    if (kind === 'J' || kind === 'I') {
      if (operands.some(o => o.role !== 'MEMBER')) return false
    } else if (operands.length !== 2 || !operands.some(o => o.role === 'SOURCE') || !operands.some(o => o.role === 'TARGET')) return false
    visiting.add(relationId)
    for (const operand of operands) {
      if (operand.kind === 'RELATION') {
        const child = byId.get(operand.id)
        if (!child || !visit(child)) return false
      } else if (!byPoint.has(operand.id)) return false
    }
    visiting.delete(relationId)
    positions.set(relationId, steps.length)
    steps.push(row)
    return true
  }
  if (!rows.length || byId.size !== rows.length || !rows.every(visit)) return null
  return { steps, positions, byPoint }
}

export type Lesson = NonNullable<ReturnType<typeof lessonOrder>>

const roles = {
  S: ['理由', '结论'], A: ['反对理由', '反对对象'], M: ['个别判断', '一般判断'],
  J: ['共同理由'], I: ['原文表述'],
}

export function lessonStep(plan: Lesson, index: number) {
  const row = plan.steps[index]
  const members = row.kind === 'J' || row.kind === 'I'
  const operands = members ? row.operands : [row.operands.find(o => o.role === 'SOURCE')!, row.operands.find(o => o.role === 'TARGET')!]
  const relations = new Set<string>()
  const points = new Set<string>()
  function include(r: LessonRow) {
    if (relations.has(r.relationId)) return
    relations.add(r.relationId)
    for (const o of r.operands) {
      if (o.kind === 'RELATION') include(plan.steps[plan.positions.get(o.id)!])
      else points.add(o.id)
    }
  }
  include(row)
  const parts = operands.map((o, i) => {
    const role = roles[row.kind][members ? 0 : i]
    if (o.kind === 'PROPOSITION') {
      const point = plan.byPoint.get(o.id)!
      return { role, label: point.label, point }
    }
    const jump = plan.positions.get(o.id)!
    const child = plan.steps[jump]
    const label = '第 ' + (jump + 1) + ' 步的' + names[child.kind] + '关系'
    return { role, label, jump, child }
  })
  const [source, target] = parts
  const list = parts.map(p => p.label).join('、')
  const explanation = {
    S: source.label + (source.child ? '为 ' : ' 为 ') + target.label + ' 提供了理由。',
    A: source.label + (target.child ? ' 质疑的是' : ' 反对 ') + target.label + '。',
    J: list + ' 共同构成一组理由，缺一不可。',
    M: (source.child ? '第 ' + (source.jump + 1) + ' 步组合出的个别判断' : source.label + ' 的个别判断') +
      '与 ' + target.label + ' 的一般判断相匹配。',
    I: '图中将 ' + list + ' 标为同一命题。',
  }[row.kind]
  return { row, parts, explanation, relations, points }
}

export type LessonStep = ReturnType<typeof lessonStep>
