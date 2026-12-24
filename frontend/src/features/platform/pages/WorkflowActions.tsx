import { useEffect, useState, type FormEvent } from 'react'
import { getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { submitDraftAction, submitWorkflowAction } from '../workflowActions'
import { ErrorNotice, JsonDetails } from '../ui'

type WorkflowActionsProps = {
  workId: string
  state: string
  etag?: string
  activePRev?: string | null
  submissionDigest?: string | null
  relationSubmissionDigest?: string | null
  onChanged: () => void
}

type ActionError = { label: string; error: unknown }
type ActionResult = { label: string; data: unknown }

function parseIds(raw: string): string[] {
  return raw
    .split(/[\s,，;；]+/)
    .map((item) => item.trim())
    .filter(Boolean)
}

function parseClauses(raw: string): string[] {
  return raw
    .split(/[\n,，;；]+/)
    .map((item) => item.trim())
    .filter(Boolean)
}

export function WorkflowActions({
  workId,
  state,
  etag,
  activePRev,
  submissionDigest,
  relationSubmissionDigest,
  onChanged,
}: WorkflowActionsProps) {
  const actorId = useActorId()
  const [busy, setBusy] = useState<string | null>(null)
  const [actionError, setActionError] = useState<ActionError | null>(null)
  const [actionResult, setActionResult] = useState<ActionResult | null>(null)

  const [round, setRound] = useState<'PROPOSITION' | 'RELATION'>('PROPOSITION')
  const [annotatorIds, setAnnotatorIds] = useState('')
  const [adjudicatorId, setAdjudicatorId] = useState('')
  const [coAssignmentAcknowledged, setCoAssignmentAcknowledged] = useState(false)
  const [assignmentReason, setAssignmentReason] = useState('')

  const [draftId, setDraftId] = useState('')
  const [noRelationConfirmed, setNoRelationConfirmed] = useState(false)

  const [freezeConfirm, setFreezeConfirm] = useState(false)
  const [freezeDigest, setFreezeDigest] = useState(submissionDigest ?? '')
  const [freezeReason, setFreezeReason] = useState('')
  const [freezeClauses, setFreezeClauses] = useState('')
  const [noIssueAcknowledged, setNoIssueAcknowledged] = useState(false)

  const [finalizeConfirm, setFinalizeConfirm] = useState(false)
  const [finalizeDigest, setFinalizeDigest] = useState(relationSubmissionDigest ?? '')
  const [finalizeNoRelationConfirmed, setFinalizeNoRelationConfirmed] = useState(false)

  const [reopenReqId, setReopenReqId] = useState('')
  const [reopenReason, setReopenReason] = useState('')
  const [reopenImpact, setReopenImpact] = useState('')

  useEffect(() => {
    setFreezeDigest(submissionDigest ?? '')
  }, [submissionDigest])

  useEffect(() => {
    setFinalizeDigest(relationSubmissionDigest ?? '')
  }, [relationSubmissionDigest])

  useEffect(() => {
    setBusy(null)
    setActionError(null)
    setActionResult(null)
    setReopenReqId('')
  }, [actorId])

  const failLocal = (label: string, message: string) => {
    setActionResult(null)
    setActionError({ label, error: new Error(message) })
  }

  const act = async (
    label: string,
    path: string,
    body?: Record<string, unknown>,
    onData?: (data: unknown) => void,
  ) => {
    if (!etag) {
      failLocal(label, '工作项缺少 ETag，无法执行写命令')
      return
    }
    const requestActor = actorId
    setBusy(label)
    setActionError(null)
    setActionResult(null)
    try {
      const outcome = await submitWorkflowAction({
        workId,
        etag,
        path,
        body,
        requestActor,
      })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setActionError({ label, error: outcome.error })
        return
      }
      setActionResult({ label, data: outcome.data })
      onData?.(outcome.data)
      onChanged()
    } finally {
      if (requestActor === getActorId()) {
        setBusy(null)
      }
    }
  }

  const submitAssignment = (event: FormEvent) => {
    event.preventDefault()
    const ids = parseIds(annotatorIds)
    if (ids.length === 0) {
      failLocal('人员分配', '请填写至少一个标注员 userId')
      return
    }
    const body: Record<string, unknown> = {
      round,
      annotatorIds: ids,
      adjudicatorId: adjudicatorId.trim() || null,
      coAssignmentAcknowledged,
    }
    if (assignmentReason.trim()) {
      body.reason = assignmentReason.trim()
    }
    void act('人员分配', 'assignments', body)
  }

  const submitDraft = async (event: FormEvent) => {
    event.preventDefault()
    if (!draftId.trim()) {
      failLocal('提交草稿', '请填写 draftId')
      return
    }
    const requestActor = actorId
    setBusy('提交草稿')
    setActionError(null)
    setActionResult(null)
    try {
      const outcome = await submitDraftAction({
        workId,
        draftId: draftId.trim(),
        requestActor,
        body: noRelationConfirmed ? { noRelationConfirmed: true } : undefined,
      })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setActionError({ label: '提交草稿', error: outcome.error })
        return
      }
      setActionResult({ label: '提交草稿', data: outcome.data })
      onChanged()
    } finally {
      if (requestActor === getActorId()) {
        setBusy(null)
      }
    }
  }

  const confirmAdvance = () => {
    void act('人工确认推进', 'advance-confirm', {})
  }

  const submitFreeze = (event: FormEvent) => {
    event.preventDefault()
    if (!freezeConfirm) {
      failLocal('命题冻结', '须勾选显式二次确认（confirm: true）')
      return
    }
    if (!freezeDigest.trim()) {
      failLocal('命题冻结', '请填写当前 submissionDigest')
      return
    }
    const clauses = parseClauses(freezeClauses)
    const reason = freezeReason.trim()
    if ((reason.length > 0) !== (clauses.length > 0)) {
      failLocal('命题冻结', 'reason 与 guideClauses 须同时填写，或都留空沿用已保存裁定依据')
      return
    }
    const body: Record<string, unknown> = {
      confirm: true,
      submissionDigest: freezeDigest.trim(),
      noIssueAcknowledged,
    }
    if (reason && clauses.length > 0) {
      body.reason = reason
      body.guideClauses = clauses
    }
    void act('命题冻结', 'freeze', body)
  }

  const submitFinalize = (event: FormEvent) => {
    event.preventDefault()
    if (!finalizeConfirm) {
      failLocal('关系定稿', '须勾选显式二次确认（confirm: true）')
      return
    }
    if (!finalizeDigest.trim()) {
      failLocal('关系定稿', '请填写当前 relationSubmissionDigest')
      return
    }
    const body: Record<string, unknown> = {
      confirm: true,
      submissionDigest: finalizeDigest.trim(),
    }
    if (finalizeNoRelationConfirmed) {
      body.noRelationConfirmed = true
    }
    void act('关系定稿', 'finalize', body)
  }

  const submitReopenRequest = (event: FormEvent) => {
    event.preventDefault()
    const body: Record<string, unknown> = {}
    if (reopenReason.trim()) {
      body.reason = reopenReason.trim()
    }
    if (reopenImpact.trim()) {
      body.impactPreview = reopenImpact.trim()
    }
    void act('提交回退申请', 'reopen-requests', body, (data) => {
      if (data && typeof data === 'object') {
        const requestId = (data as Record<string, unknown>).requestId
        if (typeof requestId === 'string') {
          setReopenReqId(requestId)
        }
      }
    })
  }

  const runReopenStep = (event: { preventDefault(): void }, step: 'approve' | 'execute') => {
    event.preventDefault()
    const reqId = reopenReqId.trim()
    if (!reqId) {
      failLocal(step === 'approve' ? '审批回退申请' : '执行回退', '请填写回退申请号 requestId')
      return
    }
    void act(
      step === 'approve' ? '审批回退申请' : '执行回退',
      `reopen-requests/${encodeURIComponent(reqId)}/${step}`,
      {},
    )
  }

  const disabled = busy !== null || !etag
  const relationSubmitRedirect = state === 'PENDING_RELATION_ANNOTATION'
  const relationAdjudication = state === 'PENDING_RELATION_ADJUDICATION'
  const relationPagePath = `/platform/works/${encodeURIComponent(workId)}/relation`
  const relationAdjudicationPagePath = `/platform/works/${encodeURIComponent(workId)}/relation-adjudication`
  const propositionSubmitRedirect = state === 'PENDING_ELEMENT_ANNOTATION'
  const propositionAdjudication = state === 'PENDING_PROPOSITION_ADJUDICATION'
  const propositionPagePath = `/platform/works/${encodeURIComponent(workId)}/proposition`

  return (
    <section className="panel">
      <div className="section-head">
        <h2>流程命令（平台内核）</h2>
        <span className="muted">
          当前状态 <code>{state}</code> · pRev <code>{activePRev ?? '—'}</code>
          {busy ? ` · ${busy}中…` : ''}
        </span>
      </div>
      <p className="hint">
        以下命令按契约走认证、可见性、权限、门禁、If-Match 与幂等校验；写请求自动生成
        Idempotency-Key，操作人为右上角当前主体。
      </p>

      {actionError && (
        <>
          <p className="hint">{actionError.label}失败：</p>
          <ErrorNotice error={actionError.error} />
        </>
      )}
      {actionResult && (
        <div className="workflow-result">
          <div className="badge-row">
            <span className="badge badge-ok">成功 · {actionResult.label}</span>
          </div>
          <JsonDetails value={actionResult.data} label="查看本次响应 JSON" />
        </div>
      )}

      <div className="workflow-stack">
        <details className="json-details">
          <summary>人员分配 / 补位（POST /works/{'{w}'}/assignments）</summary>
          <form className="form-grid" onSubmit={submitAssignment}>
            <label className="field">
              <span>轮次 round</span>
              <select
                value={round}
                onChange={(event) => setRound(event.target.value as 'PROPOSITION' | 'RELATION')}
              >
                <option value="PROPOSITION">PROPOSITION（命题轮）</option>
                <option value="RELATION">RELATION（关系轮）</option>
              </select>
            </label>
            <label className="field">
              <span>裁定者 adjudicatorId</span>
              <input
                value={adjudicatorId}
                onChange={(event) => setAdjudicatorId(event.target.value)}
                placeholder="留空表示不指定"
                autoComplete="off"
              />
            </label>
            <label className="field">
              <span>变更原因 reason（可选）</span>
              <input
                value={assignmentReason}
                onChange={(event) => setAssignmentReason(event.target.value)}
                placeholder="≤500 字符"
                autoComplete="off"
              />
            </label>
            <label className="field field-wide">
              <span>标注员 annotatorIds（逗号或换行分隔，整份替换本轮集合）</span>
              <textarea
                rows={2}
                value={annotatorIds}
                onChange={(event) => setAnnotatorIds(event.target.value)}
                placeholder="u_ann_1, u_ann_2"
              />
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={coAssignmentAcknowledged}
                onChange={(event) => setCoAssignmentAcknowledged(event.target.checked)}
              />
              <span>同一人兼任标注员与裁定者已记录（coAssignmentAcknowledged）</span>
            </label>
            <div className="form-actions field-wide">
              <button type="submit" className="btn btn-primary" disabled={disabled}>
                提交人员分配
              </button>
            </div>
          </form>
        </details>

        <details className="json-details">
          <summary>草稿提交与人工确认推进（submissions / advance-confirm）</summary>
          {relationSubmitRedirect ? (
            <>
              <p className="hint">
                关系标注阶段草稿提交已统一收口到关系标注页：关系标注员请在页内完成预览刷新、人工核查与提交；
                旧表单不再提供绕开 graphRevision 核查的提交路径。
              </p>
              <div className="form-actions field-wide">
                <Link to={relationPagePath} className="btn btn-primary">
                  前往关系标注页
                </Link>
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={disabled}
                  onClick={confirmAdvance}
                >
                  人工确认推进（T05 / T07）
                </button>
                <span className="hint">
                  推进要求当前轮次人员齐备且全部有效标注员已提交；MANUAL 模式才需要确认。
                </span>
              </div>
            </>
          ) : relationAdjudication ? (
            <>
              <p className="hint">
                关系裁定阶段不提供个人标注草稿提交入口，也不引导至个人标注页；关系裁定员请前往“关系裁定与定稿”页面完成关系比对、逐条认定与疑难承接，并在该页保存本人权威关系裁定草稿后，再使用下方定稿与回退命令。定稿以当前唯一有效关系裁定者在活跃 pRev 上的权威关系裁定草稿为准，逐条认定记录中的采纳项（ADOPT_ANNOTATOR）须与权威草稿一致。
              </p>
              <div className="form-actions field-wide">
                <Link to={relationAdjudicationPagePath} className="btn btn-primary">
                  前往关系裁定页
                </Link>
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={disabled}
                  onClick={confirmAdvance}
                >
                  人工确认推进（T05 / T07）
                </button>
                <span className="hint">
                  推进要求当前轮次人员齐备且全部有效标注员已提交；MANUAL 模式才需要确认。
                </span>
              </div>
            </>
          ) : propositionSubmitRedirect ? (
            <>
              <p className="hint">
                命题标注阶段草稿保存与提交已统一收口到命题标注页：命题标注员请在页内开通本人正式草稿、编辑要素并确认提交；
                旧表单不再提供绕开正式草稿上下文与引文哈希复验的提交路径。
              </p>
              <div className="form-actions field-wide">
                <Link to={propositionPagePath} className="btn btn-primary">
                  前往命题标注页
                </Link>
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={disabled}
                  onClick={confirmAdvance}
                >
                  人工确认推进（T05 / T07）
                </button>
                <span className="hint">
                  推进要求当前轮次人员齐备且全部有效标注员已提交；MANUAL 模式才需要确认。
                </span>
              </div>
            </>
          ) : propositionAdjudication ? (
            <>
              <p className="hint">
                命题裁定阶段不提供个人草稿提交入口；命题裁定者请前往“命题标注”页面保存统一裁定草稿与裁定依据，
                并使用下方冻结命令完成 T06。
              </p>
              <div className="form-actions field-wide">
                <Link to={propositionPagePath} className="btn btn-primary">
                  前往命题标注页
                </Link>
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={disabled}
                  onClick={confirmAdvance}
                >
                  人工确认推进（T05 / T07）
                </button>
                <span className="hint">
                  推进要求当前轮次人员齐备且全部有效标注员已提交；MANUAL 模式才需要确认。
                </span>
              </div>
            </>
          ) : (
            <form className="form-grid" onSubmit={submitDraft}>
              <label className="field field-wide">
                <span>个人草稿 ID draftId</span>
                <input
                  value={draftId}
                  onChange={(event) => setDraftId(event.target.value)}
                  placeholder="d_prop_1 / d_rel_1"
                  autoComplete="off"
                />
              </label>
              <label className="checkbox field-wide">
                <input
                  type="checkbox"
                  checked={noRelationConfirmed}
                  onChange={(event) => setNoRelationConfirmed(event.target.checked)}
                />
                <span>关系集为空时确认确实无关系（noRelationConfirmed，空关系草稿提交必填）</span>
              </label>
              <div className="form-actions field-wide">
                <button type="submit" className="btn btn-primary" disabled={disabled}>
                  提交草稿
                </button>
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={disabled}
                  onClick={confirmAdvance}
                >
                  人工确认推进（T05 / T07）
                </button>
                <span className="hint">
                  推进要求当前轮次人员齐备且全部有效标注员已提交；MANUAL 模式才需要确认。
                </span>
              </div>
            </form>
          )}
        </details>

        <details className="json-details">
          <summary>命题冻结 T06（POST /works/{'{w}'}/freeze）</summary>
          <form className="form-grid" onSubmit={submitFreeze}>
            <label className="field field-wide">
              <span>提交集合摘要 submissionDigest（须与当前 GET /works 一致）</span>
              <input
                value={freezeDigest}
                onChange={(event) => setFreezeDigest(event.target.value)}
                autoComplete="off"
              />
            </label>
            <label className="field">
              <span>裁定理由 reason（可选）</span>
              <input
                value={freezeReason}
                onChange={(event) => setFreezeReason(event.target.value)}
                placeholder="留空沿用已保存命题裁定依据"
                autoComplete="off"
              />
            </label>
            <label className="field">
              <span>指南条款 guideClauses（可选，逗号或换行分隔）</span>
              <input
                value={freezeClauses}
                onChange={(event) => setFreezeClauses(event.target.value)}
                placeholder="指南 §4.2, 指南 §5.1"
                autoComplete="off"
              />
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={freezeConfirm}
                onChange={(event) => setFreezeConfirm(event.target.checked)}
              />
              <span>显式二次确认冻结（confirm: true），冻结后命题集只读</span>
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={noIssueAcknowledged}
                onChange={(event) => setNoIssueAcknowledged(event.target.checked)}
              />
              <span>全文无 IS 争议焦点要素的提示已确认（noIssueAcknowledged）</span>
            </label>
            <div className="form-actions field-wide">
              <button type="submit" className="btn btn-primary" disabled={disabled}>
                确认冻结命题集
              </button>
            </div>
          </form>
        </details>

        <details className="json-details">
          <summary>关系定稿 T08（POST /works/{'{w}'}/finalize）</summary>
          <p className="hint">
            定稿以当前唯一有效关系裁定者的权威关系裁定草稿为准。请先在“关系裁定与定稿”页保存权威关系草稿并通过图示核查；若权威草稿缺失或为空、且认定记录仅有 REDRAW 等非采纳项，须勾选下方零关系确认；若存在 ADOPT_ANNOTATOR 采纳项而权威草稿缺失或签名不一致，定稿将被 422 拒绝，须先修正草稿或认定记录。
          </p>
          <form className="form-grid" onSubmit={submitFinalize}>
            <label className="field field-wide">
              <span>定稿提交摘要 submissionDigest（取自 relationSubmissionDigest）</span>
              <input
                value={finalizeDigest}
                onChange={(event) => setFinalizeDigest(event.target.value)}
                autoComplete="off"
              />
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={finalizeConfirm}
                onChange={(event) => setFinalizeConfirm(event.target.checked)}
              />
              <span>显式二次确认定稿（confirm: true），定稿后关系集只读</span>
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={finalizeNoRelationConfirmed}
                onChange={(event) => setFinalizeNoRelationConfirmed(event.target.checked)}
              />
              <span>确认本次为有意零关系定稿（noRelationConfirmed: true，仅零关系且无采纳认定项时使用）</span>
            </label>
            <div className="form-actions field-wide">
              <button type="submit" className="btn btn-primary" disabled={disabled}>
                确认关系定稿
              </button>
            </div>
          </form>
        </details>

        <details className="json-details">
          <summary>定稿前回退 U1 / T09（reopen-requests）</summary>
          <form className="form-grid" onSubmit={submitReopenRequest}>
            <label className="field">
              <span>回退原因 reason</span>
              <input
                value={reopenReason}
                onChange={(event) => setReopenReason(event.target.value)}
                autoComplete="off"
              />
            </label>
            <label className="field field-wide">
              <span>影响预览 impactPreview</span>
              <textarea
                rows={2}
                value={reopenImpact}
                onChange={(event) => setReopenImpact(event.target.value)}
                placeholder="受影响的命题/关系范围说明"
              />
            </label>
            <div className="form-actions field-wide">
              <button type="submit" className="btn btn-secondary" disabled={disabled}>
                第一步：提交回退申请（关系裁定者）
              </button>
            </div>
          </form>
          <form className="form-grid" onSubmit={(event) => runReopenStep(event, 'approve')}>
            <label className="field field-wide">
              <span>回退申请号 requestId</span>
              <input
                value={reopenReqId}
                onChange={(event) => setReopenReqId(event.target.value)}
                placeholder="rr_..."
                autoComplete="off"
              />
            </label>
            <div className="form-actions field-wide">
              <button type="submit" className="btn btn-secondary" disabled={disabled}>
                第二步：任务创建者审批
              </button>
              <button
                type="button"
                className="btn btn-secondary"
                disabled={disabled}
                onClick={(event) => runReopenStep(event, 'execute')}
              >
                第三步：命题裁定者执行回退
              </button>
            </div>
          </form>
        </details>
      </div>
    </section>
  )
}
