/**
 * PORT-40 正式图示只读页面模型（frontend/src/features/relation-render/graph/）。
 *
 * 数据来源：GET /api/v1/annotation/works/{workId}/graph?rev=formal
 * 响应 `{ renderInput, layout }` 由平台 GraphBridge + ArgumentGraphLayout（FULL 布局）给出。
 * 本模块只消费服务端已有布局坐标与绘图边，不重新分层/排序；几何路径按后端 GraphDrawing
 * 的同一规则（边界接线、少折点正交线、同一关系合框、隐藏传播）换算，仅用于只读 SVG 显示。
 * 视图操作（缩放/平移/拖动/折叠）只改视图、不调用写接口、不写业务数据；按 SRS SR-F8-03/
 * SR-F8-05 与 layout-rules viewport，仅将视图状态按用户本地保存（localStorage，结构版本变化即失效）。
 */

export type NodeKind = 'PROPOSITION' | 'NON_PROPOSITION' | 'RELATION'
export type RelationKind = 'S' | 'A' | 'J' | 'M' | 'I'
export type StyleCategory =
  | 'PROPOSITION'
  | 'NON_PROPOSITION'
  | 'SUPPORT'
  | 'OBJECTION'
  | 'COMBINATION'
  | 'MATCH'
  | 'IDENTITY'
export type NodeShape = 'RECTANGLE' | 'CIRCLE' | 'IDENTITY_BOX'
export type OperandRole = 'SOURCE' | 'TARGET' | 'MEMBER'

export type GraphWarning = { code: string; message: string }

export type RenderInputMeta = {
  workId: string
  caseNo: string
  pRev: string
  rRev: string | null
  finalId: string | null
  gRev: string
  dRev: string
  exportReady: boolean
  preview: boolean
  generatedAt: string
}

export type RenderInputNode = {
  id: string
  kind: NodeKind
  label: string
  typeCode: string | null
  displayNo: number | null
  relationKind: RelationKind | null
  symbol: string | null
  expression: string | null
  collapsed?: boolean
}

export type RenderInputEdge = {
  id: string
  from: string
  to: string
  role: OperandRole
  ordinal: number
}

export type RenderInput = {
  schemaVersion: string
  meta: RenderInputMeta
  view: string
  nodes: RenderInputNode[]
  edges: RenderInputEdge[]
  cycle: string[] | null
  warnings: GraphWarning[]
}

export type LayoutNodeStyle = {
  category: StyleCategory
  shape: NodeShape
  dashed: boolean
  translucent: boolean
}

export type LayoutEdgeStyle = {
  category: StyleCategory
  dashed: boolean
  translucent: boolean
}

export type LayoutNode = {
  id: string
  kind: NodeKind
  label: string
  typeCode: string | null
  symbol: string | null
  expression: string | null
  layer: number
  x: number
  y: number
  width: number
  height: number
  visible: boolean
  style: LayoutNodeStyle
  originNodeIds: string[]
}

export type LayoutEdge = {
  id: string
  from: string
  to: string
  relationNodeId: string
  originEdgeIds: string[]
  relationIds: string[]
  arrow: boolean
  style: LayoutEdgeStyle
  expression: string
  symbol: string | null
}

export type FoldHint = {
  anchorNodeId: string
  hiddenNodeIds: string[]
  label: string
}

export type FoldState = {
  folded: boolean
  hiddenNodeIds: string[]
  hints: FoldHint[]
}

export type LayoutCycle = { nodeIds: string[]; linkIds: string[] }

export type LayoutResult = {
  algorithmVersion: string
  canvasWidth: number
  canvasHeight: number
  rootId: string | null
  nodes: LayoutNode[]
  edges: LayoutEdge[]
  cycle: LayoutCycle | null
  fold: FoldState
  warnings: GraphWarning[]
  preview: boolean
  exportReady: boolean
}

export type GraphResponse = {
  renderInput: RenderInput
  layout: LayoutResult
}

export type GraphView = 'FULL' | 'COMPARISON' | 'PROPOSITION_ROUND'

export const GRAPH_VIEW_OPTIONS: readonly { key: GraphView; label: string; hint: string }[] = [
  { key: 'FULL', label: '完整视图', hint: '默认 · 正式定稿后的完整论证结构' },
  { key: 'COMPARISON', label: '标注对照', hint: '多标注员并排 · 红色虚线差异（非正式）' },
  { key: 'PROPOSITION_ROUND', label: '命题轮视图', hint: '只显示冻结命题与类型分布，不显示关系（非正式）' },
]

export function parseGraphView(value: string | null | undefined): GraphView {
  return value === 'COMPARISON' || value === 'PROPOSITION_ROUND' ? value : 'FULL'
}

export const NON_PROPOSITION_TYPES = ['IS', 'AS', 'SS', 'JG', 'JD', 'Non-O'] as const
export const PROPOSITION_TYPES = [
  'SF',
  'GF',
  'SM',
  'SM-C',
  'GM-L',
  'GM-I',
  'GM-U',
  'GM-M',
  'GM-O',
] as const

export const RELATION_DIFF_CODES = [
  'RELATION_TYPE_MISMATCH',
  'DIRECTION_OR_TARGET_MISMATCH',
  'RELATION_MISSING_OR_EXTRA',
] as const
export type RelationDiffCode = (typeof RELATION_DIFF_CODES)[number]

// 与 contracts/proposition/difference-rules.json relationDiff.classes 的 code / nameZh 一一对应。
export const RELATION_DIFF_LABELS: Record<RelationDiffCode, string> = {
  RELATION_TYPE_MISMATCH: '关系类型不一致',
  DIRECTION_OR_TARGET_MISMATCH: '关系指向或方向不一致',
  RELATION_MISSING_OR_EXTRA: '关系缺失或多余',
}

export const CATEGORY_COLORS: Record<StyleCategory, string> = {
  SUPPORT: '#176749',
  OBJECTION: '#b33435',
  MATCH: '#175faf',
  COMBINATION: '#7544a2',
  IDENTITY: '#915309',
  NON_PROPOSITION: '#606b78',
  PROPOSITION: '#23354b',
}

export const RELATION_NAMES: Record<RelationKind, string> = {
  S: '支持',
  A: '反对',
  J: '组合',
  M: '匹配',
  I: '同一',
}

// 与 contracts/input/label-dictionary.json 的 code / nameZh 一一对应（只读引用，不新增编码）。
export const TYPE_NAMES: Record<string, string> = {
  IS: '争议焦点',
  AS: '态度声明',
  SS: '总结性陈述',
  JG: '判决依据',
  JD: '判决结果',
  'Non-O': '其它非论证成分',
  SF: '个别事实判断',
  GF: '一般事实判断',
  SM: '个别规范判断',
  'SM-C': '合同及合同解释',
  'GM-L': '法律条文',
  'GM-I': '法律解释',
  'GM-U': '习惯与行业惯例',
  'GM-M': '道德与价值观念',
  'GM-O': '其他规范判断',
}

export const MISSING_DETAIL_FIELDS = [
  '原文引文与 UTF-16 坐标区间（GET graph 响应未包含）',
  '命题全文（GET graph 响应未包含）',
  '裁定记录 / 操作留痕（需历史或裁定接口，GET graph 响应未包含）',
] as const

export class GraphResponseError extends Error {
  readonly missing: string[]

  constructor(message: string, missing: string[] = []) {
    super(message)
    this.name = 'GraphResponseError'
    this.missing = missing
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function isString(value: unknown): value is string {
  return typeof value === 'string'
}

function isStringOrNull(value: unknown): value is string | null {
  return value === null || typeof value === 'string'
}

function isNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value)
}

function isBoolean(value: unknown): value is boolean {
  return typeof value === 'boolean'
}

function isArray(value: unknown): value is unknown[] {
  return Array.isArray(value)
}

function isNodeKind(value: unknown): value is NodeKind {
  return value === 'PROPOSITION' || value === 'NON_PROPOSITION' || value === 'RELATION'
}

function isNodeShape(value: unknown): value is NodeShape {
  return value === 'RECTANGLE' || value === 'CIRCLE' || value === 'IDENTITY_BOX'
}

function isStyleCategory(value: unknown): value is StyleCategory {
  return typeof value === 'string' && value in CATEGORY_COLORS
}

function isRole(value: unknown): value is OperandRole {
  return value === 'SOURCE' || value === 'TARGET' || value === 'MEMBER'
}

function isStringArray(value: unknown): value is string[] {
  return Array.isArray(value) && value.every(isString)
}

function readWarnings(value: unknown): GraphWarning[] {
  if (!Array.isArray(value)) return []
  return value
    .filter(isRecord)
    .map((item) => ({
      code: typeof item.code === 'string' ? item.code : '',
      message: typeof item.message === 'string' ? item.message : '',
    }))
}

function collectGraphMissing(
  input: Record<string, unknown>,
  layout: Record<string, unknown>,
): string[] {
  const missing: string[] = []
  if (!isString(input.schemaVersion)) missing.push('renderInput.schemaVersion')
  if (!isString(input.view)) missing.push('renderInput.view')
  if (!isArray(input.nodes)) missing.push('renderInput.nodes')
  if (!isArray(input.edges)) missing.push('renderInput.edges')
  if (!isRecord(input.meta)) {
    missing.push('renderInput.meta')
  } else {
    const meta = input.meta
    for (const key of ['workId', 'caseNo', 'pRev', 'gRev', 'dRev', 'generatedAt']) {
      if (!isString(meta[key])) missing.push(`renderInput.meta.${key}`)
    }
    for (const key of ['rRev', 'finalId']) {
      if (!isStringOrNull(meta[key])) missing.push(`renderInput.meta.${key}`)
    }
    for (const key of ['exportReady', 'preview']) {
      if (!isBoolean(meta[key])) missing.push(`renderInput.meta.${key}`)
    }
  }
  if (!isString(layout.algorithmVersion)) missing.push('layout.algorithmVersion')
  if (!isArray(layout.nodes)) missing.push('layout.nodes')
  if (!isArray(layout.edges)) missing.push('layout.edges')
  if (!isRecord(layout.fold)) {
    missing.push('layout.fold')
  } else if (!isArray(layout.fold.hiddenNodeIds)) {
    missing.push('layout.fold.hiddenNodeIds')
  }
  if (!isBoolean(layout.preview)) missing.push('layout.preview')
  if (!isBoolean(layout.exportReady)) missing.push('layout.exportReady')
  return missing
}

function parseRenderInput(input: Record<string, unknown>): RenderInput {
  const meta = input.meta as Record<string, unknown>
  const nodes: RenderInputNode[] = []
  ;(input.nodes as unknown[]).forEach((item, index) => {
    if (!isRecord(item) || !isString(item.id) || !isNodeKind(item.kind) || !isString(item.label)) {
      throw new GraphResponseError(`图示响应缺少字段：renderInput.nodes[${index}] 的 id/kind/label`)
    }
    nodes.push({
      id: item.id,
      kind: item.kind,
      label: item.label,
      typeCode: isStringOrNull(item.typeCode) ? item.typeCode : null,
      displayNo: typeof item.displayNo === 'number' ? item.displayNo : null,
      relationKind: isString(item.relationKind)
        ? (item.relationKind as RelationKind)
        : null,
      symbol: isStringOrNull(item.symbol) ? item.symbol : null,
      expression: isStringOrNull(item.expression) ? item.expression : null,
      collapsed: item.collapsed === true,
    })
  })

  const edges: RenderInputEdge[] = []
  ;(input.edges as unknown[]).forEach((item, index) => {
    if (
      !isRecord(item) ||
      !isString(item.id) ||
      !isString(item.from) ||
      !isString(item.to) ||
      !isRole(item.role) ||
      !isNumber(item.ordinal)
    ) {
      throw new GraphResponseError(
        `图示响应缺少字段：renderInput.edges[${index}] 的 id/from/to/role/ordinal`,
      )
    }
    edges.push({
      id: item.id,
      from: item.from,
      to: item.to,
      role: item.role,
      ordinal: item.ordinal,
    })
  })

  return {
    schemaVersion: input.schemaVersion as string,
    meta: {
      workId: meta.workId as string,
      caseNo: meta.caseNo as string,
      pRev: meta.pRev as string,
      rRev: meta.rRev as string | null,
      finalId: meta.finalId as string | null,
      gRev: meta.gRev as string,
      dRev: meta.dRev as string,
      exportReady: meta.exportReady as boolean,
      preview: meta.preview as boolean,
      generatedAt: meta.generatedAt as string,
    },
    view: input.view as string,
    nodes,
    edges,
    cycle: isStringArray(input.cycle) ? input.cycle : null,
    warnings: readWarnings(input.warnings),
  }
}

function parseLayout(layout: Record<string, unknown>): LayoutResult {
  const layoutNodes: LayoutNode[] = []
  ;(layout.nodes as unknown[]).forEach((item, index) => {
    if (
      !isRecord(item) ||
      !isString(item.id) ||
      !isNodeKind(item.kind) ||
      !isString(item.label) ||
      !isNumber(item.layer) ||
      !isNumber(item.x) ||
      !isNumber(item.y) ||
      !isNumber(item.width) ||
      !isNumber(item.height) ||
      !isBoolean(item.visible) ||
      !isRecord(item.style) ||
      !isStyleCategory(item.style.category) ||
      !isNodeShape(item.style.shape) ||
      !isStringArray(item.originNodeIds)
    ) {
      throw new GraphResponseError(
        `图示响应缺少字段：layout.nodes[${index}] 的坐标/尺寸/样式/originNodeIds`,
      )
    }
    layoutNodes.push({
      id: item.id,
      kind: item.kind,
      label: item.label,
      typeCode: isStringOrNull(item.typeCode) ? item.typeCode : null,
      symbol: isStringOrNull(item.symbol) ? item.symbol : null,
      expression: isStringOrNull(item.expression) ? item.expression : null,
      layer: item.layer,
      x: item.x,
      y: item.y,
      width: item.width,
      height: item.height,
      visible: item.visible,
      style: {
        category: item.style.category,
        shape: item.style.shape,
        dashed: item.style.dashed === true,
        translucent: item.style.translucent === true,
      },
      originNodeIds: item.originNodeIds,
    })
  })

  const layoutEdges: LayoutEdge[] = []
  ;(layout.edges as unknown[]).forEach((item, index) => {
    if (
      !isRecord(item) ||
      !isString(item.id) ||
      !isString(item.from) ||
      !isString(item.to) ||
      !isString(item.relationNodeId) ||
      !isBoolean(item.arrow) ||
      !isRecord(item.style) ||
      !isStyleCategory(item.style.category) ||
      !isStringArray(item.relationIds) ||
      !isString(item.expression)
    ) {
      throw new GraphResponseError(
        `图示响应缺少字段：layout.edges[${index}] 的 from/to/relationNodeId/arrow/style/expression`,
      )
    }
    layoutEdges.push({
      id: item.id,
      from: item.from,
      to: item.to,
      relationNodeId: item.relationNodeId,
      originEdgeIds: isStringArray(item.originEdgeIds) ? item.originEdgeIds : [],
      relationIds: item.relationIds,
      arrow: item.arrow,
      style: {
        category: item.style.category,
        dashed: item.style.dashed === true,
        translucent: item.style.translucent === true,
      },
      expression: item.expression,
      symbol: isStringOrNull(item.symbol) ? item.symbol : null,
    })
  })

  const foldRaw = layout.fold as Record<string, unknown>
  const fold: FoldState = {
    folded: foldRaw.folded === true,
    hiddenNodeIds: foldRaw.hiddenNodeIds as string[],
    hints: Array.isArray(foldRaw.hints)
      ? foldRaw.hints.filter(isRecord).map((hint) => ({
          anchorNodeId: isString(hint.anchorNodeId) ? hint.anchorNodeId : '',
          hiddenNodeIds: isStringArray(hint.hiddenNodeIds) ? hint.hiddenNodeIds : [],
          label: isString(hint.label) ? hint.label : '展开',
        }))
      : [],
  }

  let cycle: LayoutCycle | null = null
  if (isRecord(layout.cycle) && isStringArray(layout.cycle.nodeIds)) {
    cycle = {
      nodeIds: layout.cycle.nodeIds,
      linkIds: isStringArray(layout.cycle.linkIds) ? layout.cycle.linkIds : [],
    }
  }

  return {
    algorithmVersion: layout.algorithmVersion as string,
    canvasWidth: isNumber(layout.canvasWidth) ? layout.canvasWidth : 0,
    canvasHeight: isNumber(layout.canvasHeight) ? layout.canvasHeight : 0,
    rootId: isStringOrNull(layout.rootId) ? layout.rootId : null,
    nodes: layoutNodes,
    edges: layoutEdges,
    cycle,
    fold,
    warnings: readWarnings(layout.warnings),
    preview: layout.preview as boolean,
    exportReady: layout.exportReady as boolean,
  }
}

/**
 * 校验服务端响应结构；缺字段/类型不符时抛出 GraphResponseError，并把缺失字段逐项列出，
 * 页面据此显示错误且不渲染旧图。`expectedWorkId` 不一致时同样拒绝（切工作项旧回包不可用）。
 */
export function readGraphResponse(raw: unknown, expectedWorkId: string): GraphResponse {
  if (!isRecord(raw)) {
    throw new GraphResponseError('图示响应格式不符：应为 JSON 对象', ['renderInput', 'layout'])
  }
  const missing: string[] = []
  if (!isRecord(raw.renderInput)) missing.push('renderInput')
  if (!isRecord(raw.layout)) missing.push('layout')
  if (missing.length > 0) {
    throw new GraphResponseError(`图示响应缺少字段：${missing.join('、')}`, missing)
  }
  const input = raw.renderInput as Record<string, unknown>
  const layout = raw.layout as Record<string, unknown>
  const fieldMissing = collectGraphMissing(input, layout)
  if (fieldMissing.length > 0) {
    throw new GraphResponseError(`图示响应缺少字段：${fieldMissing.join('、')}`, fieldMissing)
  }

  const meta = input.meta as Record<string, unknown>
  if (meta.workId !== expectedWorkId) {
    throw new GraphResponseError(
      `图示响应的 workId（${String(meta.workId)}）与当前工作项（${expectedWorkId}）不一致`,
    )
  }
  if (input.view !== 'FULL') {
    throw new GraphResponseError(`仅支持 FULL 完整论证视图，实际 view=${String(input.view)}`)
  }

  return { renderInput: parseRenderInput(input), layout: parseLayout(layout) }
}

export function graphQueryPath(workId: string): string {
  return `annotation/works/${encodeURIComponent(workId)}/graph?rev=formal`
}

export const PROPOSITION_ROUND_VIEWPORT = { width: 1280, height: 720 } as const

export type FrozenPropositionElement = {
  elementId: string
  displayNo: number
  start16: number
  end16: number
  typeCode: string
  quoteHash: string
  flags: string[]
  sourceSubmissionIds: string[]
}

export type FrozenPropositions = {
  workId: string
  pRev: string
  status: 'ACTIVE'
  docId: string
  dRev: string
  gRev: string
  cRev: string
  frozenAt: string
  coordinateBasis: 'REASONING_LOCAL'
  elements: FrozenPropositionElement[]
}

export type FrozenExpectation = { workId: string; pRev: string; gRev: string; dRev: string }

export function frozenPropositionsQueryPath(workId: string, pRev: string): string {
  return `annotation/works/${encodeURIComponent(workId)}/frozen-propositions?rev=${encodeURIComponent(pRev)}`
}

function isNonNegativeInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
}

function isPositiveInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0
}

function isKnownTypeCode(value: unknown): value is string {
  return typeof value === 'string' && value in TYPE_NAMES
}

export function readFrozenPropositions(
  raw: unknown,
  expected: FrozenExpectation,
): FrozenPropositions {
  if (!isRecord(raw)) {
    throw new GraphResponseError('冻结命题响应格式不符：应为 JSON 对象', ['elements'])
  }
  const missing: string[] = []
  for (const key of ['workId', 'pRev', 'status', 'docId', 'dRev', 'gRev', 'cRev', 'frozenAt', 'coordinateBasis']) {
    if (!isString(raw[key])) missing.push(key)
  }
  if (!isArray(raw.elements)) missing.push('elements')
  if (missing.length > 0) {
    throw new GraphResponseError(`冻结命题响应缺少字段：${missing.join('、')}`, missing)
  }
  if (raw.workId !== expected.workId) {
    throw new GraphResponseError(
      `冻结命题响应的 workId（${String(raw.workId)}）与当前工作项（${expected.workId}）不一致`,
    )
  }
  if (raw.pRev !== expected.pRev || raw.gRev !== expected.gRev || raw.dRev !== expected.dRev) {
    throw new GraphResponseError(
      `冻结命题版本（pRev=${String(raw.pRev)}, gRev=${String(raw.gRev)}, dRev=${String(raw.dRev)}）与当前图示元信息不一致，不展示命题轮视图`,
    )
  }
  if (raw.status !== 'ACTIVE') {
    throw new GraphResponseError(`仅可读取 ACTIVE 冻结命题快照，实际 status=${String(raw.status)}`)
  }
  if (raw.coordinateBasis !== 'REASONING_LOCAL') {
    throw new GraphResponseError(
      `冻结命题坐标基准须为 REASONING_LOCAL，实际 ${String(raw.coordinateBasis)}`,
    )
  }
  const elements: FrozenPropositionElement[] = []
  const ids = new Set<string>()
  const numbers = new Set<number>()
  ;(raw.elements as unknown[]).forEach((item, index) => {
    if (
      !isRecord(item) ||
      !isString(item.elementId) ||
      item.elementId.trim() === '' ||
      !isPositiveInt(item.displayNo) ||
      !isNonNegativeInt(item.start16) ||
      !isNonNegativeInt(item.end16) ||
      item.start16 >= item.end16 ||
      !isKnownTypeCode(item.typeCode) ||
      !isString(item.quoteHash) ||
      item.quoteHash.trim() === '' ||
      !isStringArray(item.flags) ||
      !isStringArray(item.sourceSubmissionIds)
    ) {
      throw new GraphResponseError(
        `冻结命题响应缺少字段或取值不合法：elements[${index}] 的 elementId/displayNo/start16/end16/typeCode/quoteHash/flags/sourceSubmissionIds`,
      )
    }
    if (ids.has(item.elementId)) {
      throw new GraphResponseError(`冻结命题响应要素稳定 ID 重复：${item.elementId}`)
    }
    if (numbers.has(item.displayNo)) {
      throw new GraphResponseError(`冻结命题响应显示序号重复：${item.displayNo}`)
    }
    ids.add(item.elementId)
    numbers.add(item.displayNo)
    elements.push({
      elementId: item.elementId,
      displayNo: item.displayNo,
      start16: item.start16,
      end16: item.end16,
      typeCode: item.typeCode,
      quoteHash: item.quoteHash,
      flags: item.flags,
      sourceSubmissionIds: item.sourceSubmissionIds,
    })
  })
  return {
    workId: raw.workId as string,
    pRev: raw.pRev as string,
    status: 'ACTIVE',
    docId: raw.docId as string,
    dRev: raw.dRev as string,
    gRev: raw.gRev as string,
    cRev: raw.cRev as string,
    frozenAt: raw.frozenAt as string,
    coordinateBasis: 'REASONING_LOCAL',
    elements,
  }
}

export type ReasoningContext = {
  workId: string
  taskId: string
  docId: string
  dRev: string
  gRev: string
  cRev: string
  state: string
  archived: boolean
  coordinateBasis: 'REASONING_LOCAL'
  reasoningText: string
  cutUnits: { unitId: string; start16: number; end16: number }[]
  enabledLabelCodes: string[]
}

export type ReasoningExpectation = Pick<FrozenPropositions, 'workId' | 'docId' | 'dRev' | 'gRev' | 'cRev'>

export function reasoningContextQueryPath(workId: string): string {
  return `annotation/works/${encodeURIComponent(workId)}/reasoning-context`
}

export function readReasoningContext(
  raw: unknown,
  expected: ReasoningExpectation,
): ReasoningContext {
  if (!isRecord(raw)) {
    throw new GraphResponseError('理由上下文响应格式不符：应为 JSON 对象', ['reasoningText'])
  }
  const missing: string[] = []
  for (const key of ['workId', 'taskId', 'docId', 'dRev', 'gRev', 'cRev', 'state', 'coordinateBasis', 'reasoningText']) {
    if (!isString(raw[key])) missing.push(key)
  }
  if (!isBoolean(raw.archived)) missing.push('archived')
  if (!isArray(raw.cutUnits)) missing.push('cutUnits')
  if (!isStringArray(raw.enabledLabelCodes)) missing.push('enabledLabelCodes')
  if (missing.length > 0) {
    throw new GraphResponseError(`理由上下文响应缺少字段：${missing.join('、')}`, missing)
  }
  if (raw.workId !== expected.workId) {
    throw new GraphResponseError(
      `理由上下文的 workId（${String(raw.workId)}）与当前工作项（${expected.workId}）不一致`,
    )
  }
  if (raw.docId !== expected.docId || raw.cRev !== expected.cRev ||
      raw.gRev !== expected.gRev || raw.dRev !== expected.dRev) {
    throw new GraphResponseError(
      `理由上下文版本（docId=${String(raw.docId)}, cRev=${String(raw.cRev)}, gRev=${String(raw.gRev)}, dRev=${String(raw.dRev)}）与冻结命题不一致，原文引文不可用`,
    )
  }
  if (raw.coordinateBasis !== 'REASONING_LOCAL') {
    throw new GraphResponseError(
      `理由上下文坐标基准须为 REASONING_LOCAL，实际 ${String(raw.coordinateBasis)}`,
    )
  }
  const cutUnits: ReasoningContext['cutUnits'] = []
  ;(raw.cutUnits as unknown[]).forEach((item, index) => {
    if (
      !isRecord(item) ||
      !isString(item.unitId) ||
      !isNonNegativeInt(item.start16) ||
      !isNonNegativeInt(item.end16) ||
      item.start16 >= item.end16
    ) {
      throw new GraphResponseError(`理由上下文 cutUnits[${index}] 不合法`)
    }
    cutUnits.push({ unitId: item.unitId, start16: item.start16, end16: item.end16 })
  })
  return {
    workId: raw.workId as string,
    taskId: raw.taskId as string,
    docId: raw.docId as string,
    dRev: raw.dRev as string,
    gRev: raw.gRev as string,
    cRev: raw.cRev as string,
    state: raw.state as string,
    archived: raw.archived as boolean,
    coordinateBasis: 'REASONING_LOCAL',
    reasoningText: raw.reasoningText as string,
    cutUnits,
    enabledLabelCodes: raw.enabledLabelCodes as string[],
  }
}

export type QuoteCheck = {
  elementId: string
  displayNo: number
  start16: number
  end16: number
  verified: boolean
  quote: string | null
  reason: string | null
  quoteHash: string
}

const QUOTE_HASH_PATTERN = /^[0-9a-f]{64}$/

function validUtf16Span(text: string, start16: number, end16: number): boolean {
  if (
    !isNonNegativeInt(start16) ||
    !isNonNegativeInt(end16) ||
    start16 >= end16 ||
    end16 > text.length
  ) {
    return false
  }
  const first = text.charCodeAt(start16)
  const last = text.charCodeAt(end16 - 1)
  if (first >= 0xdc00 && first <= 0xdfff) return false
  if (last >= 0xd800 && last <= 0xdbff) return false
  return true
}

async function sha256Hex(text: string): Promise<string | null> {
  const subtle = globalThis.crypto?.subtle
  if (!subtle || typeof subtle.digest !== 'function') return null
  const digest = await subtle.digest('SHA-256', new TextEncoder().encode(text))
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, '0')).join('')
}

/**
 * 校验冻结命题区间与原文切片：坐标基于 REASONING_LOCAL 的 UTF-16 半开区间 [start16,end16)，
 * 切片 UTF-8 字节 SHA-256 小写十六进制须等于 quoteHash。校验未通过时不返回引文内容。
 */
export async function verifyPropositionQuotes(
  frozen: FrozenPropositions,
  context: ReasoningContext,
): Promise<QuoteCheck[]> {
  if (
    frozen.workId !== context.workId ||
    frozen.docId !== context.docId ||
    frozen.cRev !== context.cRev ||
    frozen.gRev !== context.gRev ||
    frozen.dRev !== context.dRev ||
    context.coordinateBasis !== 'REASONING_LOCAL'
  ) {
    throw new GraphResponseError('冻结命题与理由上下文版本或坐标基准不一致，原文引文不可用')
  }
  return Promise.all(
    frozen.elements.map(async (element): Promise<QuoteCheck> => {
      const base = {
        elementId: element.elementId,
        displayNo: element.displayNo,
        start16: element.start16,
        end16: element.end16,
        quoteHash: element.quoteHash,
      }
      if (!validUtf16Span(context.reasoningText, element.start16, element.end16)) {
        return { ...base, verified: false, quote: null, reason: '区间越界或截断 UTF-16 代理对' }
      }
      if (!QUOTE_HASH_PATTERN.test(element.quoteHash)) {
        return { ...base, verified: false, quote: null, reason: 'quoteHash 格式不符' }
      }
      const quote = context.reasoningText.slice(element.start16, element.end16)
      const hash = await sha256Hex(quote)
      if (hash === null) {
        return { ...base, verified: false, quote: null, reason: '当前环境不支持 SHA-256 校验' }
      }
      if (hash !== element.quoteHash) {
        return { ...base, verified: false, quote: null, reason: '引文哈希与 quoteHash 不一致' }
      }
      return { ...base, verified: true, quote, reason: null }
    }),
  )
}

export type TypeDistributionRow = {
  typeCode: string
  name: string
  count: number
  ratio: number
}

export function propositionTypeDistribution(nodes: RenderInputNode[]): TypeDistributionRow[] {
  const counts = new Map<string, number>()
  let total = 0
  for (const node of nodes) {
    if (node.kind !== 'PROPOSITION' || !node.typeCode) continue
    counts.set(node.typeCode, (counts.get(node.typeCode) ?? 0) + 1)
    total += 1
  }
  return PROPOSITION_TYPES.filter((code) => (counts.get(code) ?? 0) > 0).map((code) => {
    const count = counts.get(code) ?? 0
    return { typeCode: code, name: TYPE_NAMES[code] ?? code, count, ratio: count / total }
  })
}

/** 命题轮视图确定性网格布局，与后端 ArgumentGraphLayout.propositionRoundLayout 常量一致。 */
export function propositionRoundLayout(
  nodes: RenderInputNode[],
  preview: boolean,
): LayoutResult {
  const columns = Math.max(1, Math.min(8, nodes.length))
  let cellWidth = 0
  for (const node of nodes) {
    cellWidth = Math.max(cellWidth, Math.max(72, 28 + estimateTextWidth(node.label)))
  }
  const placed: LayoutNode[] = []
  let right = 24
  let bottom = 24
  let index = 0
  for (const node of nodes) {
    const row = Math.floor(index / columns)
    const col = index % columns
    const x = 24 + col * (cellWidth + 24)
    const y = 24 + row * 64
    placed.push({
      id: node.id,
      kind: 'PROPOSITION',
      label: node.label,
      typeCode: node.typeCode,
      symbol: null,
      expression: null,
      layer: row,
      x,
      y,
      width: cellWidth,
      height: 40,
      visible: true,
      style: { category: 'PROPOSITION', shape: 'RECTANGLE', dashed: false, translucent: preview },
      originNodeIds: [node.id],
    })
    right = Math.max(right, x + cellWidth)
    bottom = Math.max(bottom, y + 40)
    index += 1
  }
  return {
    algorithmVersion: '2.0',
    canvasWidth: Math.max(PROPOSITION_ROUND_VIEWPORT.width, right + 24),
    canvasHeight: Math.max(PROPOSITION_ROUND_VIEWPORT.height, bottom + 24),
    rootId: null,
    nodes: placed,
    edges: [],
    cycle: null,
    fold: { folded: false, hiddenNodeIds: [], hints: [] },
    warnings: [],
    preview,
    exportReady: false,
  }
}

/**
 * 命题轮视图投影：以已授权的正式 FULL 图为元信息基准，只投影冻结命题（剔除六类非命题与全部关系），
 * 不显示关系、不携带关系轮版本/定稿标识、不标记可导出（FR-F8-06 / layout-rules）。
 */
export function buildPropositionRoundResponse(
  full: GraphResponse,
  frozen: FrozenPropositions,
): GraphResponse {
  if (full.renderInput.view !== 'FULL') {
    throw new GraphResponseError('命题轮视图只能基于已授权的 FULL 图示响应构建')
  }
  const meta = full.renderInput.meta
  if (
    frozen.workId !== meta.workId ||
    frozen.pRev !== meta.pRev ||
    frozen.gRev !== meta.gRev ||
    frozen.dRev !== meta.dRev
  ) {
    throw new GraphResponseError('冻结命题与当前图示元信息不一致，不构建命题轮视图')
  }
  const ordered = [...frozen.elements].sort(
    (a, b) =>
      a.start16 - b.start16 ||
      a.displayNo - b.displayNo ||
      (a.elementId < b.elementId ? -1 : a.elementId > b.elementId ? 1 : 0),
  )
  const nodes: RenderInputNode[] = []
  for (const element of ordered) {
    if (!isKnownTypeCode(element.typeCode)) {
      throw new GraphResponseError(`冻结命题存在未知类型编码：${element.typeCode}`)
    }
    if (!(NON_PROPOSITION_TYPES as readonly string[]).includes(element.typeCode)) {
      nodes.push({
        id: element.elementId,
        kind: 'PROPOSITION',
        label: `p${element.displayNo}`,
        typeCode: element.typeCode,
        displayNo: element.displayNo,
        relationKind: null,
        symbol: null,
        expression: null,
        collapsed: false,
      })
    }
  }
  const roundMeta: RenderInputMeta = {
    ...meta,
    rRev: null,
    finalId: null,
    exportReady: false,
    preview: meta.preview,
  }
  return {
    renderInput: {
      schemaVersion: '1.0',
      meta: roundMeta,
      view: 'PROPOSITION_ROUND',
      nodes,
      edges: [],
      cycle: null,
      warnings: [],
    },
    layout: propositionRoundLayout(nodes, roundMeta.preview),
  }
}

export type DiffOverlay = { relationId: string; codes: RelationDiffCode[] }

export type ComparisonLane = {
  versionId: string
  renderInput: RenderInput
  layout: LayoutResult
  differences: DiffOverlay[]
  diffRelationIds: string[]
  diffEdgeIds: string[]
}

export type ComparisonResponse = {
  algorithmVersion: string
  lanes: ComparisonLane[]
  preview: boolean
  exportReady: boolean
}

const RELATION_DIFF_CODE_SET: ReadonlySet<string> = new Set(RELATION_DIFF_CODES)

export function isRelationDiffCode(value: unknown): value is RelationDiffCode {
  return typeof value === 'string' && RELATION_DIFF_CODE_SET.has(value)
}

export function relationDiffLabel(code: RelationDiffCode): string {
  return RELATION_DIFF_LABELS[code]
}

function sameStringArray(actual: string[], expected: string[]): boolean {
  return actual.length === expected.length && actual.every((value, index) => value === expected[index])
}

function nonRelationNodeKey(node: RenderInputNode): string {
  return [node.id, node.kind, node.label, node.typeCode ?? '', node.displayNo ?? ''].join('\u0000')
}

function parseComparisonLane(raw: unknown, index: number, expectedWorkId?: string): ComparisonLane {
  const prefix = `lanes[${index}]`
  if (!isRecord(raw)) {
    throw new GraphResponseError(`对照视图响应缺少字段：${prefix}`)
  }
  const missing: string[] = []
  if (!isString(raw.versionId) || raw.versionId.trim() === '') missing.push(`${prefix}.versionId`)
  if (!isRecord(raw.renderInput)) missing.push(`${prefix}.renderInput`)
  if (!isRecord(raw.layout)) missing.push(`${prefix}.layout`)
  if (!isArray(raw.differences)) missing.push(`${prefix}.differences`)
  if (!isStringArray(raw.diffRelationIds)) missing.push(`${prefix}.diffRelationIds`)
  if (!isStringArray(raw.diffEdgeIds)) missing.push(`${prefix}.diffEdgeIds`)
  if (missing.length > 0) {
    throw new GraphResponseError(`对照视图响应缺少字段：${missing.join('、')}`, missing.map((item) => item.replace(`${prefix}.`, '')))
  }
  const inputRaw = raw.renderInput as Record<string, unknown>
  const layoutRaw = raw.layout as Record<string, unknown>
  const fieldMissing = collectGraphMissing(inputRaw, layoutRaw)
  if (fieldMissing.length > 0) {
    throw new GraphResponseError(
      `对照视图响应缺少字段：${fieldMissing.map((item) => `${prefix}.${item}`).join('、')}`,
      fieldMissing,
    )
  }
  const meta = inputRaw.meta as Record<string, unknown>
  const versionId = raw.versionId as string
  if (expectedWorkId !== undefined && meta.workId !== expectedWorkId) {
    throw new GraphResponseError(
      `对照视图通道 ${versionId} 的 workId（${String(meta.workId)}）与当前工作项（${expectedWorkId}）不一致`,
    )
  }
  if (inputRaw.view !== 'COMPARISON') {
    throw new GraphResponseError(`对照视图通道仅接受 view=COMPARISON，实际 view=${String(inputRaw.view)}`)
  }
  if (meta.rRev !== null || meta.finalId !== null) {
    throw new GraphResponseError('对照视图为非正式视图，不得携带关系轮版本 rRev 或定稿标识 finalId')
  }
  if (meta.exportReady !== false) {
    throw new GraphResponseError('对照视图为非正式视图，不得标记 exportReady=true')
  }
  const renderInput = parseRenderInput(inputRaw)
  const layout = parseLayout(layoutRaw)
  if (layout.exportReady !== false) {
    throw new GraphResponseError('对照视图布局为非正式布局，不得标记 exportReady=true')
  }
  if (layout.preview !== renderInput.meta.preview) {
    throw new GraphResponseError(`对照视图通道 ${versionId} 的 preview 标记与 renderInput 不一致`)
  }

  const relationIds = new Set(
    renderInput.nodes.filter((node) => node.kind === 'RELATION').map((node) => node.id),
  )
  const differences: DiffOverlay[] = []
  const seenRelations = new Set<string>()
  ;(raw.differences as unknown[]).forEach((item, diffIndex) => {
    if (!isRecord(item) || !isString(item.relationId) || item.relationId.trim() === '' || !isArray(item.codes)) {
      throw new GraphResponseError(`对照视图通道 ${versionId} 的 differences[${diffIndex}] 不合法`)
    }
    if (!relationIds.has(item.relationId)) {
      throw new GraphResponseError(
        `对照视图通道 ${versionId} 的差异引用未知关系：${item.relationId}`,
      )
    }
    if (seenRelations.has(item.relationId)) {
      throw new GraphResponseError(`对照视图通道 ${versionId} 的差异重复引用关系：${item.relationId}`)
    }
    if (item.codes.length === 0) {
      throw new GraphResponseError(`对照视图通道 ${versionId} 的差异缺少差异码`)
    }
    const codes: RelationDiffCode[] = []
    for (const code of item.codes) {
      if (!isRelationDiffCode(code)) {
        throw new GraphResponseError(`对照视图差异码不合法：${String(code)}`)
      }
      if (codes.includes(code)) {
        throw new GraphResponseError(`对照视图通道 ${versionId} 的关系 ${item.relationId} 差异码重复：${code}`)
      }
      codes.push(code)
    }
    seenRelations.add(item.relationId)
    differences.push({ relationId: item.relationId, codes })
  })
  const diffRelationIds = raw.diffRelationIds as string[]
  if (!sameStringArray(diffRelationIds, differences.map((item) => item.relationId))) {
    throw new GraphResponseError(`对照视图通道 ${versionId} 的 diffRelationIds 与 differences 不一致`)
  }
  const diffRelationSet = new Set(diffRelationIds)
  const expectedEdgeIds = layout.edges
    .filter((edge) => edge.relationIds.some((id) => diffRelationSet.has(id)))
    .map((edge) => edge.id)
  if (!sameStringArray(raw.diffEdgeIds as string[], expectedEdgeIds)) {
    throw new GraphResponseError(`对照视图通道 ${versionId} 的 diffEdgeIds 与布局差异边不一致`)
  }
  return {
    versionId,
    renderInput,
    layout,
    differences,
    diffRelationIds,
    diffEdgeIds: raw.diffEdgeIds as string[],
  }
}

/**
 * 校验授权对照布局响应（ComparisonLayout）：2~5 个通道、各通道基准一致、view=COMPARISON、
 * 非正式不可导出、差异码仅来自 proposition/difference-rules.json，差异标记与关系/绘图边严格一致。
 * 不重算差异、不发现版本、不接受缺失差异数据的单通道伪装。
 */
export function readComparisonResponse(
  raw: unknown,
  expectedWorkId?: string,
): ComparisonResponse {
  if (!isRecord(raw)) {
    throw new GraphResponseError('对照视图响应格式不符：应为 JSON 对象', [
      'algorithmVersion',
      'lanes',
      'preview',
      'exportReady',
    ])
  }
  const missing: string[] = []
  if (!isString(raw.algorithmVersion)) missing.push('algorithmVersion')
  if (!isArray(raw.lanes)) missing.push('lanes')
  if (!isBoolean(raw.preview)) missing.push('preview')
  if (!isBoolean(raw.exportReady)) missing.push('exportReady')
  if (missing.length > 0) {
    throw new GraphResponseError(`对照视图响应缺少字段：${missing.join('、')}`, missing)
  }
  if (raw.exportReady !== false) {
    throw new GraphResponseError('对照视图为非正式视图，不得标记 exportReady=true')
  }
  const rawLanes = raw.lanes as unknown[]
  if (rawLanes.length < 2 || rawLanes.length > 5) {
    throw new GraphResponseError(`对照视图仅支持 2~5 个授权版本，实际 ${rawLanes.length} 个`)
  }
  const lanes = rawLanes.map((lane, index) => parseComparisonLane(lane, index, expectedWorkId))
  const seenVersions = new Set<string>()
  for (const lane of lanes) {
    if (seenVersions.has(lane.versionId)) {
      throw new GraphResponseError(`对照视图版本标识重复：${lane.versionId}`)
    }
    seenVersions.add(lane.versionId)
  }
  lanes.sort((a, b) => (a.versionId < b.versionId ? -1 : a.versionId > b.versionId ? 1 : 0))
  const first = lanes[0]
  const firstElements = first.renderInput.nodes
    .filter((node) => node.kind !== 'RELATION')
    .map(nonRelationNodeKey)
  for (const lane of lanes.slice(1)) {
    const a = first.renderInput.meta
    const b = lane.renderInput.meta
    const elements = lane.renderInput.nodes
      .filter((node) => node.kind !== 'RELATION')
      .map(nonRelationNodeKey)
    if (
      a.workId !== b.workId ||
      a.caseNo !== b.caseNo ||
      a.pRev !== b.pRev ||
      a.gRev !== b.gRev ||
      a.dRev !== b.dRev ||
      a.preview !== b.preview ||
      !sameStringArray(firstElements, elements)
    ) {
      throw new GraphResponseError(
        '对照各版本的工作项、文书、冻结命题集或定稿状态不一致，拒绝并排展示',
      )
    }
  }
  const preview = lanes.some((lane) => lane.renderInput.meta.preview)
  if (raw.preview !== preview) {
    throw new GraphResponseError('对照视图 preview 标记与各通道不一致')
  }
  return {
    algorithmVersion: raw.algorithmVersion as string,
    lanes,
    preview,
    exportReady: false,
  }
}

export function typeLabel(typeCode: string | null | undefined): string {
  if (!typeCode) return '类型未提供'
  const name = TYPE_NAMES[typeCode]
  return name ? `${typeCode} · ${name}` : `${typeCode} · 类型名称未收录`
}

export function relationTypeLabel(relationKind: RelationKind | null | undefined): string {
  if (!relationKind) return '关系类型未提供'
  const name = RELATION_NAMES[relationKind]
  return name ? `${relationKind} · ${name}` : `${relationKind}`
}

export function nodeKindLabel(kind: NodeKind): string {
  if (kind === 'PROPOSITION') return '命题'
  if (kind === 'NON_PROPOSITION') return '非命题要素'
  return '关系节点'
}

export type Point = [number, number]
export type NodeOffset = { dx: number; dy: number }

export type DrawNode = LayoutNode & { drawX: number; drawY: number }

export type DrawRoute = {
  edge: LayoutEdge
  points: Point[]
  head: Point[]
}

export type CaptionKind = 'heading' | 'index' | 'name' | 'expression'

export type DrawCaption = {
  x: number
  y: number
  text: string
  category: StyleCategory
  kind: CaptionKind
}

export type LegendGroup = {
  index: number
  relationNodeId: string
  category: StyleCategory
  name: string
  expressions: { edgeId: string; relationId: string; text: string }[]
}

export type FoldHintBadge = {
  anchorNodeId: string
  x: number
  y: number
  width: number
  height: number
  text: string
}

export type CollapseBadge = {
  nodeId: string
  x: number
  y: number
  hiddenCount: number
}

export type DrawingOptions = {
  /** true 时按 layout.fold 折叠（隐藏层号≥3 节点并传播隐藏其所属关系）；false 展开全部。 */
  respectFold?: boolean
  /** 本地折叠的关系节点（视觉节点 ID，仅视图状态）。 */
  collapsedRoots?: ReadonlySet<string>
  /** 本地节点拖动偏移（视觉节点 ID，仅视图状态）。 */
  nodeOffsets?: Readonly<Record<string, NodeOffset>>
}

export type Drawing = {
  width: number
  height: number
  top: number
  divider: number
  nodes: DrawNode[]
  nodeById: Map<string, DrawNode>
  routes: DrawRoute[]
  captions: DrawCaption[]
  legend: LegendGroup[]
  foldHints: FoldHintBadge[]
  collapseBadges: CollapseBadge[]
  foldHidden: Set<string>
  collapseHidden: Set<string>
  hiddenBusinessIds: Set<string>
  absorbedMemberIds: Set<string>
}

function sign(value: number): number {
  return value > 0 ? 1 : value < 0 ? -1 : 0
}

export function estimateTextWidth(text: string): number {
  let width = 0
  for (const char of text) {
    const code = char.codePointAt(0) ?? 0
    if (code >= 0x2e80 || (code >= 0xff00 && code <= 0xffef)) {
      width += 16
    } else if (char === ' ') {
      width += 4.5
    } else {
      width += 9
    }
  }
  return width
}

export function clamp(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value))
}

export function wrapExpression(text: string, limit = 38): string[] {
  const chars = Array.from(text)
  if (chars.length === 0) return ['']
  const lines: string[] = []
  for (let i = 0; i < chars.length; i += limit) {
    lines.push(chars.slice(i, i + limit).join(''))
  }
  return lines
}

function operandsByOwner(input: RenderInput): Map<string, string[]> {
  const owners = new Map<string, string[]>()
  for (const edge of input.edges) {
    const list = owners.get(edge.to)
    if (list) {
      list.push(edge.from)
    } else {
      owners.set(edge.to, [edge.from])
    }
  }
  return owners
}

/** 按 RenderInput 结构边递归收集某关系（可含合并节点多个 origin）的全部操作数子节点。 */
export function relationDescendants(input: RenderInput, originIds: string[]): Set<string> {
  const operands = operandsByOwner(input)
  const result = new Set<string>()
  const queue = [...originIds]
  const visited = new Set(originIds)
  while (queue.length > 0) {
    const current = queue.shift() as string
    for (const child of operands.get(current) ?? []) {
      result.add(child)
      if (!visited.has(child)) {
        visited.add(child)
        queue.push(child)
      }
    }
  }
  for (const id of originIds) result.delete(id)
  return result
}

/** 同一关系 box 独占合并的成员 ID（与后端 GraphDrawing 的 members 清理口径一致，不含隐藏判断）。 */
export function identityAbsorbedIds(input: RenderInput, layout: LayoutResult): Set<string> {
  const owners = new Map<string, number>()
  for (const edge of input.edges) {
    owners.set(edge.from, (owners.get(edge.from) ?? 0) + 1)
  }
  const nodes = new Map(layout.nodes.map((node) => [node.id, node]))
  const members = new Map<string, string[]>()
  for (const edge of layout.edges) {
    if (edge.style.category !== 'IDENTITY') continue
    const box = nodes.get(edge.relationNodeId)
    const from = nodes.get(edge.from)
    if (!box || !from) continue
    const list = members.get(edge.to)
    if (list) list.push(edge.from)
    else members.set(edge.to, [edge.from])
  }
  const absorbed = new Set<string>()
  for (const [boxId, ids] of members) {
    const keepSeparate =
      owners.has(boxId) ||
      ids.some((id) => owners.get(id) !== 1 || nodes.get(id)?.kind !== 'PROPOSITION')
    if (!keepSeparate) {
      ids.forEach((id) => absorbed.add(id))
    }
  }
  return absorbed
}

function foldHiddenSet(input: RenderInput, layout: LayoutResult): Set<string> {
  const hidden = new Set<string>()
  const seeds: string[] = []
  for (const node of layout.nodes) {
    if (node.visible) continue
    if (node.originNodeIds.length === 0) seeds.push(node.id)
    else seeds.push(...node.originNodeIds)
  }
  for (const id of seeds) hidden.add(id)
  if (hidden.size === 0) return hidden
  const owners = new Map<string, string[]>()
  for (const edge of input.edges) {
    const list = owners.get(edge.from)
    if (list) list.push(edge.to)
    else owners.set(edge.from, [edge.to])
  }
  const queue = [...hidden]
  while (queue.length > 0) {
    const current = queue.shift() as string
    for (const owner of owners.get(current) ?? []) {
      if (!hidden.has(owner)) {
        hidden.add(owner)
        queue.push(owner)
      }
    }
  }
  return hidden
}

function collapseHiddenSet(
  input: RenderInput,
  layout: LayoutResult,
  collapsedRoots: ReadonlySet<string> | undefined,
): { hidden: Set<string>; byRoot: Map<string, Set<string>> } {
  const byRoot = new Map<string, Set<string>>()
  const hidden = new Set<string>()
  if (!collapsedRoots || collapsedRoots.size === 0) return { hidden, byRoot }
  const byId = new Map(layout.nodes.map((node) => [node.id, node]))
  const ownersByOperand = new Map<string, Set<string>>()
  for (const edge of input.edges) {
    const set = ownersByOperand.get(edge.from)
    if (set) set.add(edge.to)
    else ownersByOperand.set(edge.from, new Set([edge.to]))
  }
  for (const rootId of collapsedRoots) {
    const root = byId.get(rootId)
    if (!root) continue
    const origins = root.originNodeIds.length > 0 ? root.originNodeIds : [root.id]
    const closure = relationDescendants(input, origins)
    if (closure.size === 0) continue
    const originSet = new Set(origins)
    const shared = new Set<string>()
    for (const id of closure) {
      for (const owner of ownersByOperand.get(id) ?? []) {
        if (!closure.has(owner) && !originSet.has(owner)) shared.add(id)
      }
    }
    const exclusive = new Set<string>()
    for (const id of closure) {
      if (!shared.has(id) && !originSet.has(id)) exclusive.add(id)
    }
    byRoot.set(rootId, exclusive)
    for (const id of exclusive) hidden.add(id)
  }
  return { hidden, byRoot }
}

/** 单个关系节点可折叠的独占子节点数（用于详情面板按钮文案与可用性）。 */
export function collapseableNodeCount(
  input: RenderInput,
  layout: LayoutResult,
  nodeId: string,
): number {
  return collapseHiddenSet(input, layout, new Set([nodeId])).byRoot.get(nodeId)?.size ?? 0
}

function categoryLegendName(category: StyleCategory, memberCount: number): string {
  switch (category) {
    case 'MATCH':
      return memberCount > 1 ? '组合与匹配' : '匹配'
    case 'COMBINATION':
      return '组合'
    case 'SUPPORT':
      return '支持'
    case 'OBJECTION':
      return '反对'
    case 'IDENTITY':
      return '同一'
    default:
      return '关系'
  }
}

export function buildDrawing(
  input: RenderInput,
  layout: LayoutResult,
  options: DrawingOptions = {},
): Drawing {
  const nodeOffsets = options.nodeOffsets ?? {}
  const offsetsApplied = new Map<string, LayoutNode>()
  for (const node of layout.nodes) {
    const offset = nodeOffsets[node.id]
    offsetsApplied.set(
      node.id,
      offset ? { ...node, x: node.x + offset.dx, y: node.y + offset.dy } : node,
    )
  }

  const foldHidden = options.respectFold && layout.fold.folded ? foldHiddenSet(input, layout) : new Set<string>()
  const collapse = collapseHiddenSet(input, layout, options.collapsedRoots)
  const hidden = new Set<string>([...foldHidden, ...collapse.hidden])

  const nodes = new Map<string, DrawNode>()
  for (const node of offsetsApplied.values()) {
    const origins = node.originNodeIds.length > 0 ? node.originNodeIds : [node.id]
    if (origins.every((id) => hidden.has(id))) continue
    nodes.set(node.id, { ...node, drawX: node.x, drawY: node.y })
  }

  const groups = new Map<string, Map<string, LayoutEdge>>()
  const memberCandidates = new Map<string, string[]>()
  for (const edge of layout.edges) {
    if (edge.relationIds.some((id) => hidden.has(id))) continue
    if (!nodes.has(edge.from) || !nodes.has(edge.to) || !nodes.has(edge.relationNodeId)) continue
    const relationKey = edge.relationIds[0] ?? edge.id
    const group = groups.get(edge.relationNodeId)
    if (group) {
      group.set(relationKey, edge)
    } else {
      groups.set(edge.relationNodeId, new Map([[relationKey, edge]]))
    }
    if (edge.style.category === 'IDENTITY') {
      const list = memberCandidates.get(edge.to)
      if (list) list.push(edge.from)
      else memberCandidates.set(edge.to, [edge.from])
    }
  }

  const owners = new Map<string, number>()
  for (const edge of input.edges) {
    owners.set(edge.from, (owners.get(edge.from) ?? 0) + 1)
  }
  const absorbedMemberIds = new Set<string>()
  for (const [boxId, ids] of memberCandidates) {
    const keepSeparate =
      owners.has(boxId) ||
      ids.some((id) => owners.get(id) !== 1 || nodes.get(id)?.kind !== 'PROPOSITION')
    if (!keepSeparate) ids.forEach((id) => absorbedMemberIds.add(id))
  }
  for (const memberId of absorbedMemberIds) {
    nodes.delete(memberId)
  }

  let width = 0
  let height = 0
  let top = 24
  let right = 0
  let bottom = 0
  for (const node of nodes.values()) {
    if (node.kind === 'NON_PROPOSITION') {
      top = Math.max(top, node.y + node.height + 24)
      width = Math.max(width, node.width + 48)
    } else {
      right = Math.max(right, node.x + node.width)
    }
    bottom = Math.max(bottom, node.y + node.height)
  }
  let lane = right + 48

  const routes: DrawRoute[] = []
  const connect = (edge: LayoutEdge, a: DrawNode, b: DrawNode, arrow: boolean) => {
    if (a.id === b.id) return
    const x = a.x + a.width / 2
    const y = a.y + a.height / 2
    const u = b.x + b.width / 2
    const v = b.y + b.height / 2
    const dx = sign(u - x)
    const dy = sign(v - y)
    const path: Point[] = []
    if (dy === 0) {
      path.push([x + (dx * a.width) / 2, y])
      path.push([u - (dx * b.width) / 2, v])
    } else {
      path.push([x, y + (dy * a.height) / 2])
      if (Math.abs(v - y) > 88) {
        path.push([x, y + dy * 44])
        path.push([lane, y + dy * 44])
        path.push([lane, v - dy * 44])
        path.push([u, v - dy * 44])
        lane += 14
      } else if (
        dx !== 0 &&
        !arrow &&
        b.style.shape === 'CIRCLE' &&
        Math.abs(x - u) > b.width / 2 &&
        !Array.from(nodes.values()).some(
          (n) =>
            n.id !== b.id &&
            n.y + n.height / 2 === v &&
            n.x < Math.max(x, u) &&
            n.x + n.width > Math.min(x, u),
        )
      ) {
        path.push([x, v])
        path.push([u - (dx * b.width) / 2, v])
      } else if (dx !== 0) {
        path.push([x, (y + v) / 2])
        path.push([u, (y + v) / 2])
      }
      const last = path[path.length - 1]
      if (last[1] !== v) path.push([u, v - (dy * b.height) / 2])
    }
    if (path.length < 2) return
    const tip = path[path.length - 1]
    const prev = path[path.length - 2]
    const ax = sign(tip[0] - prev[0])
    const ay = sign(tip[1] - prev[1])
    const bx = tip[0] - ax * 11
    const by = tip[1] - ay * 11
    const head: Point[] = arrow
      ? [
          tip,
          [bx - ay * 5, by + ax * 5],
          [bx + ay * 5, by - ax * 5],
        ]
      : []
    routes.push({ edge, points: path, head })
  }

  for (const edge of layout.edges) {
    if (edge.relationIds.some((id) => hidden.has(id))) continue
    const a = nodes.get(edge.from)
    const b = nodes.get(edge.to)
    const via = nodes.get(edge.relationNodeId)
    if (!via || !b) continue
    if (!a) {
      if (memberCandidates.has(b.id)) {
        routes.push({ edge, points: [], head: [] })
      }
      continue
    }
    if (a.id !== via.id && b.id !== via.id) connect(edge, a, via, false)
    connect(edge, b.id === via.id ? a : via, b, edge.arrow)
  }

  const divider = lane
  width = Math.max(width, right + 48)
  const captions: DrawCaption[] = []
  const legend: LegendGroup[] = []
  if (groups.size > 0) {
    const column = divider + 24
    let y = top + 16
    captions.push({ x: column, y, text: '关系表达式', category: 'PROPOSITION', kind: 'heading' })
    y += 36
    let index = 0
    for (const [relationNodeId, group] of groups) {
      const node = nodes.get(relationNodeId)
      if (!node) continue
      const category = node.style.category
      const prefix = `[${++index}]`
      const name = categoryLegendName(category, group.size)
      const badge = node.x + node.width + 4
      captions.push({ x: badge, y: node.y - 5, text: prefix, category, kind: 'index' })
      captions.push({ x: column, y, text: prefix, category, kind: 'index' })
      captions.push({ x: column + 54, y, text: name, category, kind: 'name' })
      width = Math.max(width, column + 78 + estimateTextWidth(name))
      const expressions: LegendGroup['expressions'] = []
      for (const [relationId, edge] of group) {
        for (const line of wrapExpression(edge.expression)) {
          y += 24
          captions.push({
            x: column + 54,
            y,
            text: line,
            category: 'PROPOSITION',
            kind: 'expression',
          })
          width = Math.max(width, column + 78 + estimateTextWidth(line))
        }
        expressions.push({ edgeId: edge.id, relationId, text: edge.expression })
      }
      legend.push({ index, relationNodeId, category, name, expressions })
      height = y + 30
      const spacing = (bottom - top) / groups.size - 24
      y += clamp(spacing, 34, 58)
    }
  }
  height = Math.max(height, bottom + 24)

  for (const [id, node] of nodes) {
    if (node.kind === 'NON_PROPOSITION') {
      nodes.set(id, { ...node, width: width - 48 })
    }
  }

  const foldHints: FoldHintBadge[] = []
  if (options.respectFold && layout.fold.folded) {
    const hintHeight = 24
    const captionRects = captions.map((caption) => ({
      x: caption.x - 2,
      y: caption.y - 14,
      width: estimateTextWidth(caption.text) + 4,
      height: 18,
    }))
    const placedRects = Array.from(nodes.values()).map((node) => ({
      x: node.x - 4,
      y: node.y - 4,
      width: node.width + 8,
      height: node.height + 8,
    }))
    for (const route of routes) {
      for (let index = 0; index < route.points.length; index += 1) {
        const point = route.points[index]
        const next = route.points[index + 1] ?? point
        const x = Math.min(point[0], next[0]) - 6
        const y = Math.min(point[1], next[1]) - 6
        placedRects.push({
          x,
          y,
          width: Math.abs(next[0] - point[0]) + 12,
          height: Math.abs(next[1] - point[1]) + 12,
        })
      }
      for (const point of route.head) {
        placedRects.push({ x: point[0] - 6, y: point[1] - 6, width: 12, height: 12 })
      }
    }
    const overlaps = (a: { x: number; y: number; width: number; height: number }, b: typeof a) =>
      a.x < b.x + b.width && a.x + a.width > b.x && a.y < b.y + b.height && a.y + a.height > b.y
    for (const hint of layout.fold.hints) {
      const anchor = nodes.get(hint.anchorNodeId)
      if (!anchor) continue
      const text = `${hint.label}（${hint.hiddenNodeIds.length} 节点）`
      const hintWidth = Math.round(estimateTextWidth(text) * 0.75 + 18)
      const maxX = Math.max(12, width - hintWidth - 12)
      const clampX = (value: number) => clamp(value, 12, maxX)
      const centeredX = clampX(anchor.x + anchor.width / 2 - hintWidth / 2)
      const sideY = anchor.y + anchor.height / 2 - hintHeight / 2
      const candidates = [
        { x: centeredX, y: anchor.y + anchor.height + 8 },
        { x: centeredX, y: anchor.y - hintHeight - 8 },
        { x: clampX(anchor.x + anchor.width + 10), y: sideY },
        { x: clampX(anchor.x - hintWidth - 10), y: sideY },
        { x: centeredX, y: bottom + 12 },
      ]
      const free = candidates.find((candidate) => {
        if (candidate.y < top - 12) return false
        const rect = { ...candidate, width: hintWidth, height: hintHeight }
        return (
          !captionRects.some((caption) => overlaps(rect, caption)) &&
          !placedRects.some((placed) => overlaps(rect, placed))
        )
      })
      const position = free ?? candidates[0]
      const rect = { ...position, width: hintWidth, height: hintHeight }
      placedRects.push(rect)
      foldHints.push({
        anchorNodeId: hint.anchorNodeId,
        x: position.x,
        y: position.y,
        width: hintWidth,
        height: hintHeight,
        text,
      })
    }
  }
  for (const hint of foldHints) {
    width = Math.max(width, hint.x + hint.width + 12)
    height = Math.max(height, hint.y + hint.height + 12)
  }

  const collapseBadges: CollapseBadge[] = []
  for (const [rootId, hiddenSet] of collapse.byRoot) {
    const node = nodes.get(rootId)
    if (!node || hiddenSet.size === 0) continue
    collapseBadges.push({
      nodeId: rootId,
      x: node.x + node.width - 6,
      y: node.y - 6,
      hiddenCount: hiddenSet.size,
    })
  }

  return {
    width,
    height,
    top,
    divider,
    nodes: Array.from(nodes.values()),
    nodeById: nodes,
    routes,
    captions,
    legend,
    foldHints,
    collapseBadges,
    foldHidden,
    collapseHidden: collapse.hidden,
    hiddenBusinessIds: hidden,
    absorbedMemberIds,
  }
}

export type LocatorOption = {
  id: string
  label: string
  detail: string
  layer: number
  hidden: boolean
}

export function locatorOptions(input: RenderInput, layout: LayoutResult): LocatorOption[] {
  const absorbed = identityAbsorbedIds(input, layout)
  const inputNodes = new Map(input.nodes.map((node) => [node.id, node]))
  return layout.nodes
    .filter((node) => !absorbed.has(node.id))
    .map((node, index) => {
      const origin = node.originNodeIds[0]
      const inputNode = origin ? inputNodes.get(origin) : undefined
      let label = node.label
      let detail = nodeKindLabel(node.kind)
      if (node.kind === 'RELATION') {
        const kinds = new Set(
          node.originNodeIds
            .map((id) => inputNodes.get(id)?.relationKind)
            .filter((kind): kind is RelationKind => Boolean(kind)),
        )
        const kindText = Array.from(kinds)
          .map((kind) => relationTypeLabel(kind))
          .join(' / ')
        const expression = node.expression ?? inputNode?.expression ?? ''
        label = `${node.symbol ?? '●'} ${expression || node.label}`
        detail = kindText || '关系'
      } else if (node.kind === 'NON_PROPOSITION') {
        detail = `非命题要素 · ${typeLabel(node.typeCode)}`
      } else {
        detail = typeLabel(node.typeCode)
      }
      return {
        id: node.id,
        label,
        detail,
        layer: node.layer,
        hidden: !node.visible,
        index,
      }
    })
    .sort((a, b) => a.layer - b.layer || a.index - b.index)
    .map(({ index: _index, ...rest }) => rest)
}

export type NodeDetail = {
  node: LayoutNode
  inputNodes: RenderInputNode[]
  operands: { role: OperandRole; ordinal: number; from: string; label: string; kind: NodeKind | 'UNKNOWN' }[]
  merged: boolean
  typeText: string
  missingFields: readonly string[]
}

export function nodeDetail(input: RenderInput, layout: LayoutResult, nodeId: string): NodeDetail | null {
  const node = layout.nodes.find((item) => item.id === nodeId)
  if (!node) return null
  const byId = new Map(input.nodes.map((item) => [item.id, item]))
  const inputNodes = node.originNodeIds
    .map((id) => byId.get(id))
    .filter((item): item is RenderInputNode => Boolean(item))
  const origins = new Set(node.originNodeIds.length > 0 ? node.originNodeIds : [node.id])
  const operands: NodeDetail['operands'] = input.edges
    .filter((edge) => origins.has(edge.to))
    .map((edge): NodeDetail['operands'][number] => {
      const from = byId.get(edge.from)
      return {
        role: edge.role,
        ordinal: edge.ordinal,
        from: edge.from,
        label: from?.label ?? edge.from,
        kind: (from?.kind ?? 'UNKNOWN') as NodeKind | 'UNKNOWN',
      }
    })
    .sort((a, b) => a.ordinal - b.ordinal || a.from.localeCompare(b.from))
  let typeText: string
  if (node.kind === 'RELATION') {
    const kinds = Array.from(
      new Set(
        inputNodes
          .map((item) => item.relationKind)
          .filter((kind): kind is RelationKind => Boolean(kind)),
      ),
    )
    typeText = kinds.length > 0 ? kinds.map(relationTypeLabel).join(' / ') : '关系类型未提供'
  } else {
    typeText = typeLabel(node.typeCode)
  }
  return {
    node,
    inputNodes,
    operands,
    merged: node.originNodeIds.length > 1,
    typeText,
    missingFields: MISSING_DETAIL_FIELDS,
  }
}

export function findVisualNodeId(input: RenderInput, layout: LayoutResult, businessId: string): string | null {
  if (!input.nodes.some((node) => node.id === businessId)) return null
  if (identityAbsorbedIds(input, layout).has(businessId)) {
    const box = layout.edges.find(
      (edge) => edge.style.category === 'IDENTITY' && edge.from === businessId,
    )
    if (box && layout.nodes.some((node) => node.id === box.to)) return box.to
  }
  const direct = layout.nodes.find((node) => node.id === businessId)
  if (direct) return direct.id
  const viaOrigin = layout.nodes.find((node) => node.originNodeIds.includes(businessId))
  return viaOrigin ? viaOrigin.id : null
}

// ---------- 视图变换（纯函数，仅本地视图，不写业务数据） ----------

export type ViewTransform = { scale: number; tx: number; ty: number }

export const MIN_SCALE = 0.05
export const MAX_SCALE = 3

export function clampScale(scale: number): number {
  if (!Number.isFinite(scale)) return 1
  return clamp(scale, MIN_SCALE, MAX_SCALE)
}

export function fitTransform(
  viewWidth: number,
  viewHeight: number,
  contentWidth: number,
  contentHeight: number,
  padding = 20,
  maxScale = 1.25,
): ViewTransform {
  const availableW = Math.max(1, viewWidth - padding * 2)
  const availableH = Math.max(1, viewHeight - padding * 2)
  if (contentWidth <= 0 || contentHeight <= 0) {
    return { scale: 1, tx: Math.round(padding), ty: Math.round(padding) }
  }
  const scale = clamp(Math.min(availableW / contentWidth, availableH / contentHeight, maxScale), MIN_SCALE, MAX_SCALE)
  return {
    scale,
    tx: (viewWidth - contentWidth * scale) / 2,
    ty: (viewHeight - contentHeight * scale) / 2,
  }
}

export function zoomAt(view: ViewTransform, factor: number, screenX: number, screenY: number): ViewTransform {
  const nextScale = clampScale(view.scale * factor)
  if (nextScale === view.scale) return view
  const worldX = (screenX - view.tx) / view.scale
  const worldY = (screenY - view.ty) / view.scale
  return {
    scale: nextScale,
    tx: screenX - worldX * nextScale,
    ty: screenY - worldY * nextScale,
  }
}

export function centerOnPoint(
  view: ViewTransform,
  worldX: number,
  worldY: number,
  viewWidth: number,
  viewHeight: number,
): ViewTransform {
  return {
    scale: view.scale,
    tx: viewWidth / 2 - worldX * view.scale,
    ty: viewHeight / 2 - worldY * view.scale,
  }
}

export function screenToWorld(view: ViewTransform, screenX: number, screenY: number): { x: number; y: number } {
  return { x: (screenX - view.tx) / view.scale, y: (screenY - view.ty) / view.scale }
}

export function nodeCenter(node: Pick<LayoutNode, 'x' | 'y' | 'width' | 'height'>): { x: number; y: number } {
  return { x: node.x + node.width / 2, y: node.y + node.height / 2 }
}

export function operandLabel(role: OperandRole): string {
  if (role === 'SOURCE') return 'SOURCE · 来源'
  if (role === 'TARGET') return 'TARGET · 目标'
  return 'MEMBER · 成员'
}

export const WORK_GRAPH_VIEW_STORAGE_PREFIX = 'la.workGraph.view.v1'

export type StoredWorkGraphView = {
  version: string
  transform: ViewTransform | null
  foldExpanded: boolean
  collapsedRoots: string[]
  nodeOffsets: Record<string, NodeOffset>
}

export type ViewStorage = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>

export function workGraphStorageKey(actorId: string, workId: string): string {
  return `${WORK_GRAPH_VIEW_STORAGE_PREFIX}:${encodeURIComponent(actorId)}:${encodeURIComponent(workId)}`
}

export function workGraphViewVersion(data: GraphResponse): string {
  const meta = data.renderInput.meta
  return [meta.gRev, meta.pRev, meta.rRev ?? '', meta.finalId ?? '', data.layout.algorithmVersion].join('|')
}

function parseStoredTransform(value: unknown): ViewTransform | null | undefined {
  if (value === null) return null
  if (!isRecord(value)) return undefined
  const { scale, tx, ty } = value
  if (
    typeof scale !== 'number' ||
    typeof tx !== 'number' ||
    typeof ty !== 'number' ||
    !Number.isFinite(scale) ||
    !Number.isFinite(tx) ||
    !Number.isFinite(ty) ||
    scale < MIN_SCALE ||
    scale > MAX_SCALE
  ) {
    return undefined
  }
  return { scale, tx, ty }
}

export function readStoredWorkGraphView(
  storage: ViewStorage | null,
  actorId: string,
  workId: string,
  version: string,
): StoredWorkGraphView | null {
  if (!storage || !actorId || !workId) return null
  let parsed: unknown
  try {
    const raw = storage.getItem(workGraphStorageKey(actorId, workId))
    if (!raw) return null
    parsed = JSON.parse(raw)
  } catch {
    return null
  }
  if (!isRecord(parsed) || parsed.version !== version) return null
  const transform = parseStoredTransform(parsed.transform)
  if (transform === undefined) return null
  if (typeof parsed.foldExpanded !== 'boolean') return null
  if (
    !Array.isArray(parsed.collapsedRoots) ||
    !parsed.collapsedRoots.every((item): item is string => typeof item === 'string')
  ) {
    return null
  }
  if (!isRecord(parsed.nodeOffsets)) return null
  const nodeOffsets: Record<string, NodeOffset> = {}
  for (const [nodeId, offset] of Object.entries(parsed.nodeOffsets)) {
    if (
      !isRecord(offset) ||
      typeof offset.dx !== 'number' ||
      typeof offset.dy !== 'number' ||
      !Number.isFinite(offset.dx) ||
      !Number.isFinite(offset.dy)
    ) {
      return null
    }
    nodeOffsets[nodeId] = { dx: offset.dx, dy: offset.dy }
  }
  return {
    version,
    transform,
    foldExpanded: parsed.foldExpanded,
    collapsedRoots: parsed.collapsedRoots,
    nodeOffsets,
  }
}

export function writeStoredWorkGraphView(
  storage: ViewStorage | null,
  actorId: string,
  workId: string,
  state: StoredWorkGraphView,
): void {
  if (!storage || !actorId || !workId) return
  try {
    storage.setItem(workGraphStorageKey(actorId, workId), JSON.stringify(state))
  } catch {
    // 本地存储不可用或配额不足时仅保留内存视图状态
  }
}

export function clearStoredWorkGraphView(
  storage: ViewStorage | null,
  actorId: string,
  workId: string,
): void {
  if (!storage || !actorId || !workId) return
  try {
    storage.removeItem(workGraphStorageKey(actorId, workId))
  } catch {
    // 忽略本地存储不可用
  }
}
