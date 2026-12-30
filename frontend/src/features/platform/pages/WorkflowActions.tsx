import type { workRights } from '../stages'
import { useEffect, useState, type FormEvent } from 'react'
import { getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { submitWorkflowAction } from '../workflowActions'
import { ErrorNotice, JsonDetails } from '../ui'
import { useAssignableActors } from '../referenceOptions'
import { AdjudicatorPicker, AnnotatorPicker } from './ActorPickers'
import { REOPEN_STATUS_LABELS, listReopenRequests, rememberReopenRequest, updateReopenStatus, type ReopenRecord } from '../reopenStore'

type WorkflowActionsProps = {
  rights: ReturnType<typeof workRights>
  workId: string
  state: string
  stateName?: string
  etag?: string
  submissionDigest?: string | null
  relationSubmissionDigest?: string | null
  assignment?: {
    proposition?: { annotatorIds?: string[]; adjudicatorId?: string | null }
    relation?: { annotatorIds?: string[]; adjudicatorId?: string | null }
  }
  onChanged: () => void
}

type ActionError = { label: string; error: unknown }
type ActionResult = { label: string; data: unknown }

const ROUND_ROLES: Record<'PROPOSITION' | 'RELATION', { annotator: string; adjudicator: string }> = {
  PROPOSITION: { annotator: 'PROPOSITION_ANNOTATOR', adjudicator: 'PROPOSITION_ADJUDICATOR' },
  RELATION: { annotator: 'RELATION_ANNOTATOR', adjudicator: 'RELATION_ADJUDICATOR' },
}

function parseClauses(raw: string): string[] {
  return raw
    .split(/[\n,，;；]+/)
    .map((item) => item.trim())
    .filter(Boolean)
}

export function WorkflowActions({
  rights,
  workId,
  state,
  stateName,
  etag,
  submissionDigest,
  relationSubmissionDigest,
  assignment,
  onChanged,
}: WorkflowActionsProps) {
  const actorId = useActorId()
  const [busy, setBusy] = useState<string | null>(null)
  const [actionError, setActionError] = useState<ActionError | null>(null)
  const [actionResult, setActionResult] = useState<ActionResult | null>(null)

  const [round, setRound] = useState<'PROPOSITION' | 'RELATION'>('PROPOSITION')
  const [annotatorIds, setAnnotatorIds] = useState<string[]>([])
  const [adjudicatorId, setAdjudicatorId] = useState('')
  const actors = useAssignableActors(!!rights.owner)
  const [coAssignmentAcknowledged, setCoAssignmentAcknowledged] = useState(false)
  const [assignmentReason, setAssignmentReason] = useState('')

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
  const [reopenRecords, setReopenRecords] = useState<ReopenRecord[]>([])

  useEffect(() => {
    setReopenRecords(listReopenRequests(workId))
  }, [workId, actorId])

  useEffect(() => {
    const roundInfo = round === 'PROPOSITION' ? assignment?.proposition : assignment?.relation
    setAnnotatorIds(roundInfo?.annotatorIds ?? [])
    setAdjudicatorId(roundInfo?.adjudicatorId ?? '')
  }, [round, workId, actorId])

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
    const ids = annotatorIds.filter(Boolean)
    if (ids.length === 0) {
      failLocal('人员分配', '请选择至少一个标注员账号')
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
          setReopenRecords(rememberReopenRequest({
            requestId,
            workId,
            reason: reopenReason.trim() || undefined,
            impact: reopenImpact.trim() || undefined,
            status: 'SUBMITTED',
            createdBy: actorId,
            createdAt: new Date().toISOString(),
          }))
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
      () => setReopenRecords(updateReopenStatus(workId, reqId, step === 'approve' ? 'APPROVED' : 'EXECUTED')),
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

  const freeze = propositionAdjudication && rights.pa
  const finalize = relationAdjudication && rights.ra
  const reopen = (rights.ra || rights.owner || rights.pa) && (relationSubmitRedirect || relationAdjudication)
  const advance = rights.manual && ((propositionSubmitRedirect && rights.pa) || (relationSubmitRedirect && rights.ra))
  const guide = freeze || finalize || advance || (relationSubmitRedirect && rights.annotateR) ||
    (propositionSubmitRedirect && rights.annotateP)
  const assign = rights.owner && state !== 'FINALIZED'
  if (!rights.writable || (!assign && !guide && !reopen && !actionResult)) return null

  return (
    <section className="panel">
      <div className="section-head">
        <h2>流程操作</h2>
        <span className="muted">
          当前阶段 {stateName || state}
          {busy ? ` · ${busy}中…` : ''}
        </span>
      </div>


      {actionError && (
        <>
          <p className="hint">{actionError.label}失败：</p>
          <ErrorNotice error={actionError.error} />
        </>
      )}
      {actionResult && (
        <div className="workflow-result" role="status">
          <div className="badge-row">
            <span className="badge badge-ok">操作成功：{actionResult.label}</span>
          </div>
          <JsonDetails value={actionResult.data} label="查看技术详情" />
        </div>
      )}

      <div className="workflow-stack">
        {assign && <details className="json-details">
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
            <AdjudicatorPicker
              id="workflow-assign-adjudicator"
              actors={actors}
              role={ROUND_ROLES[round].adjudicator}
              value={adjudicatorId}
              onChange={setAdjudicatorId}
            />
            <label className="field">
              <span>变更原因（可选）</span>
              <input
                value={assignmentReason}
                onChange={(event) => setAssignmentReason(event.target.value)}
                placeholder="≤500 字符"
                autoComplete="off"
              />
            </label>
            <AnnotatorPicker
              id="workflow-assign-annotators"
              actors={actors}
              role={ROUND_ROLES[round].annotator}
              value={annotatorIds}
              onChange={setAnnotatorIds}
              hint="将替换本轮全部标注员。"
              wide
            />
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
        </details>}

        {guide && <details className="json-details">
          <summary>草稿提交与推进阶段</summary>
          {relationAdjudication ? (
            <p>先处理差异并保存最终关系草稿，再确认定稿。定稿以当前裁定者保存的草稿为准。</p>
          ) : propositionAdjudication ? (
            <p>裁定阶段不提供个人草稿提交入口。请先保存统一裁定草稿和裁定依据，再冻结命题。</p>
          ) : <p>请在标注页提交个人草稿。{advance && '本轮全部有效标注员提交后，裁定者可确认推进。'}</p>}
          <div className="form-actions">
            {relationAdjudication
              ? <Link to={relationAdjudicationPagePath} className="btn btn-primary">前往关系裁定页</Link>
              : relationSubmitRedirect
                ? <Link to={relationPagePath} className="btn btn-primary">前往关系标注页</Link>
                : <Link to={propositionPagePath} className="btn btn-primary">前往命题标注页</Link>}
            {advance && <button type="button" className="btn btn-secondary" disabled={disabled}
              onClick={confirmAdvance}>人工确认推进</button>}
          </div>
        </details>}

        {freeze && <details className="json-details">
          <summary>命题冻结</summary>
          <form className="form-grid" onSubmit={submitFreeze}>
            <details className="json-details field-wide"><summary>技术详情</summary><label className="field field-wide">
              <span>提交内容指纹（已自动填入当前值）</span>
              <input
                value={freezeDigest}
                onChange={(event) => setFreezeDigest(event.target.value)}
                autoComplete="off"
              />
            </label></details>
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
        </details>}

        {finalize && <details className="json-details">
          <summary>关系定稿</summary>
          <p className="hint">
            定稿以当前关系裁定负责人保存的最终关系草稿为准。请先在“关系裁定与定稿”页保存草稿并确认图示；若没有关系，请勾选下方的“确认本次为无关系定稿”；若存在已采纳的比对差异而草稿不一致，定稿会被拒绝，需先修正。
          </p>
          <form className="form-grid" onSubmit={submitFinalize}>
            <details className="json-details field-wide"><summary>技术详情</summary><label className="field field-wide">
              <span>关系提交内容指纹（已自动填入当前值）</span>
              <input
                value={finalizeDigest}
                onChange={(event) => setFinalizeDigest(event.target.value)}
                autoComplete="off"
              />
            </label></details>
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
        </details>}

        {reopen && <details className="json-details">
          <summary>定稿前回退申请</summary>
          {rights.ra && <form className="form-grid" onSubmit={submitReopenRequest}>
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
          </form>}
          {reopenRecords.length > 0 && (
            <div className="reopen-records">
              <h3 className="sub-heading">本工作项回退申请（本机记录）</h3>
              <ul className="reopen-list">
                {reopenRecords.map((record) => (
                  <li key={record.requestId}>
                    <div>
                      <code>{record.requestId}</code>
                      <span className="badge badge-muted">{REOPEN_STATUS_LABELS[record.status]}</span>
                      {record.reason && <span className="muted"> · {record.reason}</span>}
                    </div>
                    <button type="button" className="btn btn-ghost btn-sm"
                      onClick={() => setReopenReqId(record.requestId)}>填入编号</button>
                  </li>
                ))}
              </ul>
            </div>
          )}
          {rights.ra && reopenReqId && <p role="status">申请编号 <code>{reopenReqId}</code>，请交给任务创建者审批。</p>}
          {(rights.owner || rights.pa) && <div className="form-grid">
            <label className="field field-wide">
              <span>回退申请编号</span>
              <input required value={reopenReqId} onChange={event => setReopenReqId(event.target.value)}
                placeholder="填写本工作项的申请编号" autoComplete="off"/>
            </label>
            <div className="form-actions field-wide">
              {rights.owner && <button type="button" className="btn btn-secondary" disabled={disabled}
                onClick={event => runReopenStep(event, 'approve')}>第二步：任务创建者审批</button>}
              {rights.pa && <button type="button" className="btn btn-secondary" disabled={disabled}
                onClick={event => runReopenStep(event, 'execute')}>第三步：命题裁定者执行回退</button>}
            </div>
          </div>}
        </details>}
      </div>
    </section>
  )
}
