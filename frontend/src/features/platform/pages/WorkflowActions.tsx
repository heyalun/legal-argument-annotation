import { useEffect, useState, type FormEvent } from 'react'
import { getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { submitDraftAction, submitWorkflowAction } from '../workflowActions'
import { ErrorNotice, JsonDetails } from '../ui'

type WorkflowActionsProps = {
  workId: string
  state: string
  stateName?: string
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
  stateName,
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
      failLocal(label, '数据版本尚未就绪，无法提交，请刷新后重试')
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
      failLocal('人员分配', '请填写至少一个标注员账号')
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
      failLocal('提交草稿', '请填写草稿编号')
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
      failLocal('命题冻结', '请勾选二次确认')
      return
    }
    if (!freezeDigest.trim()) {
      failLocal('命题冻结', '提交内容指纹缺失，请刷新页面后重试')
      return
    }
    const clauses = parseClauses(freezeClauses)
    const reason = freezeReason.trim()
    if ((reason.length > 0) !== (clauses.length > 0)) {
      failLocal('命题冻结', '裁定理由与指南条款需同时填写，或都留空沿用已保存的裁定依据')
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
      failLocal('关系定稿', '请勾选二次确认')
      return
    }
    if (!finalizeDigest.trim()) {
      failLocal('关系定稿', '关系内容指纹缺失，请刷新页面后重试')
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
      failLocal(step === 'approve' ? '审批回退申请' : '执行回退', '请填写回退申请编号')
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
        <h2>流程操作</h2>
        <span className="muted">
          当前阶段 {stateName || state} · 命题轮版本 {activePRev ?? '—'}
          {busy ? ` · ${busy}中…` : ''}
        </span>
      </div>
      <p className="hint">
        操作会按当前账号权限与流程阶段校验，请确认右上角登录账号正确。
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
            <span className="badge badge-ok">操作成功：{actionResult.label}</span>
          </div>
          <JsonDetails value={actionResult.data} label="查看技术详情" />
        </div>
      )}

      <div className="workflow-stack">
        <details className="json-details">
          <summary>人员分配与补位</summary>
          <form className="form-grid" onSubmit={submitAssignment}>
            <label className="field">
              <span>轮次</span>
              <select
                value={round}
                onChange={(event) => setRound(event.target.value as 'PROPOSITION' | 'RELATION')}
              >
                <option value="PROPOSITION">命题轮</option>
                <option value="RELATION">关系轮</option>
              </select>
            </label>
            <label className="field">
              <span>裁定者账号</span>
              <input
                value={adjudicatorId}
                onChange={(event) => setAdjudicatorId(event.target.value)}
                placeholder="留空表示不指定"
                autoComplete="off"
              />
            </label>
            <label className="field">
              <span>变更原因（可选）</span>
              <input
                value={assignmentReason}
                onChange={(event) => setAssignmentReason(event.target.value)}
                placeholder="≤500 字符"
                autoComplete="off"
              />
            </label>
            <label className="field field-wide">
              <span>标注员账号（逗号或换行分隔，将替换本轮全部标注员）</span>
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
              <span>确认允许同一人兼任标注员与裁定者</span>
            </label>
            <div className="form-actions field-wide">
              <button type="submit" className="btn btn-primary" disabled={disabled}>
                提交人员分配
              </button>
            </div>
          </form>
        </details>

        <details className="json-details">
          <summary>草稿提交与推进阶段</summary>
          {relationSubmitRedirect ? (
            <>
              <p className="hint">
                关系标注阶段请在关系标注页完成刷新预览、确认图示与提交。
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
                  人工确认推进
                </button>
                <span className="hint">
                  需本轮人员齐备且全部标注员已提交；人工确认模式下方可推进。
                </span>
              </div>
            </>
          ) : relationAdjudication ? (
            <>
              <p className="hint">
                关系裁定阶段请前往“关系裁定与定稿”页完成关系比对、逐条认定与疑难处理，保存最终关系草稿后再使用下方的定稿与回退操作。定稿以当前关系裁定负责人在本命题轮保存的最终关系草稿为准。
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
                  人工确认推进
                </button>
                <span className="hint">
                  需本轮人员齐备且全部标注员已提交；人工确认模式下方可推进。
                </span>
              </div>
            </>
          ) : propositionSubmitRedirect ? (
            <>
              <p className="hint">
                命题标注阶段请在命题标注页创建草稿、编辑要素并确认提交。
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
                  人工确认推进
                </button>
                <span className="hint">
                  需本轮人员齐备且全部标注员已提交；人工确认模式下方可推进。
                </span>
              </div>
            </>
          ) : propositionAdjudication ? (
            <>
              <p className="hint">
                命题裁定阶段不提供个人草稿提交入口；请在“命题标注”页保存统一裁定草稿与裁定依据，再使用下方“命题冻结”完成冻结。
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
                  人工确认推进
                </button>
                <span className="hint">
                  需本轮人员齐备且全部标注员已提交；人工确认模式下方可推进。
                </span>
              </div>
            </>
          ) : (
            <form className="form-grid" onSubmit={submitDraft}>
              <label className="field field-wide">
                <span>草稿编号</span>
                <input
                  value={draftId}
                  onChange={(event) => setDraftId(event.target.value)}
                  placeholder="如 d_prop_1"
                  autoComplete="off"
                />
              </label>
              <label className="checkbox field-wide">
                <input
                  type="checkbox"
                  checked={noRelationConfirmed}
                  onChange={(event) => setNoRelationConfirmed(event.target.checked)}
                />
                <span>确认本案没有关系（关系集为空时必选）</span>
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
                  人工确认推进
                </button>
                <span className="hint">
                  需本轮人员齐备且全部标注员已提交；人工确认模式下方可推进。
                </span>
              </div>
            </form>
          )}
        </details>

        <details className="json-details">
          <summary>命题冻结</summary>
          <form className="form-grid" onSubmit={submitFreeze}>
            <label className="field field-wide">
              <span>提交内容指纹（已自动填入当前值）</span>
              <input
                value={freezeDigest}
                onChange={(event) => setFreezeDigest(event.target.value)}
                autoComplete="off"
              />
            </label>
            <label className="field">
              <span>裁定理由（可选）</span>
              <input
                value={freezeReason}
                onChange={(event) => setFreezeReason(event.target.value)}
                placeholder="留空沿用已保存命题裁定依据"
                autoComplete="off"
              />
            </label>
            <label className="field">
              <span>指南条款（可选，逗号或换行分隔）</span>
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
              <span>我确认冻结，冻结后命题不可再修改</span>
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={noIssueAcknowledged}
                onChange={(event) => setNoIssueAcknowledged(event.target.checked)}
              />
              <span>已确认：全文没有争议焦点（IS）要素</span>
            </label>
            <div className="form-actions field-wide">
              <button type="submit" className="btn btn-primary" disabled={disabled}>
                确认冻结命题集
              </button>
            </div>
          </form>
        </details>

        <details className="json-details">
          <summary>关系定稿</summary>
          <p className="hint">
            定稿以当前关系裁定负责人保存的最终关系草稿为准。请先在“关系裁定与定稿”页保存草稿并确认图示；若没有关系，请勾选下方的“确认本次为无关系定稿”；若存在已采纳的比对差异而草稿不一致，定稿会被拒绝，需先修正。
          </p>
          <form className="form-grid" onSubmit={submitFinalize}>
            <label className="field field-wide">
              <span>关系提交内容指纹（已自动填入当前值）</span>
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
              <span>我确认定稿，定稿后关系不可再修改</span>
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={finalizeNoRelationConfirmed}
                onChange={(event) => setFinalizeNoRelationConfirmed(event.target.checked)}
              />
              <span>确认本次为无关系定稿（仅在没有任何关系且无采纳认定时使用）</span>
            </label>
            <div className="form-actions field-wide">
              <button type="submit" className="btn btn-primary" disabled={disabled}>
                确认关系定稿
              </button>
            </div>
          </form>
        </details>

        <details className="json-details">
          <summary>定稿前回退申请</summary>
          <form className="form-grid" onSubmit={submitReopenRequest}>
            <label className="field">
              <span>回退原因</span>
              <input
                value={reopenReason}
                onChange={(event) => setReopenReason(event.target.value)}
                autoComplete="off"
              />
            </label>
            <label className="field field-wide">
              <span>影响范围说明</span>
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
              <span>回退申请编号</span>
              <input
                value={reopenReqId}
                onChange={(event) => setReopenReqId(event.target.value)}
                placeholder="如 rr_..."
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
