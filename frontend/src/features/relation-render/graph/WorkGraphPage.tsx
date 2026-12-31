import { elementGroup } from '../../../elementGroup'
import { WorkContext } from '../../platform/workNavigation'
import { Count } from '../paper/Count'
import {
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type KeyboardEvent as ReactKeyboardEvent,
  type PointerEvent as ReactPointerEvent,
} from 'react'
import { ApiError, apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link, useRouter } from '../../../router'
import { ErrorNotice, LoadingLine, PageHeader } from '../../platform/ui'
import { projectReport, type AuthorizedComparison } from './projectReport'
import { ComparisonView, ComparisonUnavailable } from './ComparisonView'
import {
  CATEGORY_COLORS,
  GRAPH_VIEW_OPTIONS,
  GraphResponseError,
  MAX_SCALE,
  MISSING_DETAIL_FIELDS,
  PROPOSITION_TYPES,
  buildDrawing,
  buildPropositionRoundResponse,
  centerOnPoint,
  clampScale,
  collapseableNodeCount,
  findVisualNodeId,
  fitTransform,
  frozenPropositionsQueryPath,
  graphQueryPath,
  locatorOptions,
  nodeCenter,
  nodeDetail,
  nodeKindLabel,
  operandLabel,
  parseGraphView,
  propositionTypeDistribution,
  readFrozenPropositions,
  readGraphResponse,
  readReasoningContext,
  readStoredWorkGraphView,
  reasoningContextQueryPath,
  relationTypeLabel,
  typeLabel,
  verifyPropositionQuotes,
  workGraphViewVersion,
  writeStoredWorkGraphView,
  zoomAt,
  type DrawCaption,
  type Drawing,
  type FrozenPropositions,
  type GraphResponse,
  type GraphView,
  type LayoutNode,
  type LocatorOption,
  type NodeOffset,
  type Point,
  type QuoteCheck,
  type ViewStorage,
  type ViewTransform,
} from './graphModel'
import './graph.css'

const SVG_FONT =
  "'Segoe UI', 'PingFang SC', 'Microsoft YaHei', 'Noto Sans SC', system-ui, sans-serif"
const DRAG_THRESHOLD = 3
const DEFAULT_VIEWPORT = { width: 960, height: 560 }
const EMPTY_COLLAPSED_ROOTS: ReadonlySet<string> = new Set()
const PROPOSITION_TYPE_SET: ReadonlySet<string> = new Set(PROPOSITION_TYPES)
const CYCLE_COLOR = '#b45309'

function getViewStorage(): ViewStorage | null {
  try {
    return typeof window === 'undefined' ? null : window.localStorage
  } catch {
    return null
  }
}

type LoadState =
  | { status: 'idle' }
  | { status: 'loading' }
  | { status: 'ready'; data: GraphResponse }
  | { status: 'empty'; data: GraphResponse }
  | { status: 'error'; error: unknown }

type DragState =
  | {
      kind: 'pan'
      pointerId: number
      startX: number
      startY: number
      startTx: number
      startTy: number
      moved: boolean
    }
  | {
      kind: 'node'
      pointerId: number
      nodeId: string
      startX: number
      startY: number
      startDx: number
      startDy: number
      scale: number
      moved: boolean
    }

type RoundLoadState =
  | { status: 'idle' }
  | { status: 'loading' }
  | {
      status: 'ready'
      response: GraphResponse
      frozen: FrozenPropositions
      quotes: Map<string, QuoteCheck>
      quoteIssue: string | null
      unverifiedQuotes: number
    }
  | { status: 'error'; error: unknown }

function roundErrorDetail(error: unknown): string {
  if (error instanceof GraphResponseError) return error.message
  if (error instanceof ApiError) {
    return error.code ? `${error.status} ${error.code}` : String(error.status)
  }
  if (error instanceof Error) return error.message
  return '未知错误'
}

function roundErrorGuidance(error: unknown): string {
  if (error instanceof GraphResponseError) {
    return error.missing.length > 0
      ? `冻结命题/理由上下文响应缺少字段：${error.missing.join('、')}；不展示命题轮视图，也不补造命题或类型分布。`
      : `${error.message}；页面不展示命题轮视图。`
  }
  if (error instanceof ApiError) {
    if (error.status === 409 && error.code === 'BASE_CHANGED') {
      return '冻结命题版本与当前活跃 pRev 不一致（可能已解冻或换版），命题轮视图拒绝回退其他版本。'
    }
    if (error.status === 409 && error.code === 'STAGE_CLOSED') {
      return '命题工作区绑定或 ACTIVE 冻结命题快照尚未就绪，暂无法生成命题轮视图。'
    }
    if (error.status === 403 || error.code === 'SCOPE_DENIED') {
      return '当前主体不具备 VIEW_GRAPH 权限或未被分配，无法读取冻结命题。'
    }
    if (error.status === 404 || error.code === 'NOT_VISIBLE') {
      return '当前主体不可见该工作项或冻结命题不存在（不存在与无权统一返回 404 NOT_VISIBLE）。'
    }
    if (error.status === 401 || error.code === 'UNAUTHENTICATED') {
      return '请先登录后重试（会话过期时请重新登录）。'
    }
    return `读取冻结命题失败（${error.status}${error.code ? ` ${error.code}` : ''}），页面不展示替代数据。`
  }
  if (error instanceof Error && /网络|fetch/i.test(error.message)) {
    return '读取冻结命题失败（网络或服务不可用）；页面不保留旧命题轮视图。'
  }
  return '读取冻结命题失败；页面不展示替代数据。'
}

function ViewTabs({
  activeView, showComparison,
  onChange,
}: {
  activeView: GraphView
  showComparison: boolean
  onChange: (view: GraphView) => void
}) {
  return (
    <section className="panel wg-view-tabs" aria-label="图示视图切换" data-view-tabs="true">
      <div role="tablist" aria-label="论证图示视图" className="wg-view-tablist">
        {GRAPH_VIEW_OPTIONS.filter(o => o.key !== 'COMPARISON' || showComparison).map((option) => {
          const selected = option.key === activeView
          return (
            <button
              key={option.key}
              type="button"
              role="tab"
              id={`wg-tab-${option.key}`}
              aria-selected={selected}
              tabIndex={selected ? 0 : -1}
              onKeyDown={event => {
                if (!['ArrowRight','ArrowLeft','Home','End'].includes(event.key)) return
                event.preventDefault()
                const buttons = Array.from(event.currentTarget.parentElement!.querySelectorAll('button'))
                const step = event.key === 'ArrowRight' ? 1 : -1
                const next = event.key === 'Home' ? buttons[0] : event.key === 'End' ? buttons.at(-1)
                  : buttons[(buttons.indexOf(event.currentTarget) + step + buttons.length) % buttons.length]
                next?.focus()
                next?.click()
              }}
              title={option.hint}
              aria-controls={`wg-view-panel-${option.key}`}
              className={selected ? 'wg-view-tab wg-view-tab-active' : 'wg-view-tab'}
              data-view-tab={option.key}
              onClick={() => onChange(option.key)}
            >
              <strong>{option.label}</strong>

            </button>
          )
        })}
      </div>
    </section>
  )
}

function PropositionDistributionPanel({ data }: { data: GraphResponse }) {
  const rows = propositionTypeDistribution(data.renderInput.nodes)
  const total = rows.reduce((sum, row) => sum + row.count, 0)
  return (
    <section
      className="panel wg-types-panel wg-dist-panel"
      data-type-distribution="true"
      aria-label="命题类型分布"
    >
      <h2>命题类型分布</h2>
      <p className="hint">
        命题轮视图只显示冻结命题与类型分布，不显示关系；命题框只显示序号（p1…），类型不进入框内。
      </p>
      {total === 0 ? (
        <p className="muted">冻结命题为空（0 项）。</p>
      ) : (
        <>
          <p className="wg-dist-total" data-dist-total="true">
            冻结命题 <strong>{total}</strong> 项 · {rows.length} 种类型
          </p>
          <ul className="wg-dist-list">
            {rows.map((row) => {
              const percent = Math.round(row.ratio * 100)
              return (
                <li key={row.typeCode} data-dist-type={row.typeCode}>
                  <div className="wg-dist-row-head">
                    <span className="badge badge-ok">{row.typeCode}</span>
                    <span className="wg-dist-name">{row.name}</span>
                    <span className="wg-dist-count">
                      <Count value={row.count}/>  项 · {percent}%
                    </span>
                  </div>
                  <div
                    className="wg-dist-bar"
                    role="img"
                    aria-label={`${row.typeCode} ${row.name} ${row.count} 项，占 ${percent}%`}
                  >
                    <span style={{ width: `${(row.ratio * 100).toFixed(1)}%` }} />
                  </div>
                </li>
              )
            })}
          </ul>
        </>
      )}
    </section>
  )
}

type GraphProps = { workId: string; authorizedComparison?: AuthorizedComparison }
export function WorkGraphPage({ workId, authorizedComparison }: GraphProps) {
  const actorId = useActorId()
  // Actor / workId 变化时整页重挂载：旧主体、旧工作项的图、选择与视图态立即清空，迟到回包随卸载丢弃。
  return (
    <ScopedWorkGraphPage
      key={JSON.stringify([actorId, workId])}
      workId={workId}
      actorId={actorId}
      authorizedComparison={authorizedComparison}
    />
  )
}

function errorGuidance(error: unknown): string | null {
  if (error instanceof GraphResponseError) {
    return error.missing.length > 0
      ? `响应缺少字段：${error.missing.join('、')}。页面不渲染不完整数据，也不保留此前图示。`
      : null
  }
  if (error instanceof ApiError) {
    if (error.status === 409 && error.code === 'STAGE_CLOSED') {
      return '正式图示仅在关系轮定稿后生成；未定稿不展示图示，旧图已清空。未定稿预览请使用关系标注或关系裁定中的预览图示。'
    }
    if (error.status === 404 || error.code === 'NOT_VISIBLE') {
      return '当前主体不可见该工作项（不存在与无权统一返回 404 NOT_VISIBLE，不泄露存在性）；请确认已分配且当前操作人正确。'
    }
    if (error.status === 403 || error.code === 'SCOPE_DENIED') {
      return '当前角色不具备 VIEW_GRAPH 权限或未被分配到本工作项，无法查看正式图示。'
    }
    if (error.status === 401 || error.code === 'UNAUTHENTICATED') {
      return '请先登录后重试（会话过期时请重新登录）。'
    }
    if (error.status === 422) {
      return '图示投影或结构校验未通过（如存在结构循环或版本字段缺失）；正式图不展示，请回到关系裁定流程处理。'
    }
  }
  if (error instanceof Error && /网络|fetch/i.test(error.message)) {
    return '读取正式图示失败（网络或服务不可用）；页面不保留上一次的图示。'
  }
  return null
}

function formatNumber(value: number): string {
  return Number.isInteger(value) ? String(value) : value.toFixed(1)
}

function pointsValue(points: Point[]): string {
  return points.map((point) => `${point[0]},${point[1]}`).join(' ')
}

function graphNodeAriaLabel(
  node: LayoutNode,
  inputNodeMap: Map<string, GraphResponse['renderInput']['nodes'][number]>,
): string {
  if (node.kind === 'RELATION') {
    const origins = node.originNodeIds
      .map((id) => inputNodeMap.get(id))
      .filter((item): item is NonNullable<typeof item> => Boolean(item))
    const kinds = Array.from(
      new Set(origins.map((item) => item.relationKind).filter(Boolean)),
    )
      .map((kind) => relationTypeLabel(kind))
      .join(' / ')
    const expressions = origins
      .map((item) => item.expression)
      .filter((value): value is string => Boolean(value))
      .join('；')
    return `关系节点 ${node.symbol ?? ''}${kinds ? `，${kinds}` : ''}${
      expressions ? `，表达式 ${expressions}` : ''
    }`
  }
  const type = node.typeCode ? `，类型 ${typeLabel(node.typeCode)}` : ''
  return `${nodeKindLabel(node.kind)} ${node.label}${type}`
}

function ScopedWorkGraphPage({ workId, actorId, authorizedComparison }: GraphProps & { actorId: string }) {
  const navigation = useContext(WorkContext)
  const { location } = useRouter()
  const [activeView, setActiveView] = useState<GraphView>(() =>
    parseGraphView(location.query.get('view')),
  )
  const [load, setLoad] = useState<LoadState>(() =>
    actorId ? { status: 'loading' } : { status: 'idle' },
  )
  const [generation, setGeneration] = useState(0)
  const [roundState, setRoundState] = useState<RoundLoadState>({ status: 'idle' })
  const [roundGeneration, setRoundGeneration] = useState(0)

  const [transform, setTransform] = useState<ViewTransform | null>(null)
  const [foldExpanded, setFoldExpanded] = useState(false)
  const [collapsedRoots, setCollapsedRoots] = useState<Set<string>>(() => new Set())
  const [nodeOffsets, setNodeOffsets] = useState<Record<string, NodeOffset>>({})
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [statusMessage, setStatusMessage] = useState('')
  const [viewport, setViewport] = useState(DEFAULT_VIEWPORT)

  const canvasRef = useRef<HTMLDivElement | null>(null)
  const svgRef = useRef<SVGSVGElement | null>(null)
  const adjustedRef = useRef(false)
  const dragRef = useRef<DragState | null>(null)

  useEffect(() => {
    let active = true
    const requestActor = actorId
    setLoad(actorId ? { status: 'loading' } : { status: 'idle' })
    setRoundState({ status: 'idle' })
    setSelectedId(null)
    setFoldExpanded(false)
    setCollapsedRoots(new Set())
    setNodeOffsets({})
    setStatusMessage('')
    setTransform(null)
    adjustedRef.current = false
    dragRef.current = null
    if (!actorId) {
      return () => {
        active = false
      }
    }
    apiRequest<unknown>(graphQueryPath(workId))
      .then((raw) => {
        if (!active || getActorId() !== requestActor) return
        try {
          const data = readGraphResponse(raw, workId)
          if (data.layout.nodes.length === 0) {
            setLoad({ status: 'empty', data })
            return
          }
          const saved = readStoredWorkGraphView(
            getViewStorage(),
            requestActor,
            workId,
            workGraphViewVersion(data),
          )
          if (saved) {
            const nodeIds = new Set(data.layout.nodes.map((node) => node.id))
            const restoredRoots = new Set(
              saved.collapsedRoots.filter((rootId) => nodeIds.has(rootId)),
            )
            const restoredOffsets: Record<string, NodeOffset> = {}
            for (const [nodeId, offset] of Object.entries(saved.nodeOffsets)) {
              if (nodeIds.has(nodeId)) restoredOffsets[nodeId] = offset
            }
            setTransform(saved.transform)
            setFoldExpanded(saved.foldExpanded)
            setCollapsedRoots(restoredRoots)
            setNodeOffsets(restoredOffsets)
            adjustedRef.current = Boolean(saved.transform)
            if (
              saved.transform ||
              saved.foldExpanded ||
              restoredRoots.size > 0 ||
              Object.keys(restoredOffsets).length > 0
            ) {
              setStatusMessage('已恢复本地保存的视图状态（仅视图，不写业务数据）')
            }
          }
          setLoad({ status: 'ready', data })
        } catch (error) {
          setLoad({ status: 'error', error })
        }
      })
      .catch((error: unknown) => {
        if (active && getActorId() === requestActor) {
          setLoad({ status: 'error', error })
        }
      })
    return () => {
      active = false
    }
  }, [workId, actorId, generation])

  const data = load.status === 'ready' || load.status === 'empty' ? load.data : null

  useEffect(() => {
    if (!actorId || !data || load.status !== 'ready') return
    let active = true
    const requestActor = actorId
    const meta = data.renderInput.meta
    setRoundState({ status: 'loading' })
    ;(async () => {
      try {
        const frozenRaw = await apiRequest<unknown>(
          frozenPropositionsQueryPath(workId, meta.pRev),
        )
        if (!active || getActorId() !== requestActor) return
        const frozen = readFrozenPropositions(frozenRaw, {
          workId,
          pRev: meta.pRev,
          gRev: meta.gRev,
          dRev: meta.dRev,
        })
        const response = buildPropositionRoundResponse(data, frozen)
        let quotes = new Map<string, QuoteCheck>()
        let quoteIssue: string | null = null
        try {
          const contextRaw = await apiRequest<unknown>(reasoningContextQueryPath(workId))
          if (!active || getActorId() !== requestActor) return
          const context = readReasoningContext(contextRaw, frozen)
          const checks = await verifyPropositionQuotes(frozen, context)
          if (!active || getActorId() !== requestActor) return
          quotes = new Map(checks.map((check) => [check.elementId, check]))
        } catch (contextError) {
          quoteIssue = `原文引文不可用：${roundErrorDetail(contextError)}`
        }
        if (!active || getActorId() !== requestActor) return
        const unverifiedQuotes = Array.from(quotes.values()).filter(
          (check) => !check.verified,
        ).length
        setRoundState({
          status: 'ready',
          response,
          frozen,
          quotes,
          quoteIssue,
          unverifiedQuotes,
        })
      } catch (error) {
        if (active && getActorId() === requestActor) {
          setRoundState({ status: 'error', error })
        }
      }
    })()
    return () => {
      active = false
    }
  }, [data, load.status, actorId, workId, roundGeneration])

  const activeGraph: GraphResponse | null =
    activeView === 'FULL'
      ? load.status === 'ready'
        ? data
        : null
      : activeView === 'PROPOSITION_ROUND' && roundState.status === 'ready'
        ? roundState.response
        : null

  const inputNodeMap = useMemo(
    () => new Map((activeGraph?.renderInput.nodes ?? []).map((node) => [node.id, node])),
    [activeGraph],
  )

  const drawing = useMemo(() => {
    if (!activeGraph) return null
    return buildDrawing(activeGraph.renderInput, activeGraph.layout, {
      respectFold: activeView === 'FULL' ? !foldExpanded : false,
      collapsedRoots: activeView === 'FULL' ? collapsedRoots : EMPTY_COLLAPSED_ROOTS,
      nodeOffsets,
    })
  }, [activeGraph, activeView, foldExpanded, collapsedRoots, nodeOffsets])

  const adjacent = useMemo(() => {
    const nodes = new Set<string>(), edges = new Set<string>()
    if (selectedId && drawing) {
      nodes.add(selectedId)
      const relations = new Set(drawing.routes.filter(({edge:e}) =>
        [e.from,e.to,e.relationNodeId,...e.relationIds].includes(selectedId)).map(({edge})=>edge.relationNodeId).filter(Boolean))
      for (const {edge:e} of drawing.routes) {
        if (relations.has(e.relationNodeId) || e.from === selectedId || e.to === selectedId) {
          edges.add(e.id)
          nodes.add(e.from); nodes.add(e.to); nodes.add(e.relationNodeId)
        }
      }
    }
    return { nodes, edges }
  }, [drawing, selectedId])

  const computedFit = useMemo<ViewTransform>(() => {
    if (!drawing) return { scale: 1, tx: 0, ty: 0 }
    return fitTransform(viewport.width, viewport.height, drawing.width, drawing.height)
  }, [drawing, viewport.width, viewport.height])

  const view = transform ?? computedFit
  const canvasStyle = activeView === 'FULL' && drawing && drawing.width > 0 && drawing.height > 0 && viewport.width > 0
    ? {
        height: `clamp(280px, ${Math.round(viewport.width * (drawing.height / drawing.width) + 96)}px, 700px)`,
      }
    : undefined

  useEffect(() => {
    if (!drawing || adjustedRef.current) return
    setTransform(fitTransform(viewport.width, viewport.height, drawing.width, drawing.height))
  }, [drawing, viewport.width, viewport.height])

  useEffect(() => {
    if (load.status !== 'ready' || activeView !== 'FULL') return
    writeStoredWorkGraphView(getViewStorage(), actorId, workId, {
      version: workGraphViewVersion(load.data),
      transform: adjustedRef.current ? transform : null,
      foldExpanded,
      collapsedRoots: Array.from(collapsedRoots),
      nodeOffsets,
    })
  }, [load, activeView, actorId, workId, transform, foldExpanded, collapsedRoots, nodeOffsets])

  const changeView = (next: GraphView) => {
    if (next === activeView) return
    setActiveView(next)
    setSelectedId(null)
    setTransform(null)
    adjustedRef.current = false
    dragRef.current = null
    setFoldExpanded(false)
    setCollapsedRoots(new Set())
    setNodeOffsets({})
    setStatusMessage('')
  }

  useLayoutEffect(() => {
    // 视图切换及异步加载会替换画布，按实际 SVG 可视区重新测量。
    const element = svgRef.current
    if (!element) return
    const update = () => {
      const rect = element.getBoundingClientRect()
      if (rect.width > 0 && rect.height > 0) {
        setViewport((previous) => {
          const next = { width: Math.round(rect.width), height: Math.round(rect.height) }
          return previous.width === next.width && previous.height === next.height
            ? previous
            : next
        })
      }
    }
    update()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(update)
    observer.observe(element)
    return () => observer.disconnect()
  }, [activeGraph, activeView])

  useEffect(() => {
    const element = canvasRef.current
    if (!element) return
    const onWheel = (event: WheelEvent) => {
      if (!svgRef.current) return
      event.preventDefault()
      const rect = svgRef.current.getBoundingClientRect()
      const cx = event.clientX - rect.left
      const cy = event.clientY - rect.top
      const factor = Math.exp(-event.deltaY * 0.0015)
      adjustedRef.current = true
      setTransform((previous) => zoomAt(previous ?? computedFit, factor, cx, cy))
    }
    element.addEventListener('wheel', onWheel, { passive: false })
    return () => element.removeEventListener('wheel', onWheel)
  }, [activeGraph, activeView, computedFit])

  const applyZoom = useCallback(
    (factor: number) => {
      adjustedRef.current = true
      setTransform((previous) =>
        zoomAt(previous ?? computedFit, factor, viewport.width / 2, viewport.height / 2),
      )
    },
    [computedFit, viewport.width, viewport.height],
  )

  const revealCanvas = useCallback(() => {
    const canvas = canvasRef.current
    if (!canvas) return
    const rect = canvas.getBoundingClientRect()
    if (rect.top < 0 || rect.bottom > window.innerHeight) {
      canvas.scrollIntoView({ block: 'center', inline: 'nearest' })
    }
  }, [])

  const fitView = useCallback(() => {
    if (!drawing) return
    adjustedRef.current = false
    setTransform(fitTransform(viewport.width, viewport.height, drawing.width, drawing.height))
    revealCanvas()
    setStatusMessage('已适应窗口（仅本地视图）')
  }, [drawing, viewport.width, viewport.height, revealCanvas])

  const resetView = useCallback(() => {
    adjustedRef.current = false
    dragRef.current = null
    setTransform(null)
    setFoldExpanded(false)
    setCollapsedRoots(new Set())
    setNodeOffsets({})
    setSelectedId(null)
    setStatusMessage('已还原本地视图：缩放、平移、节点拖动与折叠均未写入业务数据。')
  }, [])

  const expandFold = useCallback(() => {
    if (!drawing || !activeGraph?.layout.fold.folded) return
    adjustedRef.current = false
    setTransform(null)
    setFoldExpanded(true)
    setStatusMessage('已展开全部被折叠节点（仅本地视图）')
  }, [drawing, activeGraph])

  const collapseFold = useCallback(() => {
    adjustedRef.current = false
    setTransform(null)
    setFoldExpanded(false)
    setStatusMessage('已恢复按布局的折叠显示（仅本地视图）')
  }, [])

  const selectNode = useCallback(
    (nodeId: string) => {
      setSelectedId(nodeId)
      if (activeGraph) {
        const detail = nodeDetail(activeGraph.renderInput, activeGraph.layout, nodeId)
        if (detail) {
          setStatusMessage(
            `已选中 ${detail.node.label}（${nodeKindLabel(detail.node.kind)}）`,
          )
          return
        }
      }
      setStatusMessage(`已选中 ${nodeId}`)
    },
    [activeGraph],
  )

  const toggleCollapse = useCallback(
    (nodeId: string) => {
      if (!activeGraph) return
      const isCollapsed = collapsedRoots.has(nodeId)
      const next = new Set(collapsedRoots)
      if (isCollapsed) next.delete(nodeId)
      else next.add(nodeId)
      setCollapsedRoots(next)
      adjustedRef.current = false
      setTransform(null)
      const layoutNode = activeGraph.layout.nodes.find((node) => node.id === nodeId)
      const label = layoutNode?.label ?? nodeId
      setStatusMessage(
        isCollapsed
          ? `已展开 ${label} 的子结构（仅本地视图）`
          : `已折叠 ${label} 的嵌套子结构（仅本地视图，不写入业务数据）`,
      )
    },
    [activeGraph, collapsedRoots],
  )

  const locateNode = useCallback(
    (nodeId: string) => {
      if (!activeGraph || !drawing) return
      const layoutNode = activeGraph.layout.nodes.find((node) => node.id === nodeId)
      if (!layoutNode) return
      const origins = layoutNode.originNodeIds.length > 0 ? layoutNode.originNodeIds : [nodeId]
      const hiddenByFold = origins.some((id) => drawing.foldHidden.has(id))
      const hiddenByCollapse =
        origins.some((id) => drawing.collapseHidden.has(id)) ||
        drawing.hiddenBusinessIds.has(nodeId)
      if (hiddenByFold && !foldExpanded) {
        setFoldExpanded(true)
      }
      if (hiddenByCollapse && collapsedRoots.size > 0) {
        setCollapsedRoots(new Set())
      }
      setSelectedId(nodeId)
      const offset = drawing.displayOffsets[nodeId]
      const center = nodeCenter({
        x: layoutNode.x + (offset?.dx ?? 0),
        y: layoutNode.y + (offset?.dy ?? 0),
        width: layoutNode.width,
        height: layoutNode.height,
      })
      const current = transform ?? computedFit
      const scale = clampScale(Math.min(MAX_SCALE, Math.max(current.scale, 1)))
      const centered = centerOnPoint(
        { ...current, scale },
        center.x,
        center.y,
        viewport.width,
        viewport.height,
      )
      // Keep the context of a small graph intact when highlighting a node.
      const fits = drawing.width * current.scale <= viewport.width &&
        drawing.height * current.scale <= viewport.height
      adjustedRef.current = !fits
      setTransform(fits ? computedFit : centered)
      revealCanvas()
      const detail = nodeDetail(activeGraph.renderInput, activeGraph.layout, nodeId)
      setStatusMessage(`已定位到 ${detail?.node.label ?? nodeId}`)
    },
    [
      activeGraph,
      revealCanvas,
      drawing,
      foldExpanded,
      collapsedRoots,
      transform,
      computedFit,
      viewport.width,
      viewport.height,
    ],
  )

  const locateBusinessNode = useCallback(
    (businessId: string) => {
      if (!activeGraph) return
      const visualId = findVisualNodeId(activeGraph.renderInput, activeGraph.layout, businessId)
      if (visualId) locateNode(visualId)
    },
    [activeGraph, locateNode],
  )

  const handleSvgPointerDown = (event: ReactPointerEvent<SVGSVGElement>) => {
    if (event.pointerType === 'mouse' && event.button !== 0) return
    const target = event.target as Element | null
    if (target?.closest('[data-node], [data-fold-hint], [data-collapse-badge]')) return
    const base = transform ?? computedFit
    dragRef.current = {
      kind: 'pan',
      pointerId: event.pointerId,
      startX: event.clientX,
      startY: event.clientY,
      startTx: base.tx,
      startTy: base.ty,
      moved: false,
    }
    try {
      svgRef.current?.setPointerCapture(event.pointerId)
    } catch {
      // 指针捕获不可用时仍可在 SVG 内拖动平移
    }
  }

  const handleNodePointerDown = (
    event: ReactPointerEvent<SVGGElement>,
    nodeId: string,
  ) => {
    if (event.pointerType === 'mouse' && event.button !== 0) return
    const target = event.target as Element | null
    if (target?.closest('[data-collapse-badge]')) return
    event.stopPropagation()
    const offset = drawing?.displayOffsets[nodeId]
    const base = transform ?? computedFit
    dragRef.current = {
      kind: 'node',
      pointerId: event.pointerId,
      nodeId,
      startX: event.clientX,
      startY: event.clientY,
      startDx: offset?.dx ?? 0,
      startDy: offset?.dy ?? 0,
      scale: base.scale,
      moved: false,
    }
    try {
      svgRef.current?.setPointerCapture(event.pointerId)
    } catch {
      // 无指针捕获时在 SVG 内仍可完成拖动
    }
  }

  const handleSvgPointerMove = (event: ReactPointerEvent<SVGSVGElement>) => {
    const drag = dragRef.current
    if (!drag || drag.pointerId !== event.pointerId) return
    const dx = event.clientX - drag.startX
    const dy = event.clientY - drag.startY
    if (!drag.moved && Math.hypot(dx, dy) < DRAG_THRESHOLD) return
    drag.moved = true
    adjustedRef.current = true
    if (drag.kind === 'pan') {
      setTransform((previous) => {
        const base = previous ?? computedFit
        return { ...base, tx: drag.startTx + dx, ty: drag.startTy + dy }
      })
    } else {
      setNodeOffsets((previous) => ({
        ...previous,
        [drag.nodeId]: {
          dx: drag.startDx + dx / drag.scale,
          dy: drag.startDy + dy / drag.scale,
        },
      }))
    }
  }

  const finishPointer = (event: ReactPointerEvent<SVGSVGElement>) => {
    const drag = dragRef.current
    if (!drag || drag.pointerId !== event.pointerId) return
    dragRef.current = null
    try {
      svgRef.current?.releasePointerCapture(event.pointerId)
    } catch {
      // 释放失败无影响
    }
    if (drag.kind === 'node') {
      if (!drag.moved) {
        selectNode(drag.nodeId)
      } else {
        setStatusMessage(
          '节点位置已调整（仅本地视图，不写入业务数据）；修改关系请进入裁定流程。',
        )
      }
    }
  }

  const onNodeKeyDown = (event: ReactKeyboardEvent<SVGGElement>, nodeId: string) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault()
      event.stopPropagation()
      selectNode(nodeId)
    }
  }

  const comparison = useMemo(() => {
    if (activeView !== 'COMPARISON' || !authorizedComparison || !actorId) return null
    try {
      return projectReport(authorizedComparison, actorId, workId).comparison
    } catch {
      return null
    }
  }, [activeView, authorizedComparison, actorId, workId])
  const stateAttr = !actorId ? 'no-actor' : load.status
  const selectedDetail =
    selectedId && activeGraph
      ? nodeDetail(activeGraph.renderInput, activeGraph.layout, selectedId)
      : null
  const selectedCollapseCount =
    activeGraph && selectedDetail
      ? collapseableNodeCount(activeGraph.renderInput, activeGraph.layout, selectedDetail.node.id)
      : 0
  const locator = useMemo(
    () => (activeGraph ? locatorOptions(activeGraph.renderInput, activeGraph.layout) : []),
    [activeGraph],
  )
  const elementNodes = useMemo(
    () => (data ? data.renderInput.nodes.filter((node) => node.kind !== 'RELATION') : []),
    [data],
  )
  const roundQuotes = roundState.status === 'ready' ? roundState.quotes : null
  const quoteRefs = selectedDetail?.node.kind === 'RELATION'
    ? selectedDetail.operands.filter(operand => operand.kind !== 'RELATION').map(operand => operand.from)
    : selectedDetail && (selectedDetail.node.originNodeIds.length ? selectedDetail.node.originNodeIds : [selectedDetail.node.id])
  const selectedQuotes = quoteRefs && roundQuotes
    ? [...new Set(quoteRefs)]
        .map(id => roundQuotes.get(id))
        .filter((check): check is QuoteCheck => check !== undefined)
    : []
  const otherOperands = selectedDetail?.operands.filter(operand =>
    !selectedQuotes.some(quote => quote.elementId === operand.from)
  ) ?? []
  const missingDetailFields =
    selectedQuotes.length > 0 && selectedQuotes.every(check => check.verified)
      ? MISSING_DETAIL_FIELDS.filter(
          (field) => !field.startsWith('原文引文') && !field.startsWith('命题全文'),
        )
      : MISSING_DETAIL_FIELDS
  const cycleNodeIds = new Set(activeGraph?.layout.cycle?.nodeIds ?? [])
  const cycleLinkIds = new Set(activeGraph?.layout.cycle?.linkIds ?? [])

  return (
    <div
      className="page wg-page"
      data-graph-page="work"
      data-work-id={workId}
      data-graph-state={stateAttr}
      data-active-view={activeView}
      data-proposition-round-state={activeView === 'PROPOSITION_ROUND' ? roundState.status : undefined}
    >
      <PageHeader
        title="正式论证图示"
        subtitle={
          <>
            <Link
              className="text-link"
              to={`/platform/works/${encodeURIComponent(workId)}`}
             data-back>
              返回工作项概览
            </Link>
            {data?.renderInput.meta.caseNo && <span className="wg-case">{data.renderInput.meta.caseNo}</span>}
          </>
        }
        actions={
          <div className="btn-row">
          {activeView === 'FULL' && navigation?.visible('export') && data?.layout.exportReady && !data.renderInput.meta.preview &&
            <Link to={'/platform/works/' + encodeURIComponent(workId) + '/export?content=diagram'} className="btn btn-primary">导出图示 →</Link>}
          <button
            type="button"
            className="btn btn-secondary"
            disabled={load.status === 'loading'}
            onClick={() => setGeneration((value) => value + 1)}
          >
            刷新
          </button>
          </div>
        }
      />

      <ViewTabs activeView={activeView} onChange={changeView}
        showComparison={!navigation || !!authorizedComparison || activeView === 'COMPARISON'} />

      {!actorId && <p className="notice notice-warn">请先选择登录主体。</p>}

      {activeView === 'COMPARISON' && (comparison
        ? <ComparisonView key={authorizedComparison?.binding.reportId} comparison={comparison} />
        : <ComparisonUnavailable workId={workId} />)}

      {activeView !== 'COMPARISON' && load.status === 'error' && (
        <>
          <ErrorNotice error={load.error} />
          {errorGuidance(load.error) && (
            <p className="notice notice-warn wg-guidance" data-graph-error-guidance="true">
              {errorGuidance(load.error)}
            </p>
          )}
          <p className="hint">
            {activeView === 'PROPOSITION_ROUND'
              ? '命题轮视图基于正式图的定稿边界与授权元信息；读取正式图示失败时不展示命题轮画布，也不保留旧数据。'
              : '当前未渲染任何图示画布；上一次读取的旧图不会保留。未定稿、无权、结构循环或响应缺字段均走此状态。'}
          </p>
        </>
      )}

      {activeView !== 'COMPARISON' && actorId && load.status === 'loading' && (
        <LoadingLine
          label={activeView === 'FULL' ? '正在读取正式图示…' : '正在读取正式图示元信息…'}
        />
      )}

      {activeView === 'FULL' && load.status === 'empty' && data && (
        <>
          <VersionPanel data={data} />
          <section className="panel wg-empty" data-graph-empty="true">
            <div className="badge-row">
              <span className="badge badge-muted">空图</span>
              <span className="badge badge-muted">0 节点</span>
            </div>
            <p className="lead">
              该工作项已定稿，但正式图示响应没有可显示的节点（0 节点 / 0 连线）。
            </p>
            <p className="hint">
              页面已清空并隐藏此前图示数据，不补造节点或详情。若预期存在命题/关系，请回到命题或关系裁定核对数据。
            </p>
          </section>
        </>
      )}

      {activeView === 'PROPOSITION_ROUND' && load.status === 'empty' && data && (
        <section className="panel wg-empty" data-proposition-round-empty="true">
          <div className="badge-row">
            <span className="badge badge-warn">命题轮视图 · 不可用</span>
            <span className="badge badge-muted">正式图示为空</span>
          </div>
          <p className="lead">正式图示响应为空，不具备生成命题轮视图的授权基准数据。</p>
          <p className="hint">页面不补造命题、类型分布或引文；请回到命题/关系裁定核对定稿数据。</p>
        </section>
      )}

      {activeView === 'PROPOSITION_ROUND' && load.status === 'ready' && data && roundState.status === 'loading' && (
        <LoadingLine label="正在读取冻结命题与命题轮视图…" />
      )}

      {activeView === 'PROPOSITION_ROUND' && load.status === 'ready' && data && roundState.status === 'idle' && (
        <LoadingLine label="正在准备命题轮视图…" />
      )}

      {activeView === 'PROPOSITION_ROUND' && load.status === 'ready' && data && roundState.status === 'error' && (
        <>
          <ErrorNotice error={roundState.error} />
          <p className="notice notice-warn wg-guidance" data-proposition-round-error="true">
            {roundErrorGuidance(roundState.error)}
          </p>
          <p className="hint">
            当前未渲染命题轮画布；冻结命题数据缺失、版本不一致或未授权时页面不展示替代数据，也不回退到其他版本。
          </p>
          <div>
            <button
              type="button"
              className="btn btn-secondary"
              data-proposition-round-retry="true"
              onClick={() => setRoundGeneration((value) => value + 1)}
            >
              重试读取冻结命题
            </button>
          </div>
        </>
      )}

      {load.status === 'ready' &&
        data &&
        activeGraph &&
        drawing &&
        (activeView === 'FULL' || activeView === 'PROPOSITION_ROUND') && (
        <>
          {activeView === 'FULL' ? (
            <VersionPanel data={data} />
          ) : (
            <VersionPanel
              data={activeGraph}
              mode="PROPOSITION_ROUND"
              frozen={roundState.status === 'ready' ? roundState.frozen : undefined}
            />
          )}

          {(activeGraph.layout.cycle ||
            activeGraph.renderInput.warnings.length > 0 ||
            activeGraph.layout.warnings.length > 0 ||
            (activeView === 'PROPOSITION_ROUND' &&
              roundState.status === 'ready' &&
              (roundState.quoteIssue || roundState.unverifiedQuotes > 0))) && (
            <div className="notice notice-warn" role="status" data-graph-warnings="true">
              {activeGraph.layout.cycle && <p>结构存在循环，请检查关系方向。</p>}
              {[...activeGraph.renderInput.warnings, ...activeGraph.layout.warnings].map(
                (warning, index) => (
                  <p key={`${warning.code}-${index}`}>
                    {warning.code}：{warning.message}
                  </p>
                ),
              )}
              {activeView === 'PROPOSITION_ROUND' &&
                roundState.status === 'ready' &&
                roundState.quoteIssue && <p>{roundState.quoteIssue}</p>}
              {activeView === 'PROPOSITION_ROUND' &&
                roundState.status === 'ready' &&
                roundState.unverifiedQuotes > 0 && (
                  <p data-quote-unverified-count="true">
                    有 {roundState.unverifiedQuotes} 项引文未通过 quoteHash 校验，引文内容不显示（不补造原文）。
                  </p>
                )}
            </div>
          )}

          <div className="wg-layout">
            <section
              className="panel wg-canvas-panel"
              aria-label={activeView === 'FULL' ? '正式论证图示画布' : '命题轮视图画布'}
              id={`wg-view-panel-${activeView}`}
              role="tabpanel"
              aria-labelledby={`wg-tab-${activeView}`}
            >
              <div className="wg-toolbar" role="toolbar" aria-label="图示视图工具">
                <div className="wg-toolbar-group">
                  <button
                    type="button"
                    className="btn btn-secondary"
                    onClick={() => applyZoom(1 / 1.2)}
                    disabled={view.scale <= 0.25 + 0.001}
                    aria-label="缩小图示"
                  >
                    缩小 −
                  </button>
                  <span className="wg-zoom-label" data-zoom-label="true">
                    {Math.round(view.scale * 100)}%
                  </span>
                  <button
                    type="button"
                    className="btn btn-secondary"
                    onClick={() => applyZoom(1.2)}
                    disabled={view.scale >= MAX_SCALE - 0.001}
                    aria-label="放大图示"
                  >
                    放大 +
                  </button>
                  <button type="button" className="btn btn-secondary" onClick={fitView}>
                    适应窗口
                  </button>
                  <button type="button" className="btn btn-ghost" onClick={resetView}>
                    还原视图
                  </button>
                </div>
                {activeView === 'FULL' && activeGraph.layout.fold.folded && (
                  <div className="wg-toolbar-group">
                    {foldExpanded ? (
                      <button type="button" className="btn btn-ghost" onClick={collapseFold}>
                        恢复折叠（{activeGraph.layout.fold.hiddenNodeIds.length} 节点）
                      </button>
                    ) : (
                      <button type="button" className="btn btn-secondary" onClick={expandFold}>
                        展开全部（{activeGraph.layout.fold.hiddenNodeIds.length} 节点）
                      </button>
                    )}
                  </div>
                )}
                {activeView === 'PROPOSITION_ROUND' && (
                  <div className="wg-toolbar-group">
                    <span className="badge badge-warn">命题轮视图 · 非正式 · 不可导出</span>
                  </div>
                )}
              </div>
              <p className="wg-status" role="status" aria-live="polite">
                {statusMessage || '点击节点查看原句或关系。滚轮缩放，拖动空白处平移。'}
              </p>
              <div
                className={
                  activeView === 'PROPOSITION_ROUND' ? 'wg-canvas wg-canvas-round' : 'wg-canvas'
                }
                style={canvasStyle}
                ref={canvasRef}
              >
                <svg
                  ref={svgRef}
                  className="wg-svg"
                  width={viewport.width}
                  height={viewport.height}
                  role="img"
                  aria-label={
                    activeView === 'FULL'
                      ? `正式论证图示：${drawing.nodes.length} 个可见节点`
                      : `命题轮视图：${drawing.nodes.length} 个冻结命题节点`
                  }
                  data-graph-svg="true"
                  data-graph-view={activeView}
                  data-view-scale={view.scale.toFixed(3)}
                  data-view-tx={view.tx.toFixed(1)}
                  data-view-ty={view.ty.toFixed(1)}
                  onPointerDown={handleSvgPointerDown}
                  onPointerMove={handleSvgPointerMove}
                  onPointerUp={finishPointer}
                  onPointerCancel={finishPointer}
                >
                  <g
                    transform={`translate(${view.tx} ${view.ty}) scale(${view.scale})`}
                    fontFamily={SVG_FONT}
                    fontSize={16}
                  >
                    <g data-layer="edges">
                      {drawing.routes.map((route, routeIndex) => {
                        const { edge, points, head } = route
                        const color = CATEGORY_COLORS[edge.style.category]
                        const isCycleEdge =
                          cycleLinkIds.has(edge.id) ||
                          edge.relationIds.some((id) => cycleNodeIds.has(id))
                        return (
                          <g
                            key={`${edge.id}-${routeIndex}`}
                            data-edge={edge.id}
                            data-lit={adjacent.edges.has(edge.id)}
                            data-muted={adjacent.edges.size > 0 && !isCycleEdge && !adjacent.edges.has(edge.id)}
                            data-route-index={routeIndex}
                            data-origin={edge.originEdgeIds.join(' ')}
                            data-relation={edge.relationIds.join(' ')}
                            data-cycle={isCycleEdge ? 'true' : undefined}
                            stroke={color}
                            fill={color}
                            strokeWidth={isCycleEdge ? 3 : 2}
                            opacity={edge.style.translucent ? 0.55 : 1}
                          >
                            <title>{edge.expression}</title>
                            {isCycleEdge && points.length > 1 && (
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
                                strokeDasharray={edge.style.dashed ? '6 4' : undefined}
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
                      {drawing.nodes.map((node) => {
                        const color = CATEGORY_COLORS[node.style.category]
                        const cx = node.x + node.width / 2
                        const cy = node.y + node.height / 2
                        const isSelected = selectedId === node.id
                        const isCollapsed = collapsedRoots.has(node.id)
                        const isCycleNode =
                          cycleNodeIds.has(node.id) ||
                          node.originNodeIds.some((id) => cycleNodeIds.has(id))
                        const badge = drawing.collapseBadges.find(
                          (item) => item.nodeId === node.id,
                        )
                        return (
                          <g
                            key={node.id}
                            data-node={node.id} data-muted={adjacent.edges.size > 0 && !adjacent.nodes.has(node.id) && !cycleNodeIds.has(node.id)}
                            data-origin={node.originNodeIds.join(' ')}
                            data-kind={node.kind}
                            data-category={node.style.category}
                            data-selected={isSelected ? 'true' : 'false'}
                            data-collapsed={isCollapsed ? 'true' : 'false'}
                            data-cycle={isCycleNode ? 'true' : undefined}
                            role="button"
                            tabIndex={0}
                            aria-pressed={isSelected}
                            aria-label={graphNodeAriaLabel(node, inputNodeMap)}
                            fill={color}
                            opacity={node.style.translucent ? 0.55 : 1}
                            onPointerDown={(event) => handleNodePointerDown(event, node.id)}
                            onKeyDown={(event) => onNodeKeyDown(event, node.id)}
                            style={{
                              cursor: node.kind === 'RELATION' ? 'grab' : 'pointer',
                              outline: 'none',
                            }}
                          >
                            <title>
                              {node.kind === 'RELATION'
                                ? node.expression ?? node.label
                                : `${node.label}${node.typeCode ? ` · ${typeLabel(node.typeCode)}` : ''}`}
                            </title>
                            {isCycleNode &&
                              (node.style.shape === 'CIRCLE' ? (
                                <circle
                                  cx={cx}
                                  cy={cy}
                                  r={node.width / 2 + 8}
                                  fill="none"
                                  stroke={CYCLE_COLOR}
                                  strokeWidth={3}
                                  pointerEvents="none"
                                />
                              ) : (
                                <rect
                                  x={node.x - 7}
                                  y={node.y - 7}
                                  width={node.width + 14}
                                  height={node.height + 14}
                                  rx={7}
                                  fill="none"
                                  stroke={CYCLE_COLOR}
                                  strokeWidth={3}
                                  pointerEvents="none"
                                />
                              ))}
                            {isSelected &&
                              (node.style.shape === 'CIRCLE' ? (
                                <circle
                                  cx={cx}
                                  cy={cy}
                                  r={node.width / 2 + 6}
                                  fill="none"
                                  stroke="#1f4e79"
                                  strokeWidth={2}
                                  strokeDasharray="5 3"
                                  pointerEvents="none"
                                />
                              ) : (
                                <rect
                                  x={node.x - 5}
                                  y={node.y - 5}
                                  width={node.width + 10}
                                  height={node.height + 10}
                                  rx={6}
                                  fill="none"
                                  stroke="#1f4e79"
                                  strokeWidth={2}
                                  strokeDasharray="5 3"
                                  pointerEvents="none"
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
                                {(node.style.category === 'MATCH' ||
                                  node.style.category === 'COMBINATION') && (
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
                                  width={node.width}
                                  height={node.height}
                                  fill={
                                    node.style.category === 'NON_PROPOSITION'
                                      ? '#f3f4f6'
                                      : '#ffffff'
                                  }
                                  stroke={
                                    node.style.category === 'NON_PROPOSITION'
                                      ? '#abb4c0'
                                      : color
                                  }
                                  strokeDasharray={node.style.dashed ? '6 4' : undefined}
                                />
                                <text
                                  x={cx}
                                  y={cy + 5}
                                  textAnchor="middle"
                                  fill={color}
                                  style={{ userSelect: 'none' }}
                                >
                                  {node.label}
                                </text>
                              </>
                            )}
                            {isCollapsed && badge && (
                              <g
                                data-collapse-badge={node.id}
                                role="button"
                                tabIndex={0}
                                aria-label={`展开 ${node.label} 的折叠子结构（${badge.hiddenCount} 个节点）`}
                                onPointerDown={(event) => event.stopPropagation()}
                                onClick={(event) => {
                                  event.stopPropagation()
                                  toggleCollapse(node.id)
                                }}
                                onKeyDown={(event) => {
                                  if (event.key === 'Enter' || event.key === ' ') {
                                    event.preventDefault()
                                    event.stopPropagation()
                                    toggleCollapse(node.id)
                                  }
                                }}
                                style={{ cursor: 'pointer' }}
                              >
                                <rect
                                  x={badge.x - 22}
                                  y={badge.y - 11}
                                  width={44}
                                  height={22}
                                  rx={11}
                                  fill="#1f4e79"
                                />
                                <text
                                  x={badge.x}
                                  y={badge.y + 5}
                                  textAnchor="middle"
                                  fill="#ffffff"
                                  fontSize={12}
                                >
                                  +{badge.hiddenCount}
                                </text>
                              </g>
                            )}
                          </g>
                        )
                      })}
                    </g>
                    <g data-layer="fold-hints">
                      {drawing.foldHints.map((hint) => (
                        <g
                          key={`fold-${hint.anchorNodeId}`}
                          data-fold-hint={hint.anchorNodeId}
                          role="button"
                          tabIndex={0}
                          aria-label={hint.text}
                          onPointerDown={(event) => event.stopPropagation()}
                          onClick={(event) => {
                            event.stopPropagation()
                            expandFold()
                          }}
                          onKeyDown={(event) => {
                            if (event.key === 'Enter' || event.key === ' ') {
                              event.preventDefault()
                              event.stopPropagation()
                              expandFold()
                            }
                          }}
                          style={{ cursor: 'pointer' }}
                        >
                          <rect
                            x={hint.x}
                            y={hint.y}
                            width={hint.width}
                            height={hint.height}
                            rx={12}
                            fill="#e8f0f8"
                            stroke="#1f4e79"
                            strokeWidth={1.5}
                          />
                          <text
                            x={hint.x + 10}
                            y={hint.y + 16}
                            fill="#1f4e79"
                            fontSize={12}
                          >
                            {hint.text}
                          </text>
                        </g>
                      ))}
                    </g>
                    {drawing.captions.length > 0 && (
                      <g data-layer="legend">
                        <line
                          stroke="#dce2eb"
                          x1={drawing.divider}
                          x2={drawing.divider}
                          y1={drawing.top}
                          y2={drawing.height - 24}
                        />
                        {drawing.captions.map((caption: DrawCaption, index: number) => (
                          <g
                            key={`caption-${index}`}
                            fill={CATEGORY_COLORS[caption.category]}
                            opacity={activeGraph.layout.preview ? 0.55 : 1}
                          >
                            <text x={caption.x} y={caption.y} data-caption={caption.kind}>
                              {caption.text}
                            </text>
                          </g>
                        ))}
                      </g>
                    )}
                  </g>
                </svg>
              </div>
              <details className="hint wg-source" data-graph-source="true"><summary>图示说明与技术详情</summary>
                <p className="hint wg-readonly" data-readonly-notice="true">
                  图示为只读视图，修改请进入裁定流程。拖动节点、折叠与缩放仅调整本机视图，不改变定稿内容。
                </p>
                {activeView === 'FULL' ? (
                  <>
                    数据来源：GET /api/v1/annotation/works/{workId}/graph?rev=formal · 布局算法 v
                    {activeGraph.layout.algorithmVersion}（node{' '}
                    {activeGraph.layout.nodes.length} / edge {activeGraph.layout.edges.length}）·
                    本页只发起只读 GET 请求。
                  </>
                ) : (
                  <>
                    数据来源：GET /api/v1/annotation/works/{workId}/frozen-propositions?rev=
                    {activeGraph.renderInput.meta.pRev} + GET /api/v1/annotation/works/{workId}
                    /reasoning-context · 命题轮布局 v{activeGraph.layout.algorithmVersion}（node{' '}
                    {activeGraph.layout.nodes.length} / edge 0 · 不显示关系）· 非正式、不可导出 ·
                    本页只发起只读 GET 请求。
                  </>
                )}
              </details>
            </section>

            <aside className="wg-sidebar" aria-label="图示侧栏">
              <section className="panel wg-locator-panel">
                <h2>查找节点</h2>
                <label className="wg-field">

                  <select
                    aria-label="节点定位"
                    data-node-locator="true"
                    value={selectedId ?? ''}
                    onChange={(event) => {
                      const value = event.target.value
                      if (value) locateNode(value)
                    }}
                  >
                    <option value="">选择要素或关系…</option>
                    {locator.map((option: LocatorOption) => (
                      <option key={option.id} value={option.id}>
                        {option.label} · {option.detail}
                      </option>
                    ))}
                  </select>
                </label>
                <div key={selectedId} className="wg-detail-panel" data-node-detail-panel="true" aria-live="polite">
                {selectedDetail ? (
                  <div data-node-detail={selectedDetail.node.id}>
                    <div className="badge-row">
                      <strong>{selectedDetail.node.label}</strong>
                      <span className="pp-tag" data-element={selectedDetail.node.typeCode ? elementGroup(selectedDetail.node.typeCode) : undefined}>
                        {selectedDetail.typeText}
                      </span>
                      {selectedDetail.merged && (
                        <span className="badge badge-warn">视觉合并</span>
                      )}
                    </div>

                    <dl className="wg-detail-grid">
                      {selectedDetail.node.symbol && (
                        <div>
                          <dt>关系符号</dt>
                          <dd>{selectedDetail.node.symbol}</dd>
                        </div>
                      )}
                      {selectedDetail.node.expression && selectedDetail.node.expression !== selectedDetail.node.label && (
                        <div>
                          <dt>关系表达式</dt>
                          <dd>
                            <code>{selectedDetail.node.expression}</code>
                          </dd>
                        </div>
                      )}
                    </dl>
                    {selectedQuotes.map(selectedQuote => (
                      <div key={selectedQuote.elementId}
                        className="wg-quote"
                        data-quote-panel="true"
                        data-quote-element={selectedQuote.elementId}
                        data-quote-verified={selectedQuote.verified ? 'true' : 'false'}
                      >
                        {selectedDetail.node.kind === 'RELATION' && <button type="button" className="wg-jump"
                          onClick={() => locateBusinessNode(selectedQuote.elementId)}>
                          {selectedDetail.operands.filter(operand => operand.from === selectedQuote.elementId)
                            .map(operand => operandLabel(operand.role).split(' · ').at(-1)).join('、')} ·{' '}
                          {inputNodeMap.get(selectedQuote.elementId)?.label || '查看原句'} →
                        </button>}
                        {selectedQuote.verified && selectedQuote.quote !== null ? (
                          <>
                            <blockquote className="wg-quote-text">
                              {selectedQuote.quote}
                            </blockquote>
                          </>
                        ) : (
                          <p className="notice notice-warn">
                            引文不可用：{selectedQuote.reason ?? '校验未通过'}
                            ；不显示未通过校验的引文内容。
                          </p>
                        )}
                      </div>
                    ))}
                    {!selectedQuotes.length &&
                      roundState.status === 'ready' &&
                      roundState.quoteIssue &&
                      selectedDetail.node.kind !== 'RELATION' && (
                        <div className="wg-quote" data-quote-panel="true">
                          <h4>原文引文</h4>
                          <p className="notice notice-warn">{roundState.quoteIssue}</p>
                        </div>
                      )}
                    {selectedDetail.inputNodes.some(
                      (item) =>
                        item.kind === 'RELATION' &&
                        item.expression &&
                        item.expression !== selectedDetail.node.expression,
                    ) && (
                      <div className="wg-merged-list">
                        <h4>合并关系回查（originNodeIds）</h4>
                        <ul>
                          {selectedDetail.inputNodes.map((item) =>
                            item.kind === 'RELATION' ? (
                              <li key={item.id}>
                                <code>{item.id}</code> · {relationTypeLabel(item.relationKind)} ·{' '}
                                <code>{item.expression ?? item.label}</code>
                              </li>
                            ) : null,
                          )}
                        </ul>
                      </div>
                    )}
                    {otherOperands.length > 0 && (
                      <div className="wg-operand-list">
                        <h4>关联节点</h4>
                        <ul>
                          {otherOperands.map((operand) => (
                            <li key={`${operand.role}-${operand.ordinal}-${operand.from}`}>
                              {operandLabel(operand.role).split(' · ').at(-1)} · <button type="button" className="wg-jump"
                                onClick={() => locateBusinessNode(operand.from)}>{operand.label} →</button>
                            </li>
                          ))}
                        </ul>
                      </div>
                    )}
                    {selectedDetail.node.kind === 'NON_PROPOSITION' && (
                      <p className="hint">
                        非命题要素仅呈现（浅灰虚线），不参与任何关系连线。
                      </p>
                    )}
                    {activeView === 'FULL' &&
                      selectedDetail.node.kind === 'RELATION' &&
                      (selectedCollapseCount > 0 || collapsedRoots.has(selectedDetail.node.id)) && (
                        <button
                          type="button"
                          className="btn btn-secondary"
                          onClick={() => toggleCollapse(selectedDetail.node.id)}
                        >
                          {collapsedRoots.has(selectedDetail.node.id)
                            ? '展开子结构'
                            : `折叠子结构（${selectedCollapseCount} 节点）`}
                        </button>
                      )}
                    <details>
                      <summary>节点技术详情</summary>
                      {selectedQuotes.filter(q => q.verified).map(q =>
                        <p key={q.elementId}>原文 [{q.start16}, {q.end16}) · UTF-16 · 引文校验通过</p>)}
                      <dl className="wg-detail-grid">
                        <div>
                          <dt>稳定 ID</dt>
                          <dd>
                            <code>{selectedDetail.node.id}</code>
                          </dd>
                        </div>
                        <div>
                          <dt>回查 ID（originNodeIds）</dt>
                          <dd>
                            <code>
                              {(selectedDetail.node.originNodeIds.length > 0
                                ? selectedDetail.node.originNodeIds
                                : [selectedDetail.node.id]
                              ).join(' , ')}
                            </code>
                          </dd>
                        </div>
                        <div>
                          <dt>层号</dt>
                          <dd>{selectedDetail.node.layer}</dd>
                        </div>
                        <div>
                          <dt>布局坐标 / 尺寸</dt>
                          <dd>
                            ({formatNumber(selectedDetail.node.x)},{' '}
                            {formatNumber(selectedDetail.node.y)}) ·{' '}
                            {formatNumber(selectedDetail.node.width)}×
                            {formatNumber(selectedDetail.node.height)}
                          </dd>
                        </div>
                      </dl>
                      <div className="wg-missing" data-missing-fields="true">
                        <strong>当前未提供的信息</strong>
                        <ul>
                          {missingDetailFields.map((field) => (
                            <li key={field}>{field}</li>
                          ))}
                        </ul>
                      </div>
                    </details>
                  </div>
                ) : null}
                </div>
              </section>

              {activeView === 'FULL' ? (
                <>
                  <section className="panel wg-types-panel">
                    <h2>原句与要素 <small>{elementNodes.length}</small></h2>
                    {elementNodes.length === 0 ? (
                      <p className="muted">响应中没有命题或非命题要素。</p>
                    ) : (
                      <ul className="wg-type-list">
                        {elementNodes.map((node) => (
                          <li key={node.id}>
                            <button
                              type="button"
                              className="wg-type-item"
                              data-type-node={node.id}
                              aria-pressed={selectedDetail?.inputNodes.some(item => item.id === node.id) ?? false}
                              title={roundQuotes?.get(node.id)?.verified ? roundQuotes.get(node.id)?.quote ?? undefined : undefined}
                              onClick={() => locateBusinessNode(node.id)}
                            >
                              <strong>{node.label || node.id}</strong>
                              <span className="pp-tag" data-element={elementGroup(node.typeCode ?? '')}>
                                {typeLabel(node.typeCode)}
                              </span>
                              {roundQuotes?.get(node.id)?.verified && <span className="wg-row-text">{roundQuotes.get(node.id)?.quote}</span>}
                            </button>
                          </li>
                        ))}
                      </ul>
                    )}
                  </section>

                  <section className="panel wg-legend-panel">
                    <h2>关系定位 <small>{drawing.legend.length}</small></h2>
                    {drawing.legend.length === 0 ? (
                      <p className="muted">当前可见关系为空（无关系连线或关系已被折叠）。</p>
                    ) : (
                      <dl className="wg-legend-list">
                        {drawing.legend.map((group) => (
                          <div key={group.relationNodeId} className="wg-legend-item">
                            <dt>
                              <span
                                className="wg-legend-dot"
                                style={{ background: CATEGORY_COLORS[group.category] }}
                              />
                              [{group.index}] {group.name}
                            </dt>
                            <dd>
                              {group.expressions.map((expression) => (
                                <button className="wg-jump" type="button" key={expression.edgeId}
                                  onClick={() => locateNode(group.relationNodeId)}>{expression.text} →</button>
                              ))}
                            </dd>
                          </div>
                        ))}
                      </dl>
                    )}
                  </section>
                </>
              ) : (
                <PropositionDistributionPanel data={activeGraph} />
              )}
            </aside>
          </div>
        </>
      )}
    </div>
  )
}

function VersionPanel({
  data,
  mode = 'FULL',
  frozen,
}: {
  data: GraphResponse
  mode?: GraphView
  frozen?: FrozenPropositions
}) {
  const { meta } = data.renderInput
  const layout = data.layout
  const isRound = mode === 'PROPOSITION_ROUND'
  const propositionCount = data.renderInput.nodes.filter(
    (node) => node.kind === 'PROPOSITION',
  ).length
  const frozenNonPropositionCount = frozen
    ? frozen.elements.filter((element) => !PROPOSITION_TYPE_SET.has(element.typeCode)).length
    : 0
  const nonPropositionCount = isRound
    ? frozenNonPropositionCount
    : data.renderInput.nodes.filter((node) => node.kind === 'NON_PROPOSITION').length
  const relationCount = data.renderInput.nodes.filter((node) => node.kind === 'RELATION').length
  return (
    <section
      className="panel wg-meta"
      aria-label="版本与来源信息"
      data-version-panel="true"
      data-version-mode={mode}
    >
      <div className="badge-row">
        {isRound ? (
          <span className="badge badge-warn">命题轮视图 · 非正式</span>
        ) : meta.preview ? (
          <span className="badge badge-warn">预览（半透明，非正式）</span>
        ) : (
          <span className="badge badge-ok">正式图示</span>
        )}
        <span>命题 {propositionCount}</span>
        {!isRound && <><span>非命题 {nonPropositionCount}</span><span>关系 {relationCount}</span></>}
        <span>指南 {meta.gRev.replace(/^gRev-/, '')}</span>
        <span className="badge badge-locked">图示只读</span>
      </div>
      <details className="wg-provenance">
        <summary>版本与来源</summary>
        <span className="badge badge-muted">布局算法 v{layout.algorithmVersion}</span>
        <dl className="meta-grid">
        <div>
          <dt>案号</dt>
          <dd>{meta.caseNo || '—'}</dd>
        </div>
        <div>
          <dt>指南版本（gRev）</dt>
          <dd data-version-grev="true">
            <code>{meta.gRev}</code>
          </dd>
        </div>
        <div>
          <dt>命题轮版本（pRev）</dt>
          <dd data-version-prev="true">
            <code>{meta.pRev}</code>
          </dd>
        </div>
        <div>
          <dt>关系轮版本（rRev）</dt>
          <dd data-version-rrev="true">
            <code>{meta.rRev ?? '—'}</code>
          </dd>
        </div>
        <div>
          <dt>文书版本（dRev）</dt>
          <dd>
            <code>{meta.dRev}</code>
          </dd>
        </div>
        <div>
          <dt>定稿快照（finalId）</dt>
          <dd>
            <code>{meta.finalId ?? '—'}</code>
          </dd>
        </div>
        <div>
          <dt>生成时间（UTC）</dt>
          <dd>
            <code>{meta.generatedAt}</code>
          </dd>
        </div>
        {isRound && frozen && (
          <div>
            <dt>冻结时间（frozenAt）</dt>
            <dd>
              <code>{frozen.frozenAt}</code>
            </dd>
          </div>
        )}
        <div>
          <dt>节点 / 关系</dt>
          <dd>
            {isRound ? (
              <>
                命题 {propositionCount} · 非命题 {nonPropositionCount}（命题轮视图不显示）· 关系 0
                （命题轮视图不显示关系）
              </>
            ) : (
              <>
                命题 {propositionCount} · 非命题 {nonPropositionCount} · 关系 {relationCount}
                （绘图边 {layout.edges.length}）
              </>
            )}
          </dd>
        </div>
        </dl>
      </details>
      {isRound ? (
        <p className="notice notice-warn" data-round-nonformal-notice="true">
          此视图仅展示已冻结的命题与类型分布。请切回完整视图查看关系并导出。
        </p>
      ) : (
        meta.preview && (
          <p className="notice notice-warn">
            当前仅供预览，定稿后可按权限导出。
          </p>
        )
      )}
    </section>
  )
}

export type { Drawing }
