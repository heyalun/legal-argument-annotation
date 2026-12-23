import { useEffect, useMemo, useState } from 'react'
import { apiRequest, getActorId } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link } from '../../router'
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

type PeerMode = 'ALIGNED_PASS' | 'DIVERGENT_FAIL' | 'ZERO_DENOMINATOR' | 'SINGLE_RESULT'

function defaultReasoningText(): string {
  const located = locateDocumentReasoning('ORDINARY_JUDGMENT', DEMO_ORDINARY_JUDGMENT)
  if (located.status === 'LOCATED') {
    const { start16, end16 } = located.candidates[0]
    return DEMO_ORDINARY_JUDGMENT.slice(start16, end16)
  }
  return DEMO_ORDINARY_JUDGMENT
}

export function WorkCutPage({
  workId,
  standalonePreview = false,
}: {
  workId: string
  standalonePreview?: boolean
}) {
  const actorId = useActorId()
  const workBase = `/platform/works/${encodeURIComponent(workId)}`

  const [work, setWork] = useState<WorkSummary | null>(null)
  const [workLoading, setWorkLoading] = useState(false)
  const [workError, setWorkError] = useState<unknown>(null)

  const [reasoningText] = useState<string>(defaultReasoningText)
  const [units, setUnits] = useState<CutUnit[]>(() => initialCut(defaultReasoningText()))
  const [submitted, setSubmitted] = useState(false)
  const [editError, setEditError] = useState<string | null>(null)
  const [splitInputs, setSplitInputs] = useState<Record<number, string>>({})

  // 一致性比对与 P-06 颗粒度争议状态
  const [peerMode, setPeerMode] = useState<PeerMode>('ALIGNED_PASS')
  const [diffThreshold, setDiffThreshold] = useState(0.1)
  const [toleranceChars, setToleranceChars] = useState(2)
  const [historyReports, setHistoryReports] = useState<CutReport[]>([])
  const [recutPerformed, setRecutPerformed] = useState(false)
  const [disputeReason, setDisputeReason] = useState('')
  const [verifySubmitting, setVerifySubmitting] = useState(false)
  const [verifyResult, setVerifyResult] = useState<unknown>(null)
  const [verifyError, setVerifyError] = useState<unknown>(null)

  // 按 workId + actorId 隔离重置本地草稿与拉取工作项摘要，切主体/切工作项立即清旧数据、复位在途态并丢弃过期回包
  useEffect(() => {
    const requestActor = getActorId()
    setWork(null)
    setWorkLoading(false)
    setWorkError(null)
    setVerifySubmitting(false)
    setVerifyResult(null)
    setVerifyError(null)
    if (!standalonePreview) {
      setUnits(initialCut(reasoningText))
      setSubmitted(false)
      setEditError(null)
      setSplitInputs({})
      setHistoryReports([])
      setRecutPerformed(false)
      setDisputeReason('')
    }

    if (!requestActor || standalonePreview) {
      return
    }
    let cancelled = false
    setWorkLoading(true)
    apiRequest<WorkSummary>(`annotation/works/${encodeURIComponent(workId)}`)
      .then((data) => {
        if (cancelled || getActorId() !== requestActor) return
        setWork(data)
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
  }, [workId, actorId, standalonePreview, reasoningText])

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

  const comparisonReport = useMemo<CutReport>(() => {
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
  }, [peerMode, myInternalCuts, toleranceChars, diffThreshold])

  const canEscalate = useMemo(
    () => canEscalateProportionDispute(historyReports, recutPerformed),
    [historyReports, recutPerformed],
  )

  function handleSplit(unit: CutUnit) {
    setEditError(null)
    if (submitted) {
      setEditError('已提交切割版只读，不得再修改；如需重切请新建重切版本。')
      return
    }
    const raw = splitInputs[unit.ordinal]?.trim()
    const rel = raw ? Number(raw) : Math.floor((unit.end16 - unit.start16) / 2)
    if (!Number.isInteger(rel) || rel <= 0 || rel >= unit.end16 - unit.start16) {
      setEditError(`拆分位置须为 1..${unit.end16 - unit.start16 - 1} 之间的整数偏移`)
      return
    }
    try {
      setUnits((prev) => splitCutUnit(prev, reasoningText, unit.ordinal, unit.start16 + rel))
      setSplitInputs((prev) => ({ ...prev, [unit.ordinal]: '' }))
    } catch (err) {
      setEditError(err instanceof Error ? err.message : String(err))
    }
  }

  function handleMergeNext(ordinal: number) {
    setEditError(null)
    if (submitted) {
      setEditError('已提交切割版只读，不得再修改。')
      return
    }
    try {
      setUnits((prev) => mergeCutUnits(prev, reasoningText, ordinal, ordinal + 1, '合并相邻单元'))
    } catch (err) {
      setEditError(err instanceof Error ? err.message : String(err))
    }
  }

  function handleRecordRound() {
    const roundId = `rep-round-${historyReports.length + 1}`
    const snapshot: CutReport = { ...comparisonReport, reportId: roundId }
    setHistoryReports((prev) => [...prev, snapshot])
  }

  function handleStartRecut() {
    setSubmitted(false)
    setRecutPerformed(true)
    setEditError(null)
  }

  async function submitCutVerifyPass() {
    const requestActor = getActorId()
    setVerifySubmitting(true)
    setVerifyError(null)
    setVerifyResult(null)
    try {
      const response = await apiRequest<unknown>(
        `annotation/works/${encodeURIComponent(workId)}/cut-verify-pass`,
        {
          method: 'POST',
          autoIdempotency: true,
          ifMatch: work?.etag,
          body: {
            reportId: comparisonReport.reportId,
            recommendedRoute: canEscalate
              ? 'PASS_PROPORTION_DISPUTE'
              : comparisonReport.recommendedRoute,
            disputeReason: canEscalate ? disputeReason.trim() : undefined,
          },
        },
      )
      if (getActorId() !== requestActor) return
      setVerifyResult(response)
    } catch (err) {
      if (getActorId() !== requestActor) return
      setVerifyError(err)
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
  const isReadOnly = submitted || !access.editable

  return (
    <div className="page" data-input-page="work-cut" data-work-id={workId}>
      <PageHeader
        title={`切分对齐（F3） · ${workId}`}
        subtitle={
          <>
            <Link to={workBase} className="text-link">
              ← 返回工作项概览
            </Link>
            {work?.state && <> · 当前状态：{work.state}</>}
            {work?.dRev && <> · dRev：{work.dRev}</>}
            {work?.gRev && <> · gRev：{work.gRev}</>}
          </>
        }
        actions={
          <Link to="/platform/input" className="btn btn-ghost">
            返回输入准备
          </Link>
        }
      />

      {!standalonePreview && !actorId && (
        <section className="panel" data-panel="cut-locked">
          <p className="muted" style={{ margin: 0 }}>
            请先在右上角填写当前操作人（X-Actor-Id），确认工作项可见后方可查看与编辑切分草稿。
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
          <div className="badge-row">
            <span className="badge badge-ok">单元数：{units.length}</span>
            <span className="badge badge-muted">均长：{avgLen} 字</span>
            <span className="badge badge-muted">内部切点：{myInternalCuts.length}</span>
            <span className={`badge ${isReadOnly ? 'badge-warn' : 'badge-ok'}`}>
              {!access.editable
                ? '阶段已关闭（只读）'
                : submitted
                  ? '已提交（只读锁定）'
                  : '个人草稿（可编辑）'}
            </span>
          </div>

          <div className="placeholder-actions" style={{ margin: '10px 0 14px' }}>
            <button
              type="button"
              className="btn btn-secondary"
              disabled={isReadOnly}
              onClick={() => {
                setUnits(initialCut(reasoningText))
                setEditError(null)
              }}
            >
              重置为初切 U 单元
            </button>
            {!submitted ? (
              <button
                type="button"
                className="btn btn-primary"
                disabled={!access.editable}
                onClick={() => setSubmitted(true)}
              >
                提交个人切割版
              </button>
            ) : (
              <button
                type="button"
                className="btn btn-secondary"
                disabled={!access.editable}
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

                  {!isReadOnly && (
                    <div className="input-cut-controls">
                      <input
                        type="number"
                        min={1}
                        max={Math.max(1, len - 1)}
                        style={{ width: 96, padding: '4px 6px' }}
                        placeholder={`拆点(1..${Math.max(1, len - 1)})`}
                        aria-label={`单元 ${unit.ordinal} 拆分位置`}
                        value={splitInputs[unit.ordinal] ?? ''}
                        onChange={(e) =>
                          setSplitInputs((prev) => ({
                            ...prev,
                            [unit.ordinal]: e.target.value,
                          }))
                        }
                      />
                      <button
                        type="button"
                        className="btn btn-secondary"
                        disabled={len < 2}
                        onClick={() => handleSplit(unit)}
                      >
                        拆分
                      </button>
                      {unit.ordinal < units.length && (
                        <button
                          type="button"
                          className="btn btn-ghost"
                          onClick={() => handleMergeNext(unit.ordinal)}
                        >
                          与 #{unit.ordinal + 1} 合并
                        </button>
                      )}
                      {(len > 200 || len < 8 || unit.crossParagraph) && (
                        <input
                          type="text"
                          style={{ flex: 1, minWidth: 140, padding: '4px 8px' }}
                          placeholder="填写保留理由（FR-F3-04）"
                          aria-label={`单元 ${unit.ordinal} 保留理由`}
                          value={unit.reason ?? ''}
                          onChange={(e) =>
                            setUnits((prev) => attachCutReason(prev, unit.ordinal, e.target.value))
                          }
                        />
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
            切割一致性校验与 P-06 颗粒度争议（SRS 差异率门禁 + 指南 80% 参考）
          </h3>

          <div className="input-field-row">
            <div className="input-field">
              <label htmlFor="peer-mode">对照切割场景</label>
              <select
                id="peer-mode"
                value={peerMode}
                onChange={(e) => setPeerMode(e.target.value as PeerMode)}
              >
                <option value="ALIGNED_PASS">双人一致达标（PASS_DIFF_RATE）</option>
                <option value="DIVERGENT_FAIL">双人差异超阈值（FAIL_ALIGNING）</option>
                <option value="ZERO_DENOMINATOR">多份零分母 m=0（T04 独立失败出口）</option>
                <option value="SINGLE_RESULT">单份合法切割（FR-F3-11 PASS_SINGLE_RESULT）</option>
              </select>
            </div>
            <div className="input-field">
              <label htmlFor="diff-threshold">SRS 差异率阈值（0.05~0.30）</label>
              <input
                id="diff-threshold"
                type="number"
                step="0.01"
                min={0.05}
                max={0.3}
                value={diffThreshold}
                onChange={(e) => setDiffThreshold(Number(e.target.value) || 0.1)}
              />
            </div>
            <div className="input-field">
              <label htmlFor="cut-tolerance">容差（0~10 代码单元）</label>
              <input
                id="cut-tolerance"
                type="number"
                min={0}
                max={10}
                value={toleranceChars}
                onChange={(e) => setToleranceChars(Number(e.target.value) || 0)}
              />
            </div>
          </div>

          <div className="input-metrics">
            <div className="input-metric-card">
              <div className="input-metric-label">SRS 差异率（唯一数值门禁）</div>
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
              <div className="input-metric-label">有效超阈值轮次（P-06）</div>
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

          <div className="input-field" style={{ marginTop: 10 }}>
            <label htmlFor="dispute-reason">
              颗粒度争议升级原因（满足 ≥2 轮独立有效 m&gt;0 报告 + 已重切时启用，FR-F3-10）
            </label>
            <input
              id="dispute-reason"
              disabled={!canEscalate}
              placeholder={canEscalate ? '填写争议升级原因以确认基准切割' : '尚未满足 P-06 门槛'}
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
                (comparisonReport.outcome !== 'PASS' && (!canEscalate || !disputeReason.trim()))
              }
              onClick={submitCutVerifyPass}
            >
              {verifySubmitting
                ? '提交中…'
                : '请求切割校验放行（POST /works/{w}/cut-verify-pass）'}
            </button>
          </div>

          <ErrorNotice error={verifyError} />
          {verifyResult !== null && (
            <JsonDetails value={verifyResult} label="查看切割放行接口回执" />
          )}
        </section>
      </div>
      )}
    </div>
  )
}
