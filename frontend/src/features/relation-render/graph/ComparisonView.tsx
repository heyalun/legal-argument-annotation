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
          结构存在循环，请检查关系方向。当前通道已高亮环节点与边，不满足导出条件（FR-F8-07）。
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
  '授权只读端点：GET /api/v1/annotation/works/{workId}/graph?view=COMPARISON&rev={rRev}（或甲侧确认的等价端点；VIEW_GRAPH + 与正式图相同的可见性/定稿门禁，仅返回当前主体有权查看的版本）',
  '顶层字段：algorithmVersion、preview、exportReady（恒为 false）、lanes（2~5 个授权版本）',
  'lanes[].versionId：授权版本标识（仅用于并列区分，不泄露不可见标注员身份）',
  'lanes[].renderInput：schemaVersion=1.0、view=COMPARISON、meta{workId,caseNo,pRev,rRev=null,finalId=null,gRev,dRev,exportReady=false,preview,generatedAt}、nodes[]、edges[]、cycle、warnings[]（每通道按授权快照独立投影，含冻结非命题要素但不参与连线）',
  'lanes[].layout：该通道的 ArgumentGraphLayout.LayoutResult（node/edge/cycle/fold/warnings/preview/exportReady=false）',
  'lanes[].differences[]：{relationId, codes[]}，codes 仅取 RELATION_TYPE_MISMATCH / DIRECTION_OR_TARGET_MISMATCH / RELATION_MISSING_OR_EXTRA；relationId 必须存在于该通道关系节点',
  'lanes[].diffRelationIds[] 与 lanes[].diffEdgeIds[]：由甲侧按授权差异与布局派生并保持一致，前端只按此叠加红色虚线，不重算差异',
] as const

export function ComparisonUnavailable({ workId }: { workId: string }) {
  return (
    <section className="panel wg-cmp-unavailable" data-comparison-unavailable="true">
      <div className="badge-row">
        <span className="badge badge-warn">标注对照视图 · 暂不可用</span>
        <span className="badge badge-muted">缺少甲侧授权对照接口</span>
        <span className="badge badge-muted">不补造差异 / 不按前端隐藏过滤</span>
      </div>
      <h2>当前无法读取授权对照数据，页面不渲染任何替代通道或伪造差异边</h2>
      <p className="hint">
        工单核查结论：现有平台接口无法在“仅使用当前主体授权投影”的前提下拼出多标注员并排图示与差异叠加，因此本视图明确显示不可用；FULL 完整视图与命题轮视图不受影响。
      </p>
      <div className="wg-cmp-unavailable-grid">
        <article>
          <h3>现状与授权边界</h3>
          <ul>
            <li>
              <code>GET /api/v1/annotation/works/{workId}/graph?rev=formal</code>{' '}
              仅返回定稿后的 <code>FULL</code> 单份正式快照（<code>RenderInputProjection</code>{' '}
              原仅接受 FULL，现已在丁域扩展命题轮与对照投影，但平台端点仍未暴露对照）。
            </li>
            <li>
              <code>POST /api/v1/annotation/works/{workId}/relation-compare</code>{' '}
              仅 <code>ADJUDICATE_RELATION</code> 且仅 <code>PENDING_RELATION_ADJUDICATION</code>{' '}
              可调用；其 <code>versions[].relations[]</code> 只有{' '}
              <code>relationId / expression / signature</code>，缺少操作数角色与绘图所需节点，不能还原各通道图示；且同轮标注员互不可见，不能借前端隐藏绕过授权。
            </li>
            <li>
              <code>adjudication-records/&#123;round&#125;</code>{' '}
              仅返回裁定者本人的记录，不能补齐其他标注员版本；页面不调用任何裁定写接口或比对接口来凑数据。
            </li>
          </ul>
        </article>
        <article>
          <h3>甲侧接口需补齐字段（联调清单）</h3>
          <ul>
            {REQUIRED_COMPARISON_PLATFORM_FIELDS.map((field) => (
              <li key={field}>{field}</li>
            ))}
          </ul>
        </article>
        <article>
          <h3>丙侧差异口径（contracts/proposition/difference-rules.json）</h3>
          <ul>
            <li>
              <code>RELATION_TYPE_MISMATCH</code> · {relationDiffLabel('RELATION_TYPE_MISMATCH')}：操作数集合相同、类型不同，两侧分别指向不同版本的已存在关系。
            </li>
            <li>
              <code>DIRECTION_OR_TARGET_MISMATCH</code> · {relationDiffLabel('DIRECTION_OR_TARGET_MISMATCH')}：类型相同但方向/目标不同，两侧分别指向不同版本的已存在关系。
            </li>
            <li>
              <code>RELATION_MISSING_OR_EXTRA</code> · {relationDiffLabel('RELATION_MISSING_OR_EXTRA')}：仅部分版本存在，仅 1 个存在侧；多方按 presence 严格多数，平票交裁定。
            </li>
            <li>
              对照仅支持 2~5 个版本（multiPartyRule）；差异叠加属于视图派生，不写入正式{' '}
              <code>rRev</code>；前端只消费授权差异，不重算、不推断。
            </li>
          </ul>
        </article>
      </div>
      <p className="hint" data-comparison-fixture-note="true">
        丁域去敏夹具预览（仅开发走查对照渲染，不连接业务服务）：开发服务器路径{' '}
        <code>/src/features/relation-render/graph/comparison-preview.html</code>；正式联调仍以甲侧授权对照接口为准。
      </p>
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
            并列展示 {comparison.lanes.length} 个授权提交版本；红色虚线标出差异边（FR-F8-06），差异码仅来自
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
            <dd>≤5 名标注员以不同线型区分（FR-F7-03）；对照仅支持 2~5 个版本</dd>
          </div>
          <div>
            <dt>结构循环</dt>
            <dd>琥珀色高亮环节点与边，提示“结构存在循环，请检查关系方向”（FR-F8-07）</dd>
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
