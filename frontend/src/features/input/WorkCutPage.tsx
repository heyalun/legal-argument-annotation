import { useActionTarget } from '../platform/ActionFeedback'
import { ActionHint } from '../platform/ActionHint'
import { shortWorkId, stateLabel, workLabel } from '../platform/stages'
import { useCallback, useLayoutEffect, useRef, useContext, useEffect, useMemo, useState } from 'react'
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
import './cut-review.css'
import { confirmAction } from '../platform/confirm'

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
  sourceCRevs?: string[]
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
  latestReport?: { reportId: string; toleranceChars: number }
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

// A shared end offset closes a comparison block. Keep unmatched splits inside it.
function compareCuts(versions: ServerCutRevision[]) {
  if (!versions.length) return []
  const ends = versions.map(v => new Set(v.units.map(u => u.interval.end16)))
  const shared = [...ends[0]].filter(end => ends.every(group => group.has(end)))
  const cursor = versions.map(() => 0)
  return shared.map(end => {
    const rows = versions.map((v, i) => {
      const start = cursor[i]
      while (cursor[i] < v.units.length && v.units[cursor[i]].interval.end16 <= end) cursor[i]++
      return v.units.slice(start, cursor[i])
    })
    return { end, rows, different: rows.some(row => row.length !== 1) }
  })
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

type CutChoice = { key: string; points: number[]; hint?: string }
const splitKey = (unit: CutUnit) => unit.start16 + '-' + unit.end16

// Textarea selections count CRLF as one character. Server offsets use the original UTF-16 text.
function chooseCut(unit: CutUnit, source: HTMLTextAreaElement): CutChoice {
  const key = splitKey(unit)
  const offsets = [0]
  for (let i = 0; i < unit.text.length; i++) {
    if (unit.text[i] === '\r' && unit.text[i + 1] === '\n') i++
    offsets.push(i + 1)
  }
  const points = [...new Set([offsets[source.selectionStart], offsets[source.selectionEnd]])]
    .filter(n => n > 0 && n < unit.text.length)
  if (!points.length) return { key, points, hint: '这里已经是单元边界，请在文字中间点选或拖选。' }
  const edges = [0, ...points, unit.text.length]
  if (points.some(n => /[\uD800-\uDBFF]/.test(unit.text[n-1]) && /[\uDC00-\uDFFF]/.test(unit.text[n]))) {
    return { key, points: [], hint: '请在完整字符之间选择切点。' }
  }
  if (edges.slice(1).some((end,i) => !unit.text.slice(edges[i],end).trim())) {
    return { key, points: [], hint: '切分后不能只剩空白，请调整选区。' }
  }
  return { key, points }
}

function CutSource({unit, onPick, onClear}: {
  unit: CutUnit; onPick: (choice: CutChoice) => void; onClear: () => void
}) {
  const ref = useRef<HTMLTextAreaElement>(null)
  useLayoutEffect(() => {
    const el = ref.current
    if (!el || CSS.supports('field-sizing', 'content')) return
    const fit = () => { el.style.height = 'auto'; el.style.height = el.scrollHeight + 2 + 'px' }
    fit()
    window.addEventListener('resize', fit)
    return () => window.removeEventListener('resize', fit)
  }, [unit.text])
  return <textarea ref={ref} rows={1} readOnly spellCheck={false} className="cut-source"
    aria-label={'分句 ' + unit.ordinal + ' 原文，点击字间或拖选文字切分'}
    value={unit.text}
    onClick={event => onPick(chooseCut(unit, event.currentTarget))}
    onSelect={event => {
      const el = event.currentTarget
      if (el.selectionStart !== el.selectionEnd) onPick(chooseCut(unit, el))
    }}
    onKeyUp={event => {
      if (event.key === 'Escape') { event.currentTarget.blur(); onClear() }
      else if (['ArrowLeft','ArrowRight','ArrowUp','ArrowDown','Home','End','Enter'].includes(event.key))
        onPick(chooseCut(unit, event.currentTarget))
    }} />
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
  const actionTarget = useActionTarget()
  const verifyTarget = useActionTarget()
  const [editError, setEditError] = useState<string | null>(null)
  const [choice, setChoice] = useState<CutChoice | null>(null)
  const [cutNotice, setCutNotice] = useState<{start: number; text: string; error?: boolean} | null>(null)
  const hasSplitInput = !!choice?.points.length && units.some(unit => choice.key === splitKey(unit))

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
  const [baseId, setBaseId] = useState('')
  const [differencesOnly, setDifferencesOnly] = useState(false)
  const [action, setAction] = useState('')
  const [regenerate, setRegenerate] = useState(false)
  const versions = useMemo(() => {
    const latest = new Map<string, ServerCutRevision>()
    for (const cut of serverCuts) {
      if (cut.purpose !== 'PERSONAL' || !cut.submitted) continue
      const key = cut.ownerId || cut.cRev
      const old = latest.get(key)
      if (!old || (old.submittedAtUtc ?? '') <= (cut.submittedAtUtc ?? '')) latest.set(key, cut)
    }
    return [...latest.values()]
  }, [serverCuts])
  // The server stores all source revisions, not the identity of the selected base.
  const matching = unifiedCut && versions.find(v => v.units.length === unifiedCut.units.length &&
    v.units.every((unit, i) => unit.interval.end16 === unifiedCut.units[i].interval.end16 &&
      unit.interval.start16 === unifiedCut.units[i].interval.start16))
  const base = versions.find(c => c.cRev === baseId) ?? matching ?? versions[0]
  const blocks = useMemo(() => compareCuts(versions), [versions])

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
    if (payload.verificationSnapshot) {
      setThresholdInput(String(payload.verificationSnapshot.threshold))
      setToleranceInput(String(payload.verificationSnapshot.latestReport?.toleranceChars ?? 2))
    }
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
      if (payload.myLatestCut.submitted) setChoice(null)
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
    setChoice(null)
    setCutNotice(null)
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
      setChoice(null)
      setHistoryReports([])
      setRecutPerformed(false)
      setDisputeReason('')
      setBaseId('')
      setDifferencesOnly(false)
      setAction('')
      setRegenerate(false)
      setThresholdInput('0.1')
      setToleranceInput('2')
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
    if (!choice || choice.key !== splitKey(unit) || !choice.points.length ||
        submitted || mutating || pendingReason || !access.editable) return
    const points = [...choice.points].reverse()
    const requestActor = getActorId()
    setEditError(null)
    setCutNotice(null)
    if (!useServerMode) {
      try {
        const next = points.reduce((list, n) =>
          splitCutUnit(list, reasoningText, unit.ordinal, unit.start16 + n), units)
        setUnits(next)
        setChoice(null)
        setCutNotice({ start: unit.start16, text: '已拆为 ' + (points.length + 1) + ' 段（本地预览）' })
      } catch (err) {
        setEditError(err instanceof Error ? err.message : String(err))
      }
      return
    }
    if (!serverCut || !canCut) return
    let current = serverCut
    let etag = work?.etag
    let applied = 0
    setMutating(true)
    try {
      // Split right to left so the remaining cut belongs to the same original unit.
      for (const point of points) {
        const left = current.units.find(u => u.interval.start16 === unit.start16)
        if (!left || !etag || left.interval.end16 <= unit.start16 + point)
          throw new Error('草稿已变化，请刷新后重新选择。')
        const res = await apiRequest<{ cutRevision: ServerCutRevision; revision?: number; etag?: string }>(
          `annotation/works/${encodeURIComponent(workId)}/cuts/${encodeURIComponent(current.cRev)}/split`,
          buildCutWriteRequestOptions({ ordinal: left.ordinal, splitOffset16: unit.start16 + point }, etag),
        )
        if (getActorId() !== requestActor) return
        applied++
        current = res.cutRevision
        etag = res.etag
        setServerCut(current)
        setUnits(mapServerUnits(current.units))
        syncWorkVersion(res)
        setChoice(null)
      }
      setCutNotice({ start: unit.start16, text: '已拆为 ' + (points.length + 1) + ' 段，已保存到个人草稿。' })
      await reloadServerCuts(requestActor)
    } catch (err) {
      if (getActorId() !== requestActor) return
      if (!applied) await handleMutationError(err, requestActor, 'edit')
      else {
        await reloadServerCuts(requestActor).catch(() => null)
        if (getActorId() === requestActor) setCutNotice({ start: unit.start16, error: true,
          text: (applied < points.length ? '右侧切点已保存，请核对左侧切点后重试。' : '拆分已保存，刷新失败。') +
            (err instanceof Error ? err.message : String(err)) })
      }
    } finally {
      if (getActorId() === requestActor) setMutating(false)
    }
  }

  async function handleMergeNext(ordinal: number) {
    setCutNotice(null)
    setChoice(null)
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
      setRegenerate(true)
      syncWorkVersion(response)
      await reloadServerCuts(requestActor)
    } catch (err) {
      await handleMutationError(err, requestActor, 'verify')
    } finally {
      if (getActorId() === requestActor) setVerifySubmitting(false)
    }
  }

  async function handleServerBuildUnified(unifiedMode: UnifiedCutMode) {
    const requestActor = getActorId()
    const submittedCuts = versions
    const baseCut = base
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
      if (unifiedMode !== 'ALIGNMENT_ONLY') {
        setUnifiedCut(response.unifiedCut)
        setRegenerate(false)
      }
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
              serverSnapshot?.latestReport?.reportId ?? serverSnapshot?.independentReportIds?.at(-1) ?? comparisonReport.reportId,
            recommendedRoute: serverSnapshot
              ? serverSnapshot.recommendedRoute
              : canEscalate
                ? 'PASS_PROPORTION_DISPUTE'
                : comparisonReport.recommendedRoute,
            disputeReason: serverSnapshot?.proportionDisputeRaised ? serverSnapshot.disputeReason : !useServerMode ? disputeReason.trim() || undefined : undefined,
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
  const review = useServerMode && canAdjudicate
  const snapshot = serverSnapshot
  const aligning = work?.state === 'CUT_ALIGNING'
  const verifying = work?.state === 'CUT_VERIFYING'
  const passed = snapshot?.outcome === 'PASS'
  const changed = !!snapshot && (snapshot.threshold !== diffThreshold ||
    (snapshot.latestReport?.toleranceChars ?? 2) !== toleranceChars || snapshot.cutCount !== versions.length)
  const blocked = verifySubmitting || !access.editable || !versions.length || !validParameters
  const benchmark = aligning && !!snapshot?.recutPerformed && snapshot.verifyRounds >= 2 && !passed
  const outdated = regenerate || (!!unifiedCut && (!matching ||
    (!!unifiedCut.sourceCRevs?.length && versions.some(v => !unifiedCut.sourceCRevs?.includes(v.cRev)))))
  const ready = !!unifiedCut && !outdated && !changed &&
    ((verifying && passed) || (aligning && snapshot?.adjudicatorBenchmarkCut === unifiedCut.cRev))
  const differences = blocks.filter(b => b.different).length
  const needsAlignment = verifying && snapshot && !passed && !changed && snapshot.medianDenominator !== 0
  const canBuild = !blocked && !!snapshot && !changed && ((passed && verifying) || aligning)
  const step = !access.editable ? 4 : ready ? 3 : canBuild ? 2 : 1
  const running = (name: string) => verifySubmitting && action === name
  async function decide(returnForAlignment: boolean) {
    if (!await confirmAction(returnForAlignment
      ? '本次差异超出阈值，工作项将转入切分待对齐阶段。'
      : '将使用当前统一版的 ' + unifiedCut?.units.length + ' 个单元进入命题标注，之后无法在此修改切分。', {
        title: returnForAlignment ? '转入切分对齐' : '确认统一切分',
        confirmLabel: returnForAlignment ? '转入对齐' : '确认放行'
      })) return
    setAction(returnForAlignment ? 'align' : 'pass')
    await submitCutVerifyPass()
  }

  const canPick = !isReadOnly && (!useServerMode || (canCut && !!serverCut))

  return (
    <div className="page" data-input-page="work-cut" data-work-id={workId}>
      <PageHeader
        title={review ? '切分审核' : '切分对齐'}
        subtitle={
          <>
            <Link to={workBase} className="text-link" data-back>
              返回工作项概览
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
          <p className="notice action-required" style={{ margin: 0 }}>
            请先登录并确认工作项可见后，再查看与编辑切分草稿。
          </p>
        </section>
      )}
      {workLoading && <LoadingLine label="正在加载工作项摘要…" />}
      <ErrorNotice error={workError} />

      {canRenderWorkspace && review && <div className="cut-review">
        <section className="panel cr-doc">
          <div className="cr-head">
            <h2>原文对照</h2>
            <span>{versions.length} 份提交 · {differences} 处差异</span>
            {!!differences && <button className="btn btn-secondary" aria-pressed={differencesOnly}
              onClick={() => setDifferencesOnly(!differencesOnly)}>{differencesOnly ? '查看全部' : '只看差异'}</button>}
          </div>
          <p className={versions.length ? 'next-step-note' : 'notice notice-info'}>{!versions.length ? '等待标注员提交个人切分。' : versions.length === 1
            ? '当前只有一份提交，请核对原文和切分位置。'
            : differences ? '不同的切分按账号分别列出，竖线标出切点。这里按实际位置对照，校验另计容差。'
            : '各版本的切点完全一致，相同内容只展示一次。'}</p>
          <div className="cr-scroll" tabIndex={0} aria-label="逐段对照">
            {blocks.map(({rows,end,different}, index) => differencesOnly && differences > 0 && !different ? null :
              <article key={end} className={different ? 'cr-diff' : ''}>
                <strong>{different ? '差异段 ' : '段落 '}{index + 1}</strong>
                {different ? rows.map((row,i) => <div key={versions[i].cRev} className="cr-version">
                  <b>{versions[i].ownerId} {access.editable && versions[i] === base && ' · 当前基准'}</b>
                  <p>{row.map((u,j) => <span key={u.ordinal}>{j > 0 && <i aria-label="切点">│</i>}{u.text}</span>)}</p>
                </div>) : <p>{rows[0][0].text}</p>}
                {rows.map((row,i) => row.map(u => u.reason && <small key={i+'-'+u.ordinal}>{versions[i].ownerId} · {u.reason}</small>))}
              </article>)}
          </div>
        </section>
        <section className="panel cr-review" data-panel="cut-consistency" aria-label="切分审核流程">
          <section data-current={step === 1}>
            <div className="cr-head"><b>1</b><h3>一致性校验</h3>
              <span className={'badge '+(!snapshot ? 'badge-muted' : passed && !changed ? 'badge-ok' : 'badge-attention')} role="status">
                {!snapshot ? '待校验' : changed ? '请重新校验' : passed ? '校验通过' : '未通过'}
              </span>
            </div>
            <p>{snapshot ? '差异率 '+(snapshot.diffRate == null ? '无法计算' : (snapshot.diffRate*100).toFixed(2)+'%')+
              '　阈值 '+Math.round(snapshot.threshold*100)+'%　容差 '+(snapshot.latestReport?.toleranceChars ?? 2)+' 字符单位'
              : '校验已提交的切分版本，检查切点是否一致。'}</p>
            {access.editable && <details open={!snapshot || undefined}>
              <summary>校验设置{snapshot && '与重新校验'}</summary>
              <div className="cr-fields">
                <label>差异率阈值（0.05–0.30）<input disabled={verifySubmitting} value={thresholdInput} inputMode="decimal" onChange={e => setThresholdInput(e.target.value)}/></label>
                <label>容差（0–10 个代码单元）<input disabled={verifySubmitting} value={toleranceInput} inputMode="numeric" onChange={e => setToleranceInput(e.target.value)}/></label>
              </div>
              {!validParameters && <p role="alert" className="notice notice-error">阈值需为范围内的小数，容差需为范围内的整数。</p>}
              <button type="button" className="btn btn-secondary" disabled={blocked} onClickCapture={verifyTarget.capture}
                onClick={() => {setAction('verify'); void handleServerVerifyT02()}}>{running('verify') ? '正在校验…' : snapshot ? '重新校验' : '发起一致性校验'}</button>
            </details>}
            {snapshot && !passed && !changed && access.editable && <p className="notice notice-warn">{snapshot.medianDenominator === 0 ? '没有有效切点，请补齐切分后重新校验。' :
              aligning ? '请对照差异，生成参考版供重切后重新校验。' : '差异超出阈值，请转入对齐，暂不能放行。'}</p>}
            {needsAlignment && <button className="btn btn-primary" disabled={blocked} onClickCapture={verifyTarget.capture} onClick={() => decide(true)}>转入切分对齐</button>}
          </section>
          <section data-current={step === 2}>
            <div className="cr-head"><b>2</b><h3>确定统一版本</h3>
              {unifiedCut && <span className={outdated && access.editable ? 'badge badge-attention' : 'badge badge-ok'}>{outdated && access.editable ? '需重新生成' : '已生成'}</span>}
            </div>
            {access.editable && base && <>
              <p>{ready ? '下方统一版已生成。切换基准后，需重新生成才能放行。' : '选择一份已提交的切分作为基准，保留该版本的全部切点。'}</p>
              <div className="cr-choices">{versions.map(c => <label key={c.cRev}>
                <input type="radio" name="cut-base" checked={c === base} disabled={verifySubmitting} onChange={() => {setBaseId(c.cRev);setRegenerate(true);setVerifyResult(null);setVerifyError(null)}}/>
                {c.ownerId}<small>{c.units.length} 单元</small>
              </label>)}</div>
              <details><summary>预览所选基准 · {base.ownerId}</summary><ol>{base.units.map(u => <li key={u.ordinal}>{u.text}</li>)}</ol></details>
              {!ready && <button className="btn btn-primary" disabled={!canBuild} onClickCapture={verifyTarget.capture}
                onClick={() => {setAction('build'); void handleServerBuildUnified(aligning ? 'ALIGNMENT_ONLY' : 'NORMAL_PASS')}}>
                {running('build') ? '生成中…' : aligning ? '生成对齐参考版' : unifiedCut ? '重新生成统一版' : '生成统一切分版'}</button>}
              {aligning && snapshot?.adjudicatorUnifiedCut && <p role="status" className="notice notice-info">已生成对齐参考版，仍需重切或处理争议。</p>}
              {benchmark && !ready && <details><summary>升级颗粒度争议</summary>
                <label>升级原因<input value={disputeReason} onChange={e => setDisputeReason(e.target.value)}/></label>
                <button className="btn btn-secondary" disabled={!canBuild || !disputeReason.trim()} onClickCapture={verifyTarget.capture}
                  onClick={() => {setAction('benchmark'); void handleServerBuildUnified('DISPUTE_BENCHMARK')}}>确认争议基准</button>
              </details>}
            </>}
            {unifiedCut && <details open={!!ready || undefined}><summary>{outdated && access.editable ? '原统一版' : '统一切分版'} · {unifiedCut.units.length} 单元</summary>
              <ol>{unifiedCut.units.map(u => <li key={u.ordinal}>{u.text}</li>)}</ol></details>}
          </section>
          <section data-current={step === 3}>
            <div className="cr-head"><b>3</b><h3>确认放行</h3></div>
            {!access.editable ? <ActionHint state="readonly">当前为「{stateLabel(work?.state ?? '')}」，切分记录只读</ActionHint> :
              ready ? <ActionHint state="info">请核对统一版。放行后，标注员将按这个版本开始命题标注。</ActionHint> :
              <p className="next-step-note">生成并核对统一版后，才能进入命题标注。</p>}
            {access.editable && <button className="btn btn-primary" disabled={!ready || blocked} onClickCapture={verifyTarget.capture}
              onClick={() => decide(false)}>{running('pass') ? '正在放行…' : '确认并进入命题标注'}</button>}
          </section>
          <ErrorNotice target={verifyTarget} error={verifyError}/>
          {verifyResult != null && <JsonDetails value={verifyResult} label="查看操作回执"/>}
        </section>
      </div>}

      {canRenderWorkspace && (!review || (canCut && !submitted && (work?.state === "PENDING_CUT" || aligning))) && (
        <div className="input-grid-2">
          <section className="panel" data-panel="cut-editor">
            {access.readOnlyReason && (
              <div className="notice notice-readonly" role="status" style={{ marginBottom: 10 }}>
                当前为「{stateLabel(work?.state ?? '')}」，切分记录只读。
              </div>
            )}
            {!standalonePreview && !documentLoaded && (
              <div className="notice action-required" role="status" style={{ marginBottom: 10 }}>
                该工作项对应的文书（{work?.docId ?? '-'} / {work?.dRev ?? '-'}
                ）尚未在输入准备页导入固定，当前展示本地演示预览；请先在「输入准备」导入文书后再初始化真实切割草稿。
              </div>
            )}
            <div className="badge-row">
              <span className="badge badge-ok">单元数：{units.length}</span>
              <span className="badge badge-muted">均长：{avgLen} 字</span>
              <span className="badge badge-muted">内部切点：{myInternalCuts.length}</span>
              {access.editable && <span className={submitted ? 'badge badge-locked' : mutating ? 'badge badge-muted' : 'badge badge-ok'}>
                {submitted ? '已提交 · 只读' : mutating ? '处理中…' : useServerMode && !serverCut
                  ? '尚未开始切分' : '个人草稿（可编辑）'}
              </span>}
            </div>

            <div className="placeholder-actions" style={{ margin: '10px 0 14px' }}>
              {useServerMode && !serverCut && canCut && (
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={!access.editable || mutating}
                  onClickCapture={actionTarget.capture} onClick={handleInitServerCut}
                >
                  {mutating ? '正在创建草稿…' : '开始切分'}
                </button>
              )}
              {!useServerMode && (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={isReadOnly}
                  onClick={() => {
                    setChoice(null)
                    setCutNotice(null)
                    setUnits(initialCut(reasoningText))
                    setEditError(null)
                  }}
                >
                  重置为初切 U 单元
                </button>
              )}
              {pendingCut && <ActionHint>
                {pendingReason ? '请先保存或还原保留理由' : '请先确认拆分或取消选择'}
              </ActionHint>}
              {(!useServerMode || (canCut && serverCut)) && (!submitted ? (
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={pendingCut || !access.editable || mutating}
                  onClickCapture={actionTarget.capture} onClick={handleSubmitPersonalCut}
                >
                  {mutating ? '提交中…' : '提交个人切割版'}
                </button>
              ) : (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={!access.editable || mutating}
                  onClickCapture={actionTarget.capture} onClick={handleStartRecut}
                >
                  新建重切版本（标记已重切）
                </button>
              ))}
            </div>

            <ErrorNotice target={actionTarget} error={editError} />

            {canPick && <div className="cut-guide">
              <strong>原文切分</strong>
              <span>点击字间设置切点，或拖选一段文字单独成段。预览后确认拆分。</span>
              <span>跨单元切分时，先合并相邻单元。</span>
            </div>}
            <div className="input-cut-list cut-reading">
              {units.map((unit) => {
                const len = unit.end16 - unit.start16
                const active = choice?.key === splitKey(unit) ? choice : null
                const unitWarnings = warningByOrdinal.get(unit.ordinal) ?? []
                return (
                  <article
                    key={`${unit.ordinal}-${unit.start16}-${unit.end16}`}
                    data-active={!!active}
                    className={`input-cut-card ${unitWarnings.length > 0 ? 'has-warning' : ''}`}
                    data-cut-ordinal={unit.ordinal}
                  >
                    <div className="input-cut-head">
                      <strong>
                        <span title={`[${unit.start16}, ${unit.end16})`}>单元 {unit.ordinal}</span> <small>{len} 字</small>
                      </strong>
                      {unit.crossParagraph && <span className="badge badge-warn">跨段</span>}
                    </div>
                    {canPick ? <CutSource unit={unit} onPick={next => {
                      setChoice(next)
                      setCutNotice(null)
                      setEditError(null)
                    }} onClear={() => setChoice(null)} /> : <p className="input-cut-text">{unit.text}</p>}
                    {active?.hint && <p className="notice action-required" role="status">{active.hint}</p>}
                    {active && active.points.length > 0 && (
                      <div className="cut-preview" role="status">
                        <strong>切分预览 · {active.points.length + 1} 段</strong>
                        <div>{[...active.points, unit.text.length].map((end, i) =>
                          <span key={end}>{unit.text.slice(i === 0 ? 0 : active.points[i - 1], end)}</span>)}</div>
                      </div>
                    )}
                    {cutNotice?.start === unit.start16 && <p className={cutNotice.error ? 'notice notice-error' : 'notice notice-ok'}
                      role={cutNotice.error ? 'alert' : 'status'}>{cutNotice.text}</p>}

                    {unitWarnings.length > 0 && (
                      <ul className="detail-list notice notice-warn" style={{ marginBottom: 8 }}>
                        {unitWarnings.map((w) => (
                          <li key={w}>{w}</li>
                        ))}
                      </ul>
                    )}

                    {canPick && (
                      <div className="input-cut-controls">
                        {active && <>
                          {active.points.length > 0 && <button type="button" className="btn btn-primary"
                            disabled={mutating || !!pendingReason}
                            onClickCapture={actionTarget.capture} onClick={() => handleSplit(unit)}>
                            确认拆分
                          </button>}
                          <button type="button" className="btn btn-ghost"
                            onClick={() => { setChoice(null); setEditError(null) }}>取消选择</button>
                        </>}
                        {unit.ordinal < units.length && (
                          <button
                            type="button"
                            className="btn btn-ghost"
                            disabled={mutating || !!pendingReason || hasSplitInput}
                            onClickCapture={actionTarget.capture} onClick={() => handleMergeNext(unit.ordinal)}
                          >
                            与下一单元合并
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
                                onClickCapture={actionTarget.capture} onClick={() => handleSaveServerReason(unit)}
                              >
                                保存理由
                              </button>
                            )}
                            {pendingReason === unit && !mutating && <span className="badge badge-attention" role="status">保留理由未保存</span>}
                          </>
                        )}
                      </div>
                    )}
                  </article>
                )
              })}
            </div>
          </section>

          {!useServerMode && <section className="panel" data-panel="cut-consistency">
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
            </div>
            {(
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
                  <button type="button" className="btn btn-secondary" onClickCapture={verifyTarget.capture} onClick={handleRecordRound}>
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
                onClickCapture={verifyTarget.capture} onClick={submitCutVerifyPass}
              >
                {verifySubmitting
                  ? '提交中…'
                  : '3. 确认切割并进入命题标注'}
              </button>
            </div>

            <ErrorNotice target={verifyTarget} error={verifyError} />
            {verifyResult !== null && (
              <JsonDetails value={verifyResult} label="查看切割校验/放行接口回执" />
            )}
          </section>}
        </div>
      )}
    </div>
  )
}
