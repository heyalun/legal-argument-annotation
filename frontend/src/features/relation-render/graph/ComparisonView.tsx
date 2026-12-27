import { useMemo } from 'react'
import {
  CATEGORY_COLORS,
  buildDrawing,
  relationDiffLabel,
  type ComparisonLane,
  type ComparisonResponse,
  type Drawing,
  type LayoutNode,
  type Point,
  type RelationDiffCode,
} from './graphModel'

const LANE_LINE_STYLES: (string | undefined)[] = [
  undefined,
  '10 5',
  '2 5',
  '10 4 2 4',
  '14 5',
]
const LANE_COLORS = ['#23354b', '#175faf', '#176749', '#7544a2', '#915309']
const CYCLE_COLOR = '#b45309'
const DIFF_COLOR = '#b33435'
const SVG_FONT =
  "'Segoe UI', 'PingFang SC', 'Microsoft YaHei', 'Noto Sans SC', system-ui, sans-serif"

function pointsValue(points: Point[]): string {
  return points.map((point) => `${point[0]},${point[1]}`).join(' ')
}

function laneDash(laneIndex: number): string | undefined {
  return LANE_LINE_STYLES[laneIndex % LANE_LINE_STYLES.length]
}

type LaneDiagram = {
  drawing: Drawing
  width: number
  height: number
  diffRelations: Set<string>
  diffCodes: Map<string, RelationDiffCode[]>
  cycleNodes: Set<string>
  cycleLinks: Set<string>
}

function prepareLane(lane: ComparisonLane): LaneDiagram {
  const drawing = buildDrawing(lane.renderInput, lane.layout, { respectFold: false })
  let right = 24
  let bottom = 24
  for (const node of drawing.nodes) {
    if (node.kind !== 'NON_PROPOSITION') right = Math.max(right, node.x + node.width)
    else right = Math.max(right, node.x + 72)
    bottom = Math.max(bottom, node.y + node.height)
  }
  for (const route of drawing.routes) {
    for (const point of [...route.points, ...route.head]) {
      right = Math.max(right, point[0])
      bottom = Math.max(bottom, point[1])
    }
  }
  const diffCodes = new Map<string, RelationDiffCode[]>()
  for (const diff of lane.differences) diffCodes.set(diff.relationId, diff.codes)
  return {
    drawing,
    width: Math.max(220, right + 24),
    height: Math.max(140, bottom + 24),
    diffRelations: new Set(lane.diffRelationIds),
    diffCodes,
    cycleNodes: new Set(lane.layout.cycle?.nodeIds ?? []),
    cycleLinks: new Set(lane.layout.cycle?.linkIds ?? []),
  }
}

function LaneNode({ node, diagram, viewWidth }: { node: LayoutNode; diagram: LaneDiagram; viewWidth: number }) {
  const color = CATEGORY_COLORS[node.style.category]
  const isNonProposition = node.kind === 'NON_PROPOSITION'
  const isDiff = node.originNodeIds.some((id) => diagram.diffRelations.has(id))
  const isCycle = node.originNodeIds.some((id) => diagram.cycleNodes.has(id))
  const width = isNonProposition ? Math.max(72, viewWidth - 48) : node.width
  const cx = node.x + width / 2
  const cy = node.y + node.height / 2
  return (
    <g
      data-node={node.id}
      data-origin={node.originNodeIds.join(' ')}
      data-kind={node.kind}
      data-category={node.style.category}
      data-diff-node={isDiff ? 'true' : undefined}
      data-cycle={isCycle ? 'true' : undefined}
      fill={color}
      opacity={node.style.translucent ? 0.55 : 1}
    >
      <title>
        {node.kind === 'RELATION'
          ? node.expression ?? node.label
          : `${node.label}${node.typeCode ? ` · ${node.typeCode}` : ''}`}
      </title>
      {isDiff &&
        (node.style.shape === 'CIRCLE' ? (
          <circle
            cx={cx}
            cy={cy}
            r={node.width / 2 + 5}
            fill="none"
            stroke={DIFF_COLOR}
            strokeWidth={2.5}
            strokeDasharray="5 3"
            data-diff-ring="true"
          />
        ) : (
          <rect
            x={node.x - 4}
            y={node.y - 4}
            width={width + 8}
            height={node.height + 8}
            rx={5}
            fill="none"
            stroke={DIFF_COLOR}
            strokeWidth={2.5}
            strokeDasharray="5 3"
            data-diff-ring="true"
          />
        ))}
      {isCycle &&
        (node.style.shape === 'CIRCLE' ? (
          <circle
            cx={cx}
            cy={cy}
            r={node.width / 2 + 8}
            fill="none"
            stroke={CYCLE_COLOR}
            strokeWidth={3}
          />
        ) : (
          <rect
            x={node.x - 7}
            y={node.y - 7}
            width={width + 14}
            height={node.height + 14}
            rx={7}
            fill="none"
            stroke={CYCLE_COLOR}
            strokeWidth={3}
          />
        ))}
      {node.style.shape === 'CIRCLE' ? (
        <>
          <circle
            cx={cx}
            cy={cy}
            r={node.width / 2}
            fill={node.style.category === 'SUPPORT' ? color : '#ffffff'}
            stroke={color}
            strokeWidth={2}
          />
          {(node.style.category === 'MATCH' || node.style.category === 'COMBINATION') && (
            <path
              stroke={color}
              strokeWidth={3}
              fill="none"
              d={`M${cx - 10} ${cy}h20 M${cx} ${cy - 10}v20`}
            />
          )}
        </>
      ) : (
        <>
          <rect
            x={node.x}
            y={node.y}
            width={width}
            height={node.height}
            fill={isNonProposition ? '#f3f4f6' : '#ffffff'}
            stroke={isNonProposition ? '#abb4c0' : color}
            strokeDasharray={node.style.dashed ? '6 4' : undefined}
          />
          <text
            x={cx}
            y={cy + 5}
            textAnchor="middle"
            fill={color}
            fontSize={16}
            style={{ userSelect: 'none' }}
          >
            {node.label}
          </text>
        </>
      )}
    </g>
  )
}

function LaneCard({ lane, laneIndex }: { lane: ComparisonLane; laneIndex: number }) {
  const diagram = useMemo(() => prepareLane(lane), [lane])
  const relationExpression = new Map(
    lane.renderInput.nodes
      .filter((node) => node.kind === 'RELATION')
      .map((node) => [node.id, node.expression ?? node.label]),
  )
  const dash = laneDash(laneIndex)
  const laneColor = LANE_COLORS[laneIndex % LANE_COLORS.length]
  const hasCycle = Boolean(lane.layout.cycle)
  return (
    <article
      className="wg-cmp-lane"
      data-comparison-lane={lane.versionId}
      data-lane-style={laneIndex}
      data-lane-cycle={hasCycle ? 'true' : undefined}
      aria-label={`对照通道 ${lane.versionId}`}
    >
      <header className="wg-cmp-lane-head">
        <div className="wg-cmp-lane-title">
          <span className="badge badge-muted">标注员版本</span>
          <h3>{lane.versionId}</h3>
          <svg width="58" height="14" aria-hidden="true" className="wg-cmp-swatch">
            <line
              x1="2"
              y1="7"
              x2="56"
              y2="7"
              stroke={laneColor}
              strokeWidth="2.5"
              strokeDasharray={dash}
            />
          </svg>
        </div>
        <div className="badge-row">
          <span className="badge badge-warn">非正式 · 不可导出</span>
          {lane.renderInput.meta.preview && <span className="badge badge-muted">预览</span>}
          <span className="badge badge-muted">
            关系 {lane.renderInput.nodes.filter((node) => node.kind === 'RELATION').length} · 差异{' '}
            {lane.differences.length}
          </span>
        </div>
      </header>
      {hasCycle && (
        <p className="notice notice-warn wg-cmp-cycle" data-cycle-warning="true">
          结构存在循环，请检查关系方向。当前通道已高亮环节点与边，不满足导出条件。
        </p>
      )}
      <div className="wg-cmp-canvas">
        <svg
          className="wg-cmp-svg"
          viewBox={`0 0 ${diagram.width} ${diagram.height}`}
          role="img"
          aria-label={`${lane.versionId} 论证图示：${diagram.drawing.nodes.length} 个可见节点`}
          data-comparison-svg={lane.versionId}
          fontFamily={SVG_FONT}
          fontSize={16}
        >
          <g data-layer="edges">
            {diagram.drawing.routes.map((route, routeIndex) => {
              const { edge, points, head } = route
              if (points.length === 0 && head.length === 0) return null
              const isDiff = edge.relationIds.some((id) => diagram.diffRelations.has(id))
              const isCycle =
                diagram.cycleLinks.has(edge.id) ||
                edge.relationIds.some((id) => diagram.cycleNodes.has(id))
              const color = isDiff ? DIFF_COLOR : CATEGORY_COLORS[edge.style.category]
              const codes = edge.relationIds.flatMap((id) => diagram.diffCodes.get(id) ?? [])
              return (
                <g
                  key={`${edge.id}-${routeIndex}`}
                  data-edge={edge.id}
                  data-route-index={routeIndex}
                  data-relation={edge.relationIds.join(' ')}
                  data-diff-edge={isDiff ? 'true' : undefined}
                  data-cycle={isCycle ? 'true' : undefined}
                  stroke={color}
                  fill={color}
                  strokeWidth={isDiff ? 3 : 2}
                  opacity={edge.style.translucent ? 0.55 : 1}
                >
                  <title>
                    {`${edge.expression}${isDiff ? `（差异：${codes.map(relationDiffLabel).join('、')}）` : ''}`}
                  </title>
                  {isCycle && points.length > 1 && (
                    <polyline
                      fill="none"
                      points={pointsValue(points)}
                      stroke={CYCLE_COLOR}
                      strokeWidth={8}
                      opacity={0.45}
                    />
                  )}
                  {points.length > 1 && (
                    <polyline
                      fill="none"
                      points={pointsValue(points)}
                      stroke={color}
                      strokeWidth={isDiff ? 3 : 2}
                      strokeDasharray={isDiff ? '7 4' : edge.style.dashed ? '6 4' : undefined}
                    />
                  )}
                  {head.length === 3 && (
                    <polygon stroke="none" points={pointsValue(head)} />
                  )}
                </g>
              )
            })}
          </g>
          <g data-layer="nodes">
            {diagram.drawing.nodes.map((node) => (
              <LaneNode key={node.id} node={node} diagram={diagram} viewWidth={diagram.width} />
            ))}
          </g>
        </svg>
      </div>
      {lane.differences.length > 0 ? (
        <ul className="wg-cmp-diffs" aria-label={`${lane.versionId} 差异关系`}>
          {lane.differences.map((diff) => (
            <li key={diff.relationId} data-diff-item={`${lane.versionId}:${diff.relationId}`}>
              <span className="wg-cmp-diff-mark" aria-hidden="true" />
              <code>{diff.relationId}</code>
              <code className="wg-cmp-expr">{relationExpression.get(diff.relationId) ?? '—'}</code>
              <span className="badge badge-diff">
                {diff.codes.map(relationDiffLabel).join(' / ')}
              </span>
            </li>
          ))}
        </ul>
      ) : (
        <p className="hint wg-cmp-no-diff">本通道无授权差异标记（不补造差异边）。</p>
      )}
    </article>
  )
}

export const REQUIRED_COMPARISON_PLATFORM_FIELDS = [
  '当前用户可读取的关系比对报告，须与工作项及提交版本一致，且 current=true。',
  '报告需包含算法版本和至少两个可见的标注版本。',
  'lanes[].versionId：授权版本标识（仅用于并列区分，不泄露不可见标注员身份）',
  'lanes[].renderInput：schemaVersion=1.0、view=COMPARISON、meta{workId,caseNo,pRev,rRev=null,finalId=null,gRev,dRev,exportReady=false,preview,generatedAt}、nodes[]、edges[]、cycle、warnings[]（每通道按授权快照独立投影，含冻结非命题要素但不参与连线）',
  'lanes[].layout：该通道的 ArgumentGraphLayout.LayoutResult（node/edge/cycle/fold/warnings/preview/exportReady=false）',
  'lanes[].differences[]：{relationId, codes[]}，codes 仅取 RELATION_TYPE_MISMATCH / DIRECTION_OR_TARGET_MISMATCH / RELATION_MISSING_OR_EXTRA；relationId 必须存在于该通道关系节点',
  'lanes[].diffRelationIds[] 与 lanes[].diffEdgeIds[]：由甲侧按授权差异与布局派生并保持一致，前端只按此叠加红色虚线，不重算差异',
] as const

export function ComparisonUnavailable({ workId }: { workId: string }) {
  return (
    <section className="panel wg-cmp-unavailable" data-comparison-unavailable="true">
      <span className="badge badge-warn">标注对照视图 · 暂不可用</span>
      <h2>未取得当前有效的授权对照报告</h2>
      <p>请确认当前账号具有查看权限，且该工作项有与当前版本匹配的有效关系比对报告。可切换到完整视图或命题轮视图。</p>
      <details>
        <summary>查看对照条件</summary>
        <p>工作项 <code>{workId}</code> 仅展示通过校验的授权版本，不补造差异。</p>
        <ul>
          {REQUIRED_COMPARISON_PLATFORM_FIELDS.map((field) => <li key={field}>{field}</li>)}
        </ul>
      </details>
    </section>
  )
}

export function ComparisonView({
  comparison,
  banner,
}: {
  comparison: ComparisonResponse
  banner?: string
}) {
  return (
    <section className="wg-cmp" data-comparison-view="true">
      {banner && (
        <div className="notice wg-cmp-banner" data-comparison-banner="true">
          {banner}
        </div>
      )}
      <div className="wg-cmp-note panel" data-comparison-legend="true">
        <div>
          <strong>标注对照视图（非正式 · 不可导出）</strong>
          <p className="hint">
            并列展示 {comparison.lanes.length} 个授权提交版本；红色虚线标出差异边，差异码仅来自
            proposition/difference-rules.json relationDiff 三类，不写入正式 rRev，不重算差异。
          </p>
        </div>
        <dl className="wg-cmp-legend-grid">
          <div>
            <dt>
              <span className="wg-cmp-diff-mark" aria-hidden="true" /> 差异边
            </dt>
            <dd>红色虚线（7 4）与差异节点描边；仅按授权差异标记叠加</dd>
          </div>
          <div>
            <dt>通道线型</dt>
            <dd>≤5 名标注员以不同线型区分；对照仅支持 2~5 个版本</dd>
          </div>
          <div>
            <dt>结构循环</dt>
            <dd>琥珀色高亮环节点与边，提示“结构存在循环，请检查关系方向”</dd>
          </div>
          <div>
            <dt>版本标识</dt>
            <dd>布局算法 v{comparison.algorithmVersion} · preview={String(comparison.preview)}</dd>
          </div>
        </dl>
      </div>
      <div className="wg-cmp-lanes">
        {comparison.lanes.map((lane, index) => (
          <LaneCard key={lane.versionId} lane={lane} laneIndex={index} />
        ))}
      </div>
    </section>
  )
}
