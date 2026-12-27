import { shortWorkId, stateLabel, workLabel } from '../platform/stages'
import { useCallback, useContext, useEffect, useMemo, useState } from 'react'
import { ApiError, apiRequest, getActorId, type ApiRequestOptions } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link, useUnsavedChanges } from '../../router'
import { WorkContext } from '../platform/workNavigation'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../platform/ui'
import {
  attachCutReason,
  canEscalateProportionDispute,
  DEMO_ORDINARY_JUDGMENT,
  evaluateCutPair,
  evaluateSingleCut,
  initialCut,
  inspectCutWarnings,
  internalCutOffsets,
  locateDocumentReasoning,
  mergeCutUnits,
  resolveWorkCutAccess,
  splitCutUnit,
  type CutReport,
  type CutUnit,
} from './inputLogic'
import './input.css'

type WorkSummary = {
  workId: string
  taskId?: string
  docId?: string
  dRev?: string
  gRev?: string
  state?: string
  etag?: string
  revision?: number
}

type ServerCutUnit = {
  ordinal: number
  interval: { start16: number; end16: number }
  text: string
  crossParagraph: boolean
  reasonCode?: string | null
  reason?: string | null
}

type ServerCutRevision = {
  cRev: string
  workId: string
  dRev: string
  gRev: string
  ownerId?: string | null
  purpose: 'PERSONAL' | 'UNIFIED'
  units: ServerCutUnit[]
  unitCount: number
  avgLength: number
  submitted: boolean
  submittedAtUtc?: string | null
}

type ServerCutVerificationSnapshot = {
  workId: string
  cutCount: number
  medianDenominator: number | null
  diffRate: number | null
  guideConsistency: number | null
  threshold: number
  outcome: string
  recommendedRoute: string
  verifyRounds: number
  recutPerformed: boolean
  proportionDisputeRaised: boolean
  disputeReason?: string | null
  independentReportIds: string[]
  adjudicatorUnifiedCut?: string | null
  adjudicatorBenchmarkCut?: string | null
}

type ServerWorkCutsPayload = {
  workId: string
  state: string
  revision: number
  etag: string
  canCut: boolean
  canAdjudicate: boolean
  documentLoaded: boolean
  reasoningText?: string | null
  myLatestCut?: ServerCutRevision | null
  cuts: ServerCutRevision[]
  unifiedCut?: ServerCutRevision | null
  verificationSnapshot?: ServerCutVerificationSnapshot | null
}

type PeerMode = 'ALIGNED_PASS' | 'DIVERGENT_FAIL' | 'ZERO_DENOMINATOR' | 'SINGLE_RESULT'
type UnifiedCutMode = 'NORMAL_PASS' | 'ALIGNMENT_ONLY' | 'DISPUTE_BENCHMARK'

function defaultReasoningText(): string {
  const located = locateDocumentReasoning('ORDINARY_JUDGMENT', DEMO_ORDINARY_JUDGMENT)
  if (located.status === 'LOCATED') {
    const { start16, end16 } = located.candidates[0]
    return DEMO_ORDINARY_JUDGMENT.slice(start16, end16)
  }
  return DEMO_ORDINARY_JUDGMENT
}

function mapServerUnits(serverUnits: ServerCutUnit[]): CutUnit[] {
  return serverUnits.map((u) => ({
    ordinal: u.ordinal,
    start16: u.interval.start16,
    end16: u.interval.end16,
    text: u.text,
    crossParagraph: u.crossParagraph,
    reason: u.reason ?? undefined,
  }))
}

function detectReasonCode(unit: CutUnit): 'TOO_LONG' | 'TOO_SHORT' | 'CROSS_PARAGRAPH' {
  const len = unit.end16 - unit.start16
  if (len > 200) return 'TOO_LONG'
  if (len < 8) return 'TOO_SHORT'
  return 'CROSS_PARAGRAPH'
}

export function buildCutWriteRequestOptions(body: unknown, workEtag?: string): ApiRequestOptions {
  return {
    method: 'POST',
    autoIdempotency: true,
    ifMatch: workEtag,
    body,
  }
}

export function WorkCutPage({
  workId,
  standalonePreview = false,
}: {
  workId: string
  standalonePreview?: boolean
}) {
  const actorId = useActorId()
  const workView = useContext(WorkContext)
  const readableName = workLabel(workView?.work?.assignment)
  const workBase = `/platform/works/${encodeURIComponent(workId)}`

  const [work, setWork] = useState<WorkSummary | null>(null)
  const [workLoading, setWorkLoading] = useState(false)
  const [workError, setWorkError] = useState<unknown>(null)

  const [reasoningText, setReasoningText] = useState<string>(defaultReasoningText)
  const [units, setUnits] = useState<CutUnit[]>(() => initialCut(defaultReasoningText()))
  const [submitted, setSubmitted] = useState(false)
  const [editError, setEditError] = useState<string | null>(null)
  const [splitInputs, setSplitInputs] = useState<Record<string, string>>({})
  const splitKey = (unit: CutUnit) => unit.start16 + '-' + unit.end16
  const hasSplitInput = units.some(unit => splitInputs[splitKey(unit)]?.trim())

  // 服务端真实切割状态
  const [documentLoaded, setDocumentLoaded] = useState(false)
  const [canCut, setCanCut] = useState(false)
  const [canAdjudicate, setCanAdjudicate] = useState(false)
  const [serverCut, setServerCut] = useState<ServerCutRevision | null>(null)
  const pendingReason = serverCut && units.find((u, i) =>
    (u.reason ?? '') !== (serverCut.units[i]?.reason ?? ''))
  const pendingCut = !submitted && (hasSplitInput || !!pendingReason)
  useUnsavedChanges(pendingCut, '还有未应用的拆分位置或未保存的保留理由，确定离开吗？', () => actorId === getActorId())
  const [serverCuts, setServerCuts] = useState<ServerCutRevision[]>([])
  const [unifiedCut, setUnifiedCut] = useState<ServerCutRevision | null>(null)
  const [serverSnapshot, setServerSnapshot] = useState<ServerCutVerificationSnapshot | null>(null)
  const [mutating, setMutating] = useState(false)
  const [unifiedMode, setUnifiedMode] = useState<UnifiedCutMode>('NORMAL_PASS')

  // 本地预览一致性比对与 P-06 颗粒度争议状态
  const [peerMode, setPeerMode] = useState<PeerMode>('ALIGNED_PASS')
  const [thresholdInput, setThresholdInput] = useState('0.1')
  const [toleranceInput, setToleranceInput] = useState('2')
  const diffThreshold = Number(thresholdInput)
  const toleranceChars = Number(toleranceInput)
  const validThreshold = /^\d*\.\d+$/.test(thresholdInput) && diffThreshold >= 0.05 && diffThreshold <= 0.3
  const validTolerance = /^\d+$/.test(toleranceInput) && toleranceChars <= 10
  const validParameters = validThreshold && validTolerance
  const [historyReports, setHistoryReports] = useState<CutReport[]>([])
  const [recutPerformed, setRecutPerformed] = useState(false)
  const [disputeReason, setDisputeReason] = useState('')
  const [verifySubmitting, setVerifySubmitting] = useState(false)
  const [verifyResult, setVerifyResult] = useState<unknown>(null)
  const [verifyError, setVerifyError] = useState<unknown>(null)

  const applyServerCuts = useCallback((payload: ServerWorkCutsPayload) => {
    setDocumentLoaded(payload.documentLoaded)
    setCanCut(payload.canCut)
    setCanAdjudicate(payload.canAdjudicate)
    setServerCuts(Array.isArray(payload.cuts) ? payload.cuts : [])
    setUnifiedCut(payload.unifiedCut ?? null)
    setServerSnapshot(payload.verificationSnapshot ?? null)
    setWork((prev) =>
      prev
        ? { ...prev, state: payload.state, revision: payload.revision, etag: payload.etag }
        : { workId: payload.workId, state: payload.state, revision: payload.revision, etag: payload.etag },
    )
    if (payload.reasoningText) {
      setReasoningText(payload.reasoningText)
    }
    if (payload.myLatestCut) {
      setServerCut(payload.myLatestCut)
      setUnits(mapServerUnits(payload.myLatestCut.units))
      setSubmitted(payload.myLatestCut.submitted)
      if (payload.myLatestCut.submitted) setSplitInputs({})
    } else {
      setServerCut(null)
      setSubmitted(false)
      if (payload.reasoningText) {
        setUnits(initialCut(payload.reasoningText))
      }
    }
  }, [])

  const reloadServerCuts = useCallback(
    async (expectedActor: string) => {
      const cutsPayload = await apiRequest<ServerWorkCutsPayload>(
        `annotation/works/${encodeURIComponent(workId)}/cuts`,
      )
      if (getActorId() !== expectedActor) return
      applyServerCuts(cutsPayload)
    },
    [workId, applyServerCuts],
  )

  // 按 workId + actorId 隔离重置本地草稿与拉取工作项摘要及切割状态，切主体/切工作项立即清旧数据、复位在途态并丢弃过期回包
  useEffect(() => {
    const requestActor = getActorId()
    setWork(null)
    setWorkLoading(false)
    setWorkError(null)
    setVerifySubmitting(false)
    setVerifyResult(null)
    setVerifyError(null)
    setMutating(false)
    if (!standalonePreview) {
      const fallback = defaultReasoningText()
      setReasoningText(fallback)
      setUnits(initialCut(fallback))
      setSubmitted(false)
      setEditError(null)
      setSplitInputs({})
      setHistoryReports([])
      setRecutPerformed(false)
      setDisputeReason('')
      setDocumentLoaded(false)
      setCanCut(false)
      setCanAdjudicate(false)
      setServerCut(null)
      setServerCuts([])
      setUnifiedCut(null)
      setServerSnapshot(null)
    }

    if (!requestActor || standalonePreview) {
      return
    }
    let cancelled = false
    setWorkLoading(true)
    Promise.all([
      apiRequest<WorkSummary>(`annotation/works/${encodeURIComponent(workId)}`),
      apiRequest<ServerWorkCutsPayload>(`annotation/works/${encodeURIComponent(workId)}/cuts`).catch(
        () => null,
      ),
    ])
      .then(([workData, cutsData]) => {
        if (cancelled || getActorId() !== requestActor) return
        setWork(workData)
        if (cutsData) {
          applyServerCuts(cutsData)
        }
      })
      .catch((err) => {
        if (cancelled || getActorId() !== requestActor) return
        setWorkError(err)
      })
      .finally(() => {
        if (!cancelled && getActorId() === requestActor) {
          setWorkLoading(false)
        }
      })

    return () => {
      cancelled = true
    }
  }, [workId, actorId, standalonePreview, applyServerCuts])

  const warnings = useMemo(() => inspectCutWarnings(units), [units])
  const warningByOrdinal = useMemo(() => {
    const map = new Map<number, string[]>()
    for (const w of warnings) {
      const list = map.get(w.ordinal) ?? []
      list.push(w.message)
      map.set(w.ordinal, list)
    }
    return map
  }, [warnings])

  const myInternalCuts = useMemo(() => internalCutOffsets(units), [units])

  const comparisonReport = useMemo<CutReport | null>(() => {
    if (!validParameters) return null
    if (peerMode === 'SINGLE_RESULT') {
      return evaluateSingleCut('rep-preview-single', myInternalCuts, diffThreshold)
    }
    if (peerMode === 'ZERO_DENOMINATOR') {
      return evaluateCutPair('rep-preview-m0', [], [], toleranceChars, diffThreshold)
    }
    if (peerMode === 'DIVERGENT_FAIL') {
      const sparsePeer = myInternalCuts.filter((_, idx) => idx % 2 === 0)
      return evaluateCutPair(
        'rep-preview-fail',
        myInternalCuts,
        sparsePeer,
        toleranceChars,
        diffThreshold,
      )
    }
    return evaluateCutPair(
      'rep-preview-pass',
      myInternalCuts,
      myInternalCuts,
      toleranceChars,
      diffThreshold,
    )
  }, [peerMode, myInternalCuts, toleranceChars, diffThreshold, validParameters])

  const canEscalate = useMemo(
    () => canEscalateProportionDispute(historyReports, recutPerformed),
    [historyReports, recutPerformed],
  )

  function syncWorkVersion(res?: { state?: string; revision?: number; etag?: string }) {
    if (!res || (res.state === undefined && res.revision === undefined && res.etag === undefined)) {
      return
    }
    setWork((prev) =>
      prev
        ? {
            ...prev,
            state: res.state ?? prev.state,
            revision: res.revision ?? prev.revision,
            etag: res.etag ?? prev.etag,
          }
        : prev,
    )
  }

  async function handleMutationError(err: unknown, requestActor: string, target: 'edit' | 'verify') {
    if (getActorId() !== requestActor) return
    if (err instanceof ApiError && err.status === 412) {
      await reloadServerCuts(requestActor).catch(() => null)
      if (getActorId() !== requestActor) return
      const hint = '工作项版本已变化，已自动刷新最新切割状态，请确认后重试。'
      if (target === 'edit') {
        setEditError(hint)
      } else {
        setVerifyError(new ApiError(412, hint, err.code, err.details))
      }
      return
    }
    if (target === 'edit') {
      setEditError(err instanceof Error ? err.message : String(err))
    } else {
      setVerifyError(err)
    }
  }

  async function handleInitServerCut() {
    const requestActor = getActorId()
    setEditError(null)
    setMutating(true)
    try {
      const res = await apiRequest<{
        cutRevision: ServerCutRevision
        revision?: number
        etag?: string
      }>(
        `annotation/works/${encodeURIComponent(workId)}/cuts/init`,
        buildCutWriteRequestOptions({}, work?.etag),
      )
      if (getActorId() !== requestActor) return
      setServerCut(res.cutRevision)
      setUnits(mapServerUnits(res.cutRevision.units))
      setSubmitted(res.cutRevision.submitted)
      syncWorkVersion(res)
      await reloadServerCuts(requestActor)
    } catch (err) {
      await handleMutationError(err, requestActor, 'edit')
    } finally {
      if (getActorId() === requestActor) setMutating(false)
    }
  }

  async function handleSplit(unit: CutUnit) {
    setEditError(null)
    if (submitted) {
      setEditError('已提交切割版只读，不得再修改；如需重切请新建重切版本。')
      return
    }
    const raw = splitInputs[splitKey(unit)]?.trim()
    const rel = raw ? Number(raw) : Math.floor((unit.end16 - unit.start16) / 2)
    if (!Number.isInteger(rel) || rel <= 0 || rel >= unit.end16 - unit.start16) {
      setEditError(`拆分位置须为 1..${unit.end16 - unit.start16 - 1} 之间的整数偏移`)
      return
    }
    if (!standalonePreview && serverCut) {
      const requestActor = getActorId()
      setMutating(true)
      try {
        const res = await apiRequest<{
          cutRevision: ServerCutRevision
          revision?: number
          etag?: string
        }>(
          `annotation/works/${encodeURIComponent(workId)}/cuts/${encodeURIComponent(serverCut.cRev)}/split`,
          buildCutWriteRequestOptions(
            { ordinal: unit.ordinal, splitOffset16: unit.start16 + rel },
            work?.etag,
          ),
        )
        if (getActorId() !== requestActor) return
        setServerCut(res.cutRevision)
        setUnits(mapServerUnits(res.cutRevision.units))
        setSplitInputs((prev) => ({ ...prev, [splitKey(unit)]: '' }))
        syncWorkVersion(res)
        await reloadServerCuts(requestActor)
      } catch (err) {
        await handleMutationError(err, requestActor, 'edit')
      } finally {
        if (getActorId() === requestActor) setMutating(false)
      }
      return
    }
    try {
      setUnits((prev) => splitCutUnit(prev, reasoningText, unit.ordinal, unit.start16 + rel))
      setSplitInputs((prev) => ({ ...prev, [splitKey(unit)]: '' }))
    } catch (err) {
      setEditError(err instanceof Error ? err.message : String(err))
    }
  }

  async function handleMergeNext(ordinal: number) {
    setEditError(null)
    if (submitted) {
      setEditError('已提交切割版只读，不得再修改。')
      return
    }
    if (!standalonePreview && serverCut) {
      const requestActor = getActorId()
      setMutating(true)
      try {
        const res = await apiRequest<{
          cutRevision: ServerCutRevision
          revision?: number
          etag?: string
        }>(
          `annotation/works/${encodeURIComponent(workId)}/cuts/${encodeURIComponent(serverCut.cRev)}/merge`,
          buildCutWriteRequestOptions(
            { fromOrdinal: ordinal, toOrdinal: ordinal + 1, reason: '合并相邻单元' },
            work?.etag,
          ),
        )
        if (getActorId() !== requestActor) return
        setServerCut(res.cutRevision)
        setUnits(mapServerUnits(res.cutRevision.units))
        syncWorkVersion(res)
        await reloadServerCuts(requestActor)
      } catch (err) {
        await handleMutationError(err, requestActor, 'edit')
      } finally {
        if (getActorId() === requestActor) setMutating(false)
      }
      return
    }
    try {
      setUnits((prev) => mergeCutUnits(prev, reasoningText, ordinal, ordinal + 1, '合并相邻单元'))
    } catch (err) {
      setEditError(err instanceof Error ? err.message : String(err))
    }
  }

  async function handleSaveServerReason(unit: CutUnit) {
    if (standalonePreview || !serverCut || !unit.reason?.trim()) return
    const requestActor = getActorId()
    setEditError(null)
    setMutating(true)
    try {
      const res = await apiRequest<{
        cutRevision: ServerCutRevision
        revision?: number
        etag?: string
      }>(
        `annotation/works/${encodeURIComponent(workId)}/cuts/${encodeURIComponent(serverCut.cRev)}/reason`,
        buildCutWriteRequestOptions(
          {
            ordinal: unit.ordinal,
            reasonCode: detectReasonCode(unit),
            reason: unit.reason.trim(),
          },
          work?.etag,
        ),
      )
      if (getActorId() !== requestActor) return
      setServerCut(res.cutRevision)
      setUnits(mapServerUnits(res.cutRevision.units))
      syncWorkVersion(res)
      await reloadServerCuts(requestActor)
    } catch (err) {
      await handleMutationError(err, requestActor, 'edit')
    } finally {
      if (getActorId() === requestActor) setMutating(false)
    }
  }

  async function handleSubmitPersonalCut() {
    if (!standalonePreview && serverCut) {
      const requestActor = getActorId()
      setEditError(null)
      setMutating(true)
      try {
        const res = await apiRequest<{
          cutRevision: ServerCutRevision
          revision?: number
          etag?: string
        }>(
          `annotation/works/${encodeURIComponent(workId)}/cuts/${encodeURIComponent(serverCut.cRev)}/submit`,
          buildCutWriteRequestOptions({}, work?.etag),
        )
        if (getActorId() !== requestActor) return
        setServerCut(res.cutRevision)
        setUnits(mapServerUnits(res.cutRevision.units))
        setSubmitted(true)
        syncWorkVersion(res)
        await reloadServerCuts(requestActor)
      } catch (err) {
        await handleMutationError(err, requestActor, 'edit')
      } finally {
        if (getActorId() === requestActor) setMutating(false)
      }
      return
    }
    setSubmitted(true)
  }

  function handleRecordRound() {
    if (!comparisonReport) return
    const roundId = `rep-round-${historyReports.length + 1}`
    const snapshot: CutReport = { ...comparisonReport, reportId: roundId }
    setHistoryReports((prev) => [...prev, snapshot])
  }

  function handleStartRecut() {
    if (!standalonePreview && documentLoaded) {
      void handleInitServerCut()
      return
    }
    setSubmitted(false)
    setRecutPerformed(true)
    setEditError(null)
  }

  async function handleServerVerifyT02() {
    if (!validParameters) return
    const requestActor = getActorId()
    setVerifySubmitting(true)
    setVerifyError(null)
    setVerifyResult(null)
    try {
      const response = await apiRequest<{
        state: string
        revision: number
        etag: string
        snapshot: ServerCutVerificationSnapshot
      }>(
        `annotation/works/${encodeURIComponent(workId)}/cuts/verify`,
        buildCutWriteRequestOptions({ toleranceChars, diffThreshold }, work?.etag),
      )
      if (getActorId() !== requestActor) return
      setVerifyResult(response)
      setServerSnapshot(response.snapshot)
      syncWorkVersion(response)
      await reloadServerCuts(requestActor)
    } catch (err) {
      await handleMutationError(err, requestActor, 'verify')
    } finally {
      if (getActorId() === requestActor) setVerifySubmitting(false)
    }
  }

  async function handleServerBuildUnified() {
    const requestActor = getActorId()
    const submittedCuts = serverCuts.filter((c) => c.purpose === 'PERSONAL' && c.submitted)
    const baseCut = submittedCuts[0]
    if (!baseCut) {
      setVerifyError(new Error('暂无已提交的个人切割版，无法生成统一切割版。'))
      return
    }
    setVerifySubmitting(true)
    setVerifyError(null)
    setVerifyResult(null)
    try {
      const response = await apiRequest<{
        state: string
        revision: number
        etag: string
        unifiedCut: ServerCutRevision
        verificationSnapshot: ServerCutVerificationSnapshot | null
      }>(
        `annotation/works/${encodeURIComponent(workId)}/cuts/unified`,
        buildCutWriteRequestOptions(
          {
            baseCutCRev: baseCut.cRev,
            sourceCRevs: submittedCuts.map((c) => c.cRev),
            principlesApplied: ['语义完整优先'],
            mode: unifiedMode,
            disputeReason: unifiedMode === 'DISPUTE_BENCHMARK' ? disputeReason.trim() : undefined,
          },
          work?.etag,
        ),
      )
      if (getActorId() !== requestActor) return
      setVerifyResult(response)
      setUnifiedCut(response.unifiedCut)
      if (response.verificationSnapshot) {
        setServerSnapshot(response.verificationSnapshot)
      }
      syncWorkVersion(response)
      await reloadServerCuts(requestActor)
    } catch (err) {
      await handleMutationError(err, requestActor, 'verify')
    } finally {
      if (getActorId() === requestActor) setVerifySubmitting(false)
    }
  }

  async function submitCutVerifyPass() {
    if (!comparisonReport) return
    const requestActor = getActorId()
    setVerifySubmitting(true)
    setVerifyError(null)
    setVerifyResult(null)
    try {
      const response = await apiRequest<WorkSummary>(
        `annotation/works/${encodeURIComponent(workId)}/cut-verify-pass`,
        buildCutWriteRequestOptions(
          {
            reportId:
              serverSnapshot?.independentReportIds?.at(-1) ?? comparisonReport.reportId,
            recommendedRoute: serverSnapshot
              ? serverSnapshot.recommendedRoute
              : canEscalate
                ? 'PASS_PROPORTION_DISPUTE'
                : comparisonReport.recommendedRoute,
            disputeReason: disputeReason.trim() || undefined,
          },
          work?.etag,
        ),
      )
      if (getActorId() !== requestActor) return
      setVerifyResult(response)
      syncWorkVersion(response)
    } catch (err) {
      await handleMutationError(err, requestActor, 'verify')
    } finally {
      if (getActorId() === requestActor) {
        setVerifySubmitting(false)
      }
    }
  }

  const avgLen =
    units.length === 0
      ? 0
      : Math.round((reasoningText.length / units.length) * 100) / 100

  const access = resolveWorkCutAccess({
    standalonePreview,
    actorId,
    loading: workLoading,
    hasError: workError !== null,
    workLoaded: work !== null,
    workState: work?.state,
  })
  const canRenderWorkspace = access.visible
  const isReadOnly = submitted || !access.editable || mutating
  const useServerMode = !standalonePreview && documentLoaded

  return (
    <div className="page" data-input-page="work-cut" data-work-id={workId}>
      <PageHeader
        title="切分对齐"
        subtitle={
          <>
            <Link to={workBase} className="text-link">
              ← 返回工作项概览
            </Link>
            <span className="work-heading-meta">
              {readableName && <span>{readableName}</span>}
              <span title={workId}>工作项 {shortWorkId(workId)}</span>
              {work?.state && <span>当前状态 {stateLabel(work.state)}</span>}
            </span>
          </>
        }
      />
      {work && <details className="json-details"><summary>技术详情</summary>
        文书版本 {work.dRev} · 指南版本 {work.gRev} · 切割版本 {serverCut?.cRev ?? '—'}
      </details>}

      {!standalonePreview && !actorId && (
        <section className="panel" data-panel="cut-locked">
          <p className="muted" style={{ margin: 0 }}>
            请先登录并确认工作项可见后，再查看与编辑切分草稿。
          </p>
        </section>
      )}
      {workLoading && <LoadingLine label="正在加载工作项摘要…" />}
      <ErrorNotice error={workError} />

      {canRenderWorkspace && (
        <div className="input-grid-2">
          <section className="panel" data-panel="cut-editor">
            {access.readOnlyReason && (
              <div className="notice" role="status" style={{ marginBottom: 10 }}>
                {access.readOnlyReason}
              </div>
            )}
            {!standalonePreview && !documentLoaded && (
              <div className="notice" role="status" style={{ marginBottom: 10 }}>
                该工作项对应的文书（{work?.docId ?? '-'} / {work?.dRev ?? '-'}
                ）尚未在输入准备页导入固定，当前展示本地演示预览；请先在「输入准备」导入文书后再初始化真实切割草稿。
              </div>
            )}
            <div className="badge-row">
              <span className="badge badge-ok">单元数：{units.length}</span>
              <span className="badge badge-muted">均长：{avgLen} 字</span>
              <span className="badge badge-muted">内部切点：{myInternalCuts.length}</span>
              <span className={`badge ${isReadOnly ? 'badge-warn' : 'badge-ok'}`}>
                {!access.editable
                  ? '阶段已关闭（只读）'
                  : submitted
                    ? '已提交（只读锁定）'
                    : useServerMode && !serverCut
                      ? '待初始化个人切割草稿'
                      : '个人草稿（可编辑）'}
              </span>
            </div>

            <div className="placeholder-actions" style={{ margin: '10px 0 14px' }}>
              {useServerMode && !serverCut && canCut && (
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={!access.editable || mutating}
                  onClick={handleInitServerCut}
                >
                  {mutating ? '初始化中…' : '初始化个人切割草稿'}
                </button>
              )}
              {!useServerMode && (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={isReadOnly}
                  onClick={() => {
                    setSplitInputs({})
                    setUnits(initialCut(reasoningText))
                    setEditError(null)
                  }}
                >
                  重置为初切 U 单元
                </button>
              )}
              {pendingCut && <span role="status" className="hint">
                {pendingReason ? '请先保存或还原保留理由。' : '请先应用或清空拆分位置，再提交。'}
              </span>}
              {!submitted ? (
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={pendingCut || !access.editable || mutating || (useServerMode && !serverCut)}
                  onClick={handleSubmitPersonalCut}
                >
                  {mutating ? '提交中…' : '提交个人切割版'}
                </button>
              ) : (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={!access.editable || mutating}
                  onClick={handleStartRecut}
                >
                  新建重切版本（标记已重切）
                </button>
              )}
            </div>

            {editError && (
              <div className="notice notice-error" role="alert" style={{ marginBottom: 10 }}>
                {editError}
              </div>
            )}

            <div className="input-cut-list">
              {units.map((unit) => {
                const len = unit.end16 - unit.start16
                const unitWarnings = warningByOrdinal.get(unit.ordinal) ?? []
                return (
                  <article
                    key={`${unit.ordinal}-${unit.start16}-${unit.end16}`}
                    className={`input-cut-card ${unitWarnings.length > 0 ? 'has-warning' : ''}`}
                    data-cut-ordinal={unit.ordinal}
                  >
                    <div className="input-cut-head">
                      <strong>
                        #{unit.ordinal} · [{unit.start16}, {unit.end16}) · {len} 字
                      </strong>
                      {unit.crossParagraph && <span className="badge badge-warn">跨段</span>}
                    </div>
                    <p className="input-cut-text">{unit.text}</p>

                    {unitWarnings.length > 0 && (
                      <ul className="detail-list" style={{ marginBottom: 8 }}>
                        {unitWarnings.map((w) => (
                          <li key={w}>{w}</li>
                        ))}
                      </ul>
                    )}

                    {!isReadOnly && (!useServerMode || serverCut !== null) && (
                      <div className="input-cut-controls">
                        <input
                          type="number"
                          min={1}
                          max={Math.max(1, len - 1)}
                          style={{ width: 96, padding: '4px 6px' }}
                          placeholder={`拆点(1..${Math.max(1, len - 1)})`}
                          aria-label={`单元 ${unit.ordinal} 拆分位置`}
                          value={splitInputs[splitKey(unit)] ?? ''}
                          onChange={(e) =>
                            setSplitInputs((prev) => ({
                              ...prev,
                              [splitKey(unit)]: e.target.value,
                            }))
                          }
                        />
                        <button
                          type="button"
                          className="btn btn-secondary"
                          disabled={len < 2 || mutating || !!pendingReason}
                          onClick={() => handleSplit(unit)}
                        >
                          拆分
                        </button>
                        {unit.ordinal < units.length && (
                          <button
                            type="button"
                            className="btn btn-ghost"
                            disabled={mutating || !!pendingReason || hasSplitInput}
                            onClick={() => handleMergeNext(unit.ordinal)}
                          >
                            与 #{unit.ordinal + 1} 合并
                          </button>
                        )}
                        {(len > 200 || len < 8 || unit.crossParagraph) && (
                          <>
                            <input
                              type="text"
                              style={{ flex: 1, minWidth: 140, padding: '4px 8px' }}
                              placeholder="填写保留理由"
                              aria-label={`单元 ${unit.ordinal} 保留理由`}
                              value={unit.reason ?? ''}
                              disabled={!!pendingReason && pendingReason !== unit}
                              onChange={(e) =>
                                setUnits((prev) =>
                                  attachCutReason(prev, unit.ordinal, e.target.value),
                                )
                              }
                            />
                            {useServerMode && serverCut && (
                              <button
                                type="button"
                                className="btn btn-ghost"
                                disabled={mutating || !unit.reason?.trim() || (!!pendingReason && pendingReason !== unit)}
                                onClick={() => handleSaveServerReason(unit)}
                              >
                                保存理由
                              </button>
                            )}
                          </>
                        )}
                      </div>
                    )}
                  </article>
                )
              })}
            </div>
          </section>

          <section className="panel" data-panel="cut-consistency">
            <h3 className="sub-heading" style={{ marginTop: 0 }}>
              切割一致性校验与颗粒度争议
            </h3>

            <div className="input-field-row">
              {!useServerMode && (
                <div className="input-field">
                  <label htmlFor="peer-mode">对照切割场景</label>
                  <select
                    id="peer-mode"
                    value={peerMode}
                    onChange={(e) => setPeerMode(e.target.value as PeerMode)}
                  >
                    <option value="ALIGNED_PASS">双人一致达标</option>
                    <option value="DIVERGENT_FAIL">双人差异超阈值</option>
                    <option value="ZERO_DENOMINATOR">多份零分母 m=0</option>
                    <option value="SINGLE_RESULT">单份合法切割</option>
                  </select>
                </div>
              )}
              <div className="input-field">
                <label htmlFor="diff-threshold">差异率阈值（0.05~0.30）</label>
                <input
                  id="diff-threshold"
                  inputMode="decimal"
                  value={thresholdInput}
                  onChange={(e) => setThresholdInput(e.target.value)}
                  aria-invalid={!validThreshold}
                  aria-describedby={!validThreshold ? 'threshold-error' : undefined}
                />
                {!validThreshold && <small id="threshold-error">请输入 0.05 到 0.30 之间的小数。</small>}
              </div>
              <div className="input-field">
                <label htmlFor="cut-tolerance">容差（0~10 代码单元）</label>
                <input
                  id="cut-tolerance"
                  inputMode="numeric"
                  value={toleranceInput}
                  onChange={(e) => setToleranceInput(e.target.value)}
                  aria-invalid={!validTolerance}
                  aria-describedby={!validTolerance ? 'tolerance-error' : undefined}
                />
                {!validTolerance && <small id="tolerance-error">请输入 0 到 10 之间的整数。</small>}
              </div>
              {useServerMode && (
                <div className="input-field">
                  <label htmlFor="unified-mode">统一切割版模式</label>
                  <select
                    id="unified-mode"
                    value={unifiedMode}
                    onChange={(e) => setUnifiedMode(e.target.value as UnifiedCutMode)}
                  >
                    <option value="NORMAL_PASS">常规校验通过</option>
                    <option value="ALIGNMENT_ONLY">对齐参考统一版</option>
                    <option value="DISPUTE_BENCHMARK">颗粒度争议基准</option>
                  </select>
                </div>
              )}
            </div>

            {useServerMode ? (
              <div className="input-metrics">
                <div className="input-metric-card">
                  <div className="input-metric-label">可见已提交个人版</div>
                  <div className="input-metric-value">
                    {serverCuts.filter((c) => c.purpose === 'PERSONAL' && c.submitted).length} 份
                  </div>
                </div>
                <div className="input-metric-card">
                  <div className="input-metric-label">差异率</div>
                  <div className="input-metric-value">
                    {serverSnapshot
                      ? serverSnapshot.diffRate === null
                        ? 'N/A（m=0）'
                        : `${(serverSnapshot.diffRate * 100).toFixed(2)}%`
                      : '待执行 一致性校验'}
                  </div>
                </div>
                <div className="input-metric-card">
                  <div className="input-metric-label">建议路径 / 轮次</div>
                  <div className="input-metric-value">
                    {serverSnapshot
                      ? `${serverSnapshot.recommendedRoute}（第 ${serverSnapshot.verifyRounds} 轮）`
                      : '未校验'}
                  </div>
                </div>
                <div className="input-metric-card">
                  <div className="input-metric-label">统一切割版</div>
                  <div className="input-metric-value">{unifiedCut?.cRev ?? '未生成'}</div>
                </div>
              </div>
            ) : (
              comparisonReport && <>
                <div className="input-metrics">
                  <div className="input-metric-card">
                    <div className="input-metric-label">差异率</div>
                    <div className="input-metric-value">
                      {comparisonReport.diffRate === null
                        ? 'N/A（m=0）'
                        : `${(comparisonReport.diffRate * 100).toFixed(2)}%`}
                    </div>
                  </div>
                  <div className="input-metric-card">
                    <div className="input-metric-label">指南双人一致率（人工参考）</div>
                    <div className="input-metric-value">
                      {comparisonReport.guideConsistency === null
                        ? 'N/A'
                        : `${(comparisonReport.guideConsistency * 100).toFixed(2)}%`}
                    </div>
                  </div>
                  <div className="input-metric-card">
                    <div className="input-metric-label">判定结果 / 建议路径</div>
                    <div className="input-metric-value">{comparisonReport.recommendedRoute}</div>
                  </div>
                  <div className="input-metric-card">
                    <div className="input-metric-label">有效超阈值轮次</div>
                    <div className="input-metric-value">
                      {
                        historyReports.filter(
                          (r) =>
                            !r.singleResult &&
                            r.medianBoundaryCount > 0 &&
                            r.diffRate !== null &&
                            r.diffRate > r.threshold,
                        ).length
                      }{' '}
                      / ≥2（已重切：{recutPerformed ? '是' : '否'}）
                    </div>
                  </div>
                </div>
                <p className="muted">{comparisonReport.note}</p>
                <div className="placeholder-actions" style={{ margin: '10px 0' }}>
                  <button type="button" className="btn btn-secondary" onClick={handleRecordRound}>
                    登记本轮独立校验报告（已记 {historyReports.length} 轮）
                  </button>
                </div>
              </>
            )}

            <div className="input-field" style={{ marginTop: 10 }}>
              <label htmlFor="dispute-reason">
                颗粒度争议升级原因（满足 ≥2 轮独立有效 m&gt;0 报告 + 已重切时启用）
              </label>
              <input
                id="dispute-reason"
                disabled={!useServerMode && !canEscalate}
                placeholder={
                  useServerMode || canEscalate
                    ? '填写争议升级原因以确认基准切割'
                    : '尚未满足 争议升级条件'
                }
                value={disputeReason}
                onChange={(e) => setDisputeReason(e.target.value)}
              />
            </div>

            <div className="placeholder-actions" style={{ marginTop: 12 }}>
              {useServerMode && canAdjudicate && (
                <>
                  <button
                    type="button"
                    className="btn btn-secondary"
                    disabled={!access.editable || verifySubmitting || !validParameters}
                    onClick={handleServerVerifyT02}
                  >
                    {verifySubmitting ? '校验中…' : '1. 发起一致性校验'}
                  </button>
                  <button
                    type="button"
                    className="btn btn-secondary"
                    disabled={!access.editable || verifySubmitting}
                    onClick={handleServerBuildUnified}
                  >
                    {verifySubmitting ? '生成中…' : '2. 生成统一切割版'}
                  </button>
                </>
              )}
              <button
                type="button"
                className="btn btn-primary"
                disabled={
                  !access.editable ||
                  verifySubmitting ||
                  !comparisonReport ||
                  (!useServerMode &&
                    comparisonReport.outcome !== 'PASS' &&
                    (!canEscalate || !disputeReason.trim()))
                }
                onClick={submitCutVerifyPass}
              >
                {verifySubmitting
                  ? '提交中…'
                  : '请求切割校验放行'}
              </button>
            </div>

            <ErrorNotice error={verifyError} />
            {verifyResult !== null && (
              <JsonDetails value={verifyResult} label="查看切割校验/放行接口回执" />
            )}
          </section>
        </div>
      )}
    </div>
  )
}
