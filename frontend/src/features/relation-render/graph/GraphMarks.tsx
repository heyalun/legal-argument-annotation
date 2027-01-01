import { CATEGORY_COLORS, type DrawRoute, type LayoutNode, type Point } from './graphModel'

function pointsValue(points: Point[]): string {
  return points.map(point => point[0] + ',' + point[1]).join(' ')
}

// 正式画布和讲解窗口共用同一组几何图元，讲解仅改变取景和强调程度。
export function GraphLine({ route, cycleColor }: { route: DrawRoute; cycleColor?: string }) {
  const { points, head, edge } = route
  return <>
    {cycleColor && points.length > 1 && <polyline fill="none" points={pointsValue(points)}
      stroke={cycleColor} strokeWidth={8} opacity={0.45}/>}
    {points.length > 1 && <polyline fill="none" points={pointsValue(points)}
      strokeDasharray={edge.style.dashed ? '6 4' : undefined}/>}
    {head.length === 3 && <polygon stroke="none" points={pointsValue(head)}/>}
  </>
}

export function GraphSymbol({ node }: { node: LayoutNode }) {
  const color = CATEGORY_COLORS[node.style.category]
  const cx = node.x + node.width / 2
  const cy = node.y + node.height / 2
  if (node.style.shape === 'CIRCLE') return <>
    <circle cx={cx} cy={cy} r={node.width / 2}
      fill={node.style.category === 'SUPPORT' ? color : '#ffffff'} stroke={color} strokeWidth={2}/>
    {(node.style.category === 'MATCH' || node.style.category === 'COMBINATION') &&
      <path stroke={color} strokeWidth={3} fill="none" d={`M${cx - 10} ${cy}h20 M${cx} ${cy - 10}v20`}/>}
  </>
  const muted = node.style.category === 'NON_PROPOSITION'
  return <>
    <rect x={node.x} y={node.y} width={node.width} height={node.height}
      fill={muted ? '#f3f4f6' : '#ffffff'} stroke={muted ? '#abb4c0' : color}
      strokeDasharray={node.style.dashed ? '6 4' : undefined}/>
    <text x={cx} y={cy + 5} textAnchor="middle" fill={color} style={{ userSelect: 'none' }}>{node.label}</text>
  </>
}
