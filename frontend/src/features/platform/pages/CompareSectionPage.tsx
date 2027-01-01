import { useContext, useEffect, useMemo, useState } from 'react'
import { ActionHint } from '../ActionHint'
import { citations, type Frozen } from '../../relation-render/adjudication/model'
import { loadFrozenSnapshot } from '../relationDraft'
import { referenceIds, relationKey } from '../relationEvidence'
import { elementGroup } from '../../../elementGroup'
import { availableLabels, validInterval } from '../../proposition/model'
import { buildHeatMap } from '../../proposition/disagreement'
import { DisagreementMap } from '../../proposition/DisagreementMap'
import type { ReasoningContext } from '../../proposition/workView'
import { apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { shortWorkId, workLabel } from '../stages'
import { WorkContext } from '../workNavigation'
import { DiscussionButton } from '../discussion/TaskDiscussion'
import {
  loadCompareReports,
  submitCompareAction,
  type CompareRound,
} from '../compareActions'
import { ErrorNotice, JsonDetails, LoadingLine, LocalTime, PageHeader } from '../ui'

type ElementView = {
  elementId?: string
  displayNo?: number
  typeCode?: string
  start16?: number
  end16?: number
  quoteHash?: string
  flags?: string[]
  reason?: string
  sourceRefs?: unknown
}

type PropositionVersion = {
  userId?: string
  draftId?: string
  revision?: number
  elements?: ElementView[]
}

type PropositionComparison = {
  leftUserId?: string
  leftDraftId?: string
  rightUserId?: string
  rightDraftId?: string
  matches?: Array<{
    left?: ElementView
    right?: ElementView
    overlap?: number
    differences?: string[]
  }>
  unmatchedLeft?: ElementView[]
  unmatchedRight?: ElementView[]
  unmatchedRate?: number
  warningCode?: string | null
  message?: string | null
  blocked?: boolean
}

type RelationSignature = {
  type?: string
  operands?: unknown[]
}

type RelationRow = {
  relationId?: string
  expression?: string
  signature?: RelationSignature
}

type RelationVersion = {
  userId?: string
  draftId?: string
  revision?: number
  relations?: RelationRow[]
}

type RelationComparison = {
  leftUserId?: string
  leftDraftId?: string
  rightUserId?: string
  rightDraftId?: string
  differences?: Array<{
    code?: string
    left?: RelationRow | null
    right?: RelationRow | null
  }>
}

type RelationPresence = {
  signature?: RelationSignature
  presentVersionIds?: string[]
  absentVersionIds?: string[]
  majorityPresent?: boolean | null
}

type AlignmentView = {
  basis?: string
  pRev?: string | null
  mapping?: Array<{ elementId?: string; displayNo?: number; typeCode?: string }>
}

type CompareReport = {
  reportId?: string
  workId?: string
  taskId?: string
  docId?: string
  dRev?: string
  gRev?: string
  cRev?: string
  pRev?: string | null
  round?: CompareRound
  algorithmVersion?: string
  parameters?: Record<string, unknown>
  versions?: Array<PropositionVersion & RelationVersion>
  comparisons?: Array<PropositionComparison & RelationComparison>
  presence?: RelationPresence[]
  alignment?: AlignmentView
  warningCode?: string | null
  message?: string | null
  blocked?: boolean
  submissionSetDigest?: string
  createdAt?: string
  createdBy?: string
  current?: boolean
}

type ReportListResponse = {
  workId?: string
  round?: CompareRound
  reports?: CompareReport[]
  total?: number
}

function formatRate(value: number | undefined): string {
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return '—'
  }
  return `${(value * 100).toFixed(2)}%`
}

const differencesZh: Record<string,string> = {
  LABEL_MISMATCH: '标签不同', BOUNDARY_MISMATCH: '边界不同',
  ORDER_OR_OWNERSHIP_MISMATCH: '序号或归属不同', UNMATCHED_ELEMENT: '单方标注',
}

function PropositionResult({ report, source, onSelect }: { report: CompareReport; source?: ReasoningContext; onSelect?: (unit: number) => void }) {
  const [onlyDifferences, setOnlyDifferences] = useState(false)
  const [pairIndex, setPairIndex] = useState(0)
  const versions = (report.versions ?? []).filter(v => Array.isArray(v.elements))
  const comparisons = (report.comparisons ?? []).filter(c => Array.isArray(c.matches))
  const pair = comparisons[pairIndex] ?? comparisons[0]
  // The read-only endpoint returns just workId. Saved snapshots also need exact version alignment.
  const bound = source && source.workId === report.workId && (!report.reportId
    ? (!report.docId || source.docId === report.docId) && (!report.dRev || source.dRev === report.dRev)
      && (!report.gRev || source.gRev === report.gRev) && (!report.cRev || source.cRev === report.cRev)
    : source.taskId === report.taskId && source.docId === report.docId && source.dRev === report.dRev
      && source.gRev === report.gRev && source.cRev === report.cRev) ? source : null
  const heat = useMemo(() => bound && onSelect ? buildHeatMap(bound, report) : null, [bound, report, onSelect])
  const labels = bound ? availableLabels(bound) : []
  function quote(value?: ElementView) {
    if (!value) return ''
    const { start16, end16 } = value
    if (typeof start16 !== 'number' || typeof end16 !== 'number') return '区间未知'
    if (!bound || !validInterval(bound.reasoningText, { start16, end16 })) return '[' + start16 + ', ' + end16 + ')'
    return bound.reasoningText.slice(start16, end16)
  }
  function reference(value?: ElementView) {
    if (!bound || !onSelect || bound.archived || !bound.permissions?.adjudicateProposition
      || bound.state !== 'PENDING_PROPOSITION_ADJUDICATION' || !value) return null
    const { start16, end16 } = value
    if (start16 == null || end16 == null || end16 - start16 > 500
      || !validInterval(bound.reasoningText, { start16, end16 })) return null
    return <DiscussionButton variant="quote" taskId={bound.taskId} workId={bound.workId}
      quoted={{ start16, end16, dRev: bound.dRev, text: quote(value) }}/>
  }
  function tag(value?: ElementView) {
    if (!value) return <span className="muted">未标注</span>
    const code = value.typeCode || ''
    return <span className="pp-tag" data-element={elementGroup(code)} title={'原文 [' + value.start16 + ', ' + value.end16 + ')'}>
      P{value.displayNo} · {code} {labels.find(l => l.code === code)?.nameZh}
    </span>
  }
  const rows: Array<{left?:ElementView;right?:ElementView;differences?:string[];overlap?:number}> = pair ? [
    ...(pair.matches ?? []),
    ...(pair.unmatchedLeft ?? []).map(left => ({ left, differences: ['UNMATCHED_ELEMENT'] })),
    ...(pair.unmatchedRight ?? []).map(right => ({ right, differences: ['UNMATCHED_ELEMENT'] })),
  ] : []
  const diffs = rows.filter(row => row.differences?.length)
  const shown = (diffs.length && onlyDifferences ? diffs : rows).sort((a,b) =>
    Number(!!b.differences?.length) - Number(!!a.differences?.length) ||
    (a.left?.start16 ?? a.right?.start16 ?? 0) - (b.left?.start16 ?? b.right?.start16 ?? 0))
  const comparison = <>
    <div className="pp-line">
      <strong>{versions.length} 份已提交版本</strong>
      {versions.map(v => <span key={v.draftId} className="cmp-by">{v.userId} · {v.elements?.length} 个要素</span>)}
    </div>
    {!bound && <p className="hint">暂未取得与报告版本一致的原文，以下显示原文区间。</p>}
    {pair ? <>
      <div className="pp-line cmp-filter">
        {comparisons.length > 1 && <select value={pairIndex} onChange={e => setPairIndex(Number(e.target.value))} aria-label="选择比对双方">
          {comparisons.map((c,i) => <option key={i} value={i}>{c.leftUserId} 与 {c.rightUserId}</option>)}
        </select>}
        <strong>{diffs.length ? diffs.length + ' 处差异' : '比对一致'}</strong>
        <span className="hint">已匹配 {pair.matches?.length ?? 0} 对 · 未匹配率 {formatRate(pair.unmatchedRate)}</span>
        {!!diffs.length && <label><input type="checkbox" checked={onlyDifferences} onChange={e => setOnlyDifferences(e.target.checked)} />只看差异</label>}
      </div>
      {pair.warningCode && <p className="notice notice-warn">{pair.message || '请核对上游切分差异。'}</p>}
      <div className="cmp-table" tabIndex={0} aria-label="命题对照">
        <div className="cmp-row cmp-head"><span>裁判理由</span><span>{pair.leftUserId}</span><span>{pair.rightUserId}</span><span>比对结果</span></div>
        {shown.map(({ left,right,differences,overlap },i) => {
          const both = left && right && (left.start16 !== right.start16 || left.end16 !== right.end16)
          return <div className="cmp-row" key={i} data-diff={!!differences?.length}>
            <div className="cmp-quote">{both ? <>
              <p>{pair.leftUserId} · {quote(left)} {reference(left)}</p>
              <p>{pair.rightUserId} · {quote(right)} {reference(right)}</p>
            </> : <>{quote(left ?? right)} {!!differences?.length && reference(left ?? right)}</>}</div>
            <div data-owner={pair.leftUserId}>{tag(left)}</div>
            <div data-owner={pair.rightUserId}>{tag(right)}</div>
            <div>{differences?.length ? <strong>{differences.map(c => differencesZh[c] ?? c).join('、')}</strong> : '一致'}
              {typeof overlap === 'number' && overlap !== 1 && <small>重叠 {formatRate(overlap)}</small>}</div>
          </div>
        })}
      </div>
    </> : versions.length ? <>
      {versions.length === 1 && <p className="hint">当前仅一份提交，可直接核对原文与标签。</p>}
      {versions.map(v => <div key={v.draftId} className="cmp-table">
        {versions.length > 1 && <strong>{v.userId}</strong>}
        {v.elements?.map(el => <div className="cmp-single" key={el.elementId}>{tag(el)}<div className="cmp-quote">{quote(el)}</div></div>)}
      </div>)}
    </> : <p className="hint">暂无可见的已提交版本。</p>}
  </>
  return <div className="cmp-reading">
    {heat && bound ? <>
      <DisagreementMap map={heat} source={bound} onSelect={onSelect}
        discuss={!bound.archived && bound.state === 'PENDING_PROPOSITION_ADJUDICATION' && report.current !== false} />
      <details className="json-details"><summary>查看两两比对明细</summary>{comparison}</details>
    </> : <>
      {comparison}
      {bound && <details className="json-details"><summary>查看完整裁判理由</summary><div className="cmp-quote">{bound.reasoningText}</div></details>}
    </>}
  </div>
}

type RelationEvidence = {
  workId: string
  pRev: string
  types: Map<string,string>
  source: ReasoningContext
  quotes: Awaited<ReturnType<typeof citations>>
}

function RelationResult({ report, evidence }: { report: CompareReport; evidence?: RelationEvidence }) {
  const [pairIndex, setPairIndex] = useState(0)
  const versions = (report.versions ?? []).filter(v => Array.isArray(v.relations))
  const pairs = (report.comparisons ?? []).filter(v => Array.isArray(v.differences))
  const pair = pairs[pairIndex] ?? pairs[0]
  const differences = pair?.differences ?? []
  const bound = evidence && evidence.workId === report.workId && evidence.pRev === report.pRev
    && (!report.reportId || (report.taskId === evidence.source.taskId && report.docId === evidence.source.docId
      && report.gRev === evidence.source.gRev && report.dRev === evidence.source.dRev
      && report.cRev === evidence.source.cRev)) ? evidence : undefined
  const labels = bound ? availableLabels(bound.source) : []
  const hits = new Set(differences.flatMap(d => [...referenceIds(d.left?.signature, d.right?.signature)]))
  const names: Record<string,string> = {
    DIRECTION_OR_TARGET_MISMATCH: '方向或目标不同',
    RELATION_TYPE_MISMATCH: '关系类型不同',
    RELATION_MISSING_OR_EXTRA: '单方标注',
  }
  const presence = new Map((report.presence ?? []).flatMap(item => {
    const key = relationKey(item.signature)
    return key ? [[key, item] as const] : []
  }))
  function expression(row?: RelationRow | null) {
    if (!row) return <span className="muted">未标注该关系</span>
    const count = presence.get(relationKey(row.signature) ?? '')
    return <span title={row.relationId}>{row.expression || '暂无表达式'}
      {count?.presentVersionIds && versions.length > 2 &&
        <small>{count.presentVersionIds.length} / {versions.length} 份含此关系
          {count.majorityPresent === true ? ' · 超过半数' : count.majorityPresent === null ? ' · 平票' : ''}</small>}
    </span>
  }
  if (!versions.length) return <p className="hint">尚无可比对的关系提交。</p>
  return <div className="cmp-reading cmp-rel">
    <div className="pp-line cmp-filter">
      <b>{versions.length} 份已提交版本</b>
      {pairs.length > 1 && <select value={pairIndex} onChange={e => setPairIndex(Number(e.target.value))} aria-label="选择关系比对双方">
        {pairs.map((p,i) => <option key={i} value={i}>{p.leftUserId} 与 {p.rightUserId} · {p.differences?.length} 处差异</option>)}
      </select>}
      <strong>{!pair ? '当前仅可查阅提交内容' : differences.length ? differences.length + ' 处差异' : '两版关系一致'}</strong>
    </div>
    {pair && !!differences.length && <div className="cmp-table">
      <div className="cmp-row cmp-head"><b>{pair.leftUserId}</b><b>{pair.rightUserId}</b><b>差异</b></div>
      {differences.map((d,i) => <div className="cmp-row" data-diff="true" key={i}>
        <div data-owner={pair.leftUserId}>{expression(d.left)}</div>
        <div data-owner={pair.rightUserId}>{expression(d.right)}</div>
        <div><strong>{names[d.code ?? ''] ?? d.code ?? '待核对'}</strong></div>
      </div>)}
    </div>}
    <div className="cmp-versions">
      {versions.map((v,i) => <section key={v.draftId ?? i}>
        <strong>{v.userId} · {v.relations?.length} 条关系</strong>
        <div className="pp-line">{v.relations?.map((rel,index) => <span key={rel.relationId ?? index}
          className="cmp-by" title={rel.relationId}>{rel.expression || '暂无表达式'}</span>)}
          {!v.relations?.length && <span className="hint">未标注关系</span>}
        </div>
      </section>)}
    </div>
    {bound ? <>
      <h3 className="sub-heading">对应原句与命题类型</h3>
      <div className="cmp-table cmp-citations">
        {[...bound.quotes].sort((a,b) => Number(hits.has(b.elementId)) - Number(hits.has(a.elementId)) ||
          a.displayNo-b.displayNo).map(q => {
          const code = bound.types.get(q.elementId) ?? ''
          return <div key={q.elementId} className="cmp-single" data-diff={hits.has(q.elementId)}>
            <span className="pp-tag" data-element={elementGroup(code)}>P{q.displayNo} · {code} {labels.find(l => l.code === code)?.nameZh}</span>
            <span className="cmp-quote">{q.text}</span>
          </div>
        })}
      </div>
    </> : <p className="hint">当前未取得与报告匹配的冻结原文。可在报告详情核对命题编号。</p>}
  </div>
}

function ReportBody({ report, source, evidence, onSelect }: {
  report: CompareReport; source?: ReasoningContext; evidence?: RelationEvidence; onSelect?: (unit: number) => void
}) {
  return (
    <>
      {report.warningCode && (
        <div className="notice notice-warn">
          <strong>{report.warningCode}</strong>
          <p>{report.message || '存在上游差异提示'}</p>
        </div>
      )}
      {report.round === 'RELATION' ? (
        <RelationResult report={report} evidence={evidence} />
      ) : (
        <PropositionResult key={source?.cRev} source={source} report={report} onSelect={onSelect} />
      )}
      <details className="json-details"><summary>报告版本与技术详情</summary>
      <dl className="meta-grid">
        {report.reportId && (
          <div>
            <dt>报告 ID</dt>
            <dd>
              <code>{report.reportId}</code>
            </dd>
          </div>
        )}
        <div>
          <dt>轮次</dt>
          <dd>{report.round === 'PROPOSITION' ? '命题轮' : report.round === 'RELATION' ? '关系轮' : '—'}</dd>
        </div>
        <div>
          <dt>算法</dt>
          <dd>
            <code>{report.algorithmVersion || '—'}</code>
          </dd>
        </div>
        <div>
          <dt>版本标识</dt>
          <dd>
            dRev={report.dRev || '—'} · gRev={report.gRev || '—'} · cRev={report.cRev || '—'}{' '}
            · pRev={report.pRev ?? '—'}
          </dd>
        </div>
        {report.createdAt && (
          <div>
            <dt>创建</dt>
            <dd>
              {report.createdAt} · {report.createdBy || '—'}
            </dd>
          </div>
        )}
        {report.submissionSetDigest && (
          <div>
            <dt>提交集合摘要</dt>
            <dd>
              <code>{report.submissionSetDigest}</code>
            </dd>
          </div>
        )}
      </dl>
      </details>
      <JsonDetails value={report} label="查看比对原始数据" />
    </>
  )
}

export function CompareSectionPage({ workId }: { workId: string }) {
  const actorId = useActorId()
  const [roundChoice, setRoundChoice] = useState<CompareRound>('PROPOSITION')
  const workView = useContext(WorkContext)
  const work = workView?.work
  const rights = workView?.rights
  const canP = !!rights?.pa
  const canR = !!rights?.ra
  const canAdjudicate = canP || canR
  const round: CompareRound = canP && canR ? roundChoice : canR ? 'RELATION' : 'PROPOSITION'
  const permitted = round === 'PROPOSITION' ? canP : canR
  const atStage = work?.state === (round === 'PROPOSITION' ? 'PENDING_PROPOSITION_ADJUDICATION' : 'PENDING_RELATION_ADJUDICATION')
  const readableName = workLabel(work?.assignment)
  const [source, setSource] = useState<ReasoningContext>()
  const [evidence, setEvidence] = useState<RelationEvidence>()
  useEffect(() => {
    let active = true
    setSource(undefined)
    setEvidence(undefined)
    if (round === 'RELATION' && canR && work?.activePRev && atStage) {
      const pRev = work.activePRev
      Promise.all([
        apiRequest<ReasoningContext>('annotation/works/' + encodeURIComponent(workId) + '/reasoning-context'),
        loadFrozenSnapshot(workId, pRev),
      ]).then(async ([context, frozen]) => {
        if (!active || actorId !== getActorId() || context.workId !== workId || context.docId !== work.docId
          || context.taskId !== work.taskId || context.dRev !== work.dRev || context.gRev !== work.gRev
          || context.state !== work.state || !context.permissions?.adjudicateRelation
          || !Array.isArray(context.enabledLabelCodes)) return
        const quotes = await citations(context, frozen as Frozen & typeof frozen, pRev)
        const types = new Map(frozen.elements.map(el => [el.elementId, el.typeCode]))
        if (active && actorId === getActorId()) setEvidence({ source:context, workId, pRev, quotes, types })
      }).catch(() => { /* An unverifiable citation must never be projected onto the report. */ })
    } else if (round === 'PROPOSITION' && canP) {
      apiRequest<ReasoningContext>('annotation/works/' + encodeURIComponent(workId) + '/reasoning-context')
        .then(value => {
          if (active && actorId === getActorId() && value.workId === workId
            && value.docId === work?.docId && value.taskId === work?.taskId && value.dRev === work?.dRev
            && value.gRev === work?.gRev && value.coordinateBasis === 'REASONING_LOCAL'
            && typeof value.reasoningText === 'string' && Array.isArray(value.enabledLabelCodes)) setSource(value)
        }).catch(() => { /* The report remains readable by interval if the original is unavailable. */ })
    }
    return () => { active = false }
  }, [actorId, workId, round, canP, canR, atStage, work?.state, work?.activePRev, work?.dRev, work?.gRev, work?.docId, work?.taskId])
  const [loaded, setLoaded] = useState(false)
  const [busy, setBusy] = useState<string | null>(null)
  const [actionError, setActionError] = useState<unknown>(null)
  const [result, setResult] = useState<CompareReport | null>(null)
  const [selectedUnit, selectUnit] = useState<number>()
  const [reports, setReports] = useState<CompareReport[]>([])
  const [reportsTotal, setReportsTotal] = useState(0)
  const [reportsLoading, setReportsLoading] = useState(false)
  const [reportsError, setReportsError] = useState<unknown>(null)

  useEffect(() => {
    setLoaded(false)
    setBusy(null)
    setActionError(null)
    setResult(null)
    selectUnit(undefined)
    setReports([])
    setReportsTotal(0)
    setReportsLoading(false)
    setReportsError(null)
  }, [actorId, workId, round])

  useEffect(() => {
    if (!canAdjudicate) return
    if (canP && canR) {
      if (work?.state === 'PENDING_RELATION_ADJUDICATION') setRoundChoice('RELATION')
      else if (work?.state === 'PENDING_PROPOSITION_ADJUDICATION') setRoundChoice('PROPOSITION')
    } else {
      setRoundChoice(canR ? 'RELATION' : 'PROPOSITION')
    }
  }, [canP, canR, canAdjudicate, work?.state])

  const runCompare = async (action: 'compare' | 'save-report') => {
    const requestActor = actorId
    setBusy(action)
    setActionError(null)
    if (action === 'compare') setResult(null)
    try {
      const outcome = await submitCompareAction({ workId, round, action, requestActor })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setActionError(outcome.error)
        return
      }
      const data = outcome.data as CompareReport
      if (data.workId !== workId || (data.round && data.round !== round)) {
        setActionError(new Error('返回的比对结果与本工作项或轮次不一致。'))
        return
      }
      setResult({ ...data, round })
      if (action === 'save-report') {
        setReportsLoading(true)
        setReportsError(null)
        try {
          const listOutcome = await loadCompareReports({ workId, round, requestActor })
          if (listOutcome.kind === 'stale') {
            return
          }
          if (listOutcome.kind === 'error') {
            setReportsError(listOutcome.error)
          } else {
            const list = listOutcome.data as ReportListResponse
            setLoaded(true)
            setReports(list.reports ?? [])
            setReportsTotal(list.total ?? list.reports?.length ?? 0)
          }
        } finally {
          if (requestActor === getActorId()) {
            setReportsLoading(false)
          }
        }
      }
    } finally {
      if (requestActor === getActorId()) {
        setBusy(null)
      }
    }
  }

  const loadReports = async () => {
    const requestActor = actorId
    setBusy('reports')
    setReportsLoading(true)
    setReportsError(null)
    try {
      const outcome = await loadCompareReports({ workId, round, requestActor })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setReportsError(outcome.error)
        return
      }
      const list = outcome.data as ReportListResponse
      setLoaded(true)
      setReports(list.reports ?? [])
      setReportsTotal(list.total ?? list.reports?.length ?? 0)
    } finally {
      if (requestActor === getActorId()) {
        setBusy(null)
        setReportsLoading(false)
      }
    }
  }

  const assigned = round === 'PROPOSITION' ? work?.assignment?.current?.proposition : work?.assignment?.current?.relation
  const notSubmitted = result && (!result.reportId || result.current)
    ? assigned?.annotatorIds?.filter(id => !result.versions?.some(v => v.userId === id)) : []
  const base = `/platform/works/${encodeURIComponent(workId)}`
  if (!workView) return <LoadingLine />
  const disabled = busy !== null || workView.loading

  return (
    <div className="page cmp-page">
      <PageHeader
        title={round === 'PROPOSITION' ? '命题比对' : '关系比对'}
        subtitle={
          <>
            <Link to={base} className="text-link" data-back>
              返回工作项概览
            </Link>
            <span className="work-heading-meta">
              {readableName && <span>{readableName}</span>}
              <span title={workId}>工作项 {shortWorkId(workId)}</span>
            </span>
          </>
        }
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={workView.loading}
            onClick={workView.refresh}
          >
            刷新
          </button>
        }
      />

      <ErrorNotice error={workView.error} />
      {workView.loading && <LoadingLine />}

      {work && (
        <>
        {!canAdjudicate && <div className="notice notice-readonly">仅本轮裁定者可查看提交版本与报告。</div>}
          {canP && canR && (
            <div className="form-actions">
              <button
                type="button"
                className={round === 'PROPOSITION' ? 'btn btn-primary' : 'btn btn-secondary'}
                onClick={() => setRoundChoice('PROPOSITION')}
                disabled={disabled}
              >
                命题轮比对
              </button>
              <button
                type="button"
                className={round === 'RELATION' ? 'btn btn-primary' : 'btn btn-secondary'}
                onClick={() => setRoundChoice('RELATION')}
                disabled={disabled}
              >
                关系轮比对
              </button>
            </div>
          )}
        </>
      )}

      {canAdjudicate && <>
      {atStage && rights?.writable && <section className="panel pp-paper">
        <div className="section-head">
          <h2>核对已提交的{round === 'PROPOSITION' ? '命题' : '关系'}</h2>
          <span className="badge badge-muted">{work?.stateName}</span>
        </div>
        <div className="form-actions">
          <button
            type="button"
            className="btn btn-primary"
            disabled={disabled || !permitted || !atStage || !rights?.writable}
            onClick={() => void runCompare('compare')}
          >
            {busy === 'compare' ? '比对中…' : '查看差异'}
          </button>
          <button
            type="button"
            className="btn btn-secondary"
            disabled={disabled || !permitted || !atStage || !rights?.writable}
            onClick={() => void runCompare('save-report')}
          >
            {busy === 'save-report' ? '保存中…' : '保存正式报告'}
          </button>
          {result?.reportId ? <Link className="btn btn-primary" to={base +
            (round === 'PROPOSITION' ? '/proposition?report=' + encodeURIComponent(result.reportId)
              + (selectedUnit ? '&unit=' + selectedUnit : '') : '/relation-adjudication')}>进入裁定 →</Link>
            : <ActionHint>请先核对差异，正式报告保存后不可修改。</ActionHint>}
        </div>
        {actionError ? (
          <>
            <p className="hint">比对请求失败：</p>
            <ErrorNotice error={actionError} />
          </>
        ) : null}
        {result && (
          <div className="cmp-result">
            <div className="badge-row">
              <span className={result.reportId ? 'badge badge-ok' : 'badge badge-locked'}>{result.reportId ? '已保存的比对报告' : '只读比对结果'}</span>
              {result.current && <span className="badge badge-ok">当前有效</span>}
            </div>
            {!!notSubmitted?.length && <p className="notice notice-warn">本次比对未包含 {notSubmitted.join('、')} 的提交。可先核对已有内容。</p>}
            <ReportBody source={source} evidence={evidence} report={result} onSelect={selectUnit} />
          </div>
        )}
      </section>}

      <section className="panel pp-paper">
        <div className="section-head">
          <h2>历史比对报告</h2>
          <span className="muted">
            {loaded && <>共 {reportsTotal} 份</>}
          </span>
          <button
            type="button"
            className="btn btn-secondary"
            disabled={disabled || !permitted}
            onClick={() => void loadReports()}
          >
            {busy === 'reports' ? '加载中…' : '查看历史报告'}
          </button>
          {reportsLoading && <span className="hint">读取报告列表…</span>}
        </div>
        {reportsError ? <ErrorNotice error={reportsError} /> : null}
        {reports.length === 0 ? (
          !reportsLoading && !reportsError && loaded && <p role="status" className="muted empty-line">暂无已保存报告</p>
        ) : (
          <div className="workflow-stack">
            {reports.map((report) => (
              <details key={report.reportId} className="json-details">
                <summary>
                  {report.round === 'PROPOSITION' ? '命题轮' : report.round === 'RELATION' ? '关系轮' : '—'} ·{' '}
                  {report.current ? '当前有效' : '历史版本'} ·{' '}
                  <LocalTime value={report.createdAt}/>
                </summary>
                <ReportBody source={source} evidence={evidence} report={report} />
              </details>
            ))}
          </div>
        )}
      </section>
      </>}
    </div>
  )
}
