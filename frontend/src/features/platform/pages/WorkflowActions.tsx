import { ActionFeedback, useActionTarget } from '../ActionFeedback'
import { ActionHint } from '../ActionHint'
import type { workRights } from '../stages'
import { useEffect, useState, type FormEvent } from 'react'
import { apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { submitWorkflowAction } from '../workflowActions'
import { ErrorNotice } from '../ui'
import { REOPEN_STATUS_LABELS, listReopenRequests, rememberReopenRequest, updateReopenStatus, type ReopenRecord } from '../reopenStore'

type WorkflowActionsProps = {
  canAdvance: boolean
  rights: ReturnType<typeof workRights>
  workId: string
  state: string
  etag?: string
  submissionDigest?: string | null
  relationSubmissionDigest?: string | null
  assignment?: {
    proposition?: { annotatorIds?: string[]; adjudicatorId?: string | null }
    relation?: { annotatorIds?: string[]; adjudicatorId?: string | null }
  }
  onChanged: () => void
}

export function relationStaffGap(team?: {annotatorIds?: string[]; adjudicatorId?: string | null}) {
  const missing = Math.max(0, 2 - new Set(team?.annotatorIds ?? []).size)
  return [missing ? missing + ' 名关系标注员' : '', team?.adjudicatorId ? '' : '1 名关系裁定者'].filter(Boolean).join('和')
}

type ActionError = { label: string; error: unknown }
type ActionResult = { label: string; data: unknown }

type RoundName = 'PROPOSITION' | 'RELATION'
type Candidates = { annotators: string[]; adjudicators: string[]; started: boolean }
type Directory = Record<RoundName, Candidates>

function StaffPicker({ label, ids, selected, multiple, locked = [], onChange }: {
  label: string; ids: string[]; selected: string[]; multiple?: boolean
  locked?: string[]; onChange: (ids: string[]) => void
}) {
  const [query, setQuery] = useState('')
  const options = [...new Set([...ids,...selected])]
  const shown = options.filter(id => id.toLowerCase().includes(query.trim().toLowerCase()))
  return <fieldset className="staff-picker">
    <legend>{label} <span>{multiple ? '多选' : '单选'}</span></legend>
    <div className="staff-summary">
      <span>{multiple ? '已选 ' + selected.length + ' 人' : selected[0] || '暂未指定'}</span>
      <button type="button" className="text-link" disabled={!selected.some(id => !locked.includes(id))}
        onClick={() => onChange(selected.filter(id => locked.includes(id)))}>清除选择</button>
    </div>
    {options.length > 6 && <input type="search" aria-label={'搜索' + label} placeholder="搜索账号"
      value={query} onChange={e => setQuery(e.target.value)} />}
    <div className="staff-options">
      {shown.map(id => {
        const checked = selected.includes(id)
        const missing = !ids.includes(id)
        const fixed = locked.includes(id)
        return <label key={id} className="staff-option" data-checked={checked} data-missing={missing} data-locked={fixed}>
          <input type={multiple ? 'checkbox' : 'radio'} name={multiple ? 'staff-annotators' : 'staff-judge'}
            value={id} checked={checked} disabled={fixed || missing && !multiple}
            onChange={() => onChange(!multiple ? [id] : checked ? selected.filter(x => x !== id) : [...selected,id])} />
          <span>{id}</span>{(missing || fixed) && <small>{missing ? '账号不可用' : '已锁定'}</small>}
        </label>
      })}
      {!shown.length && <span className="hint">{query ? '没有匹配的账号' : '暂无可选账号'}</span>}
    </div>
  </fieldset>
}

function parseClauses(raw: string): string[] {
  return raw
    .split(/[\n,，;；]+/)
    .map((item) => item.trim())
    .filter(Boolean)
}

export function WorkflowActions({
  rights,
  canAdvance,
  workId,
  state,
  etag,
  submissionDigest,
  relationSubmissionDigest,
  assignment,
  onChanged,
}: WorkflowActionsProps) {
  const actorId = useActorId()
  const [busy, setBusy] = useState<string | null>(null)
  const actionTarget = useActionTarget()
  const [actionError, setActionError] = useState<ActionError | null>(null)
  const [actionResult, setActionResult] = useState<ActionResult | null>(null)

  const nextIsRelation = ['PENDING_PROPOSITION_ADJUDICATION', 'PENDING_RELATION_ANNOTATION', 'PENDING_RELATION_ADJUDICATION'].includes(state)
  const missingPeople = relationStaffGap(assignment?.relation)
  const [round, setRound] = useState<RoundName>(() =>
    nextIsRelation || (state === 'PENDING_ELEMENT_ANNOTATION' && missingPeople) ? 'RELATION' : 'PROPOSITION')
  useEffect(() => { if (nextIsRelation) setRound('RELATION') }, [workId, nextIsRelation])
  const [annotatorIds, setAnnotatorIds] = useState<string[]>([])
  const [adjudicatorId, setAdjudicatorId] = useState('')
  const [coAssignmentAcknowledged, setCoAssignmentAcknowledged] = useState(false)
  const [assignmentReason, setAssignmentReason] = useState('')

  const [freezeConfirm, setFreezeConfirm] = useState(false)
  const freezeDigest = submissionDigest ?? ''
  const [freezeReason, setFreezeReason] = useState('')
  const [freezeClauses, setFreezeClauses] = useState('')
  const [noIssueAcknowledged, setNoIssueAcknowledged] = useState(false)

  const [finalizeConfirm, setFinalizeConfirm] = useState(false)
  const finalizeDigest = relationSubmissionDigest ?? ''
  const [finalizeNoRelationConfirmed, setFinalizeNoRelationConfirmed] = useState(false)

  const [reopenReqId, setReopenReqId] = useState('')
  const [reopenReason, setReopenReason] = useState('')
  const [reopenImpact, setReopenImpact] = useState('')
  const [reopenRecords, setReopenRecords] = useState<ReopenRecord[]>([])

  useEffect(() => {
    setReopenRecords(listReopenRequests(workId))
  }, [workId, actorId])

  const assign = rights.owner && state !== 'FINALIZED'
  const [roster, setRoster] = useState<{ key: string; data: Directory }>()
  const [rosterError, setRosterError] = useState<unknown>(null)
  const [rosterLoading, setRosterLoading] = useState(false)
  const [refreshRoster, setRefreshRoster] = useState(0)
  const directoryKey = JSON.stringify([actorId, workId, state, etag])
  const candidates = roster?.key === directoryKey ? roster.data[round] : undefined
  const fullStaff = round === 'PROPOSITION' || candidates?.started
  const assigned = round === 'PROPOSITION' ? assignment?.proposition : assignment?.relation
  const assignedIds = JSON.stringify(assigned?.annotatorIds ?? [])
  const judge = assigned?.adjudicatorId ?? ''
  useEffect(() => {
    if (!assign || !rights.writable) return
    let active = true
    setRosterLoading(true)
    setRosterError(null)
    apiRequest<Directory>('annotation/works/' + encodeURIComponent(workId) + '/assignment-candidates')
      .then(data => { if (active) setRoster({ key: directoryKey, data }) })
      .catch(() => { if (active) setRosterError(new Error('未能读取本轮账号，请刷新名单后重试。')) })
      .finally(() => { if (active) setRosterLoading(false) })
    return () => { active = false }
  }, [directoryKey, assign, rights.writable, workId, refreshRoster])

  useEffect(() => {
    setAnnotatorIds(JSON.parse(assignedIds) as string[])
    setAdjudicatorId(judge)
    setAssignmentReason('')
    setCoAssignmentAcknowledged(false)
    setActionError(prev => prev?.label === '人员分配' ? null : prev)
  }, [round, workId, actorId, assignedIds, judge])

  useEffect(() => {
    setActionResult(prev => prev?.label === '人员分配' ? null : prev)
  }, [round, workId])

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
    const ids = annotatorIds
    if (!candidates || rosterLoading || rosterError) return
    if (ids.some(id => !candidates.annotators.includes(id)) ||
        (adjudicatorId && !candidates.adjudicators.includes(adjudicatorId))) {
      return failLocal('人员分配', '选中人员中有账号已停用或不再具备对应身份，请核对当前名单。')
    }
    if (ids.length < (fullStaff ? 2 : 1)) {
      return failLocal('人员分配', fullStaff ? '请至少选择 2 名标注员。' : '请至少选择 1 名标注员。')
    }
    if (fullStaff && !adjudicatorId) return failLocal('人员分配', '请选择 1 名裁定者。')
    if (adjudicatorId && ids.includes(adjudicatorId) && !coAssignmentAcknowledged) {
      return failLocal('人员分配', '请确认允许同一人兼任，或另选裁定者。')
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
  const propositionSubmitRedirect = state === 'PENDING_ELEMENT_ANNOTATION'
  const propositionAdjudication = state === 'PENDING_PROPOSITION_ADJUDICATION'
  const freeze = propositionAdjudication && rights.pa
  const finalize = relationAdjudication && rights.ra
  const reopen = (rights.ra || rights.owner || rights.pa) && (relationSubmitRedirect || relationAdjudication)
  const advance = rights.manual && ((propositionSubmitRedirect && rights.pa) || (relationSubmitRedirect && rights.ra))
  if (!rights.writable || (!assign && !advance && !freeze && !finalize && !reopen && !actionResult)) return null

  return (
    <div className="flow-actions" aria-busy={!!busy}>
      <ErrorNotice target={actionTarget} error={actionError?.error} />
      {actionResult && (
        <ActionFeedback target={actionTarget} error={actionResult}>
        <div className="workflow-result" role="status">
          <div className="badge-row">
            <span className="badge badge-ok">操作成功：{actionResult.label}</span>
          </div>
          {reopenReqId && actionResult.label.includes('回退') && <p>回退申请编号 <code>{reopenReqId}</code></p>}
        </div>
        </ActionFeedback>
      )}

      <div className="workflow-stack">
        {advance && <div className="flow-advance form-actions">
          <button id="advance-control" type="button" className="btn btn-primary" disabled={disabled || !canAdvance}
            onClickCapture={actionTarget.capture} onClick={confirmAdvance}>
            {busy === '人工确认推进' ? '正在推进…' : propositionSubmitRedirect ? '确认进入命题裁定' : '确认进入关系裁定'}
          </button>
          {!canAdvance && <ActionHint>收齐本轮提交后可推进</ActionHint>}
        </div>}

        {assign && <section className="flow-section flow-assign">
          <h3 className="sub-heading">人员分配与补位</h3>
          <form className="staff-form" onSubmitCapture={actionTarget.capture} onSubmit={submitAssignment}>
            <div className="staff-toolbar">
              <div role="group" aria-label="分配轮次" className="staff-rounds">
                {(['PROPOSITION', 'RELATION'] as const).map(name =>
                  <button type="button" key={name} aria-pressed={round === name} disabled={!!busy}
                    onClick={() => setRound(name)}>{name === 'PROPOSITION' ? '命题轮' : '关系轮'}</button>)}
              </div>
              <button type="button" className="btn btn-secondary" disabled={!!busy || rosterLoading}
                onClick={() => setRefreshRoster(n => n + 1)}>{rosterLoading ? '读取中…' : '刷新名单'}</button>
            </div>
            <ErrorNotice inline error={rosterError} />
            {candidates && <>
              <fieldset className="staff-grid" disabled={!!busy || rosterLoading}>
                <StaffPicker key={round + '-ann'} label="标注员" multiple ids={candidates.annotators}
                  selected={annotatorIds} locked={candidates.started ? assigned?.annotatorIds : []}
                  onChange={ids => { setAnnotatorIds(ids); setCoAssignmentAcknowledged(false) }} />
                <StaffPicker key={round + '-adj'} label="裁定者" ids={candidates.adjudicators}
                  selected={adjudicatorId ? [adjudicatorId] : []}
                  onChange={ids => { setAdjudicatorId(ids[0] ?? ''); setCoAssignmentAcknowledged(false) }} />
              </fieldset>
              <p className="next-step-note">{fullStaff ? '本轮至少需要 2 名标注员和 1 名裁定者。' : '关系轮可先分配 1 名标注员，冻结命题前需补齐 2 名标注员和 1 名裁定者。'}
                {candidates.started && '本轮已开始，原标注员不可移除，可继续补充人员。'}</p>
              {adjudicatorId && annotatorIds.includes(adjudicatorId) && <label className="checkbox">
                <input type="checkbox" checked={coAssignmentAcknowledged} disabled={!!busy}
                  onChange={event => setCoAssignmentAcknowledged(event.target.checked)} />
                <span className={coAssignmentAcknowledged ? undefined : 'lock-warning'}>确认允许 {adjudicatorId} 兼任标注员与裁定者</span>
              </label>}
              <div className="staff-footer">
                <label className="field">
                  <span>变更原因（可选）</span>
                  <input value={assignmentReason} maxLength={500} disabled={!!busy}
                    onChange={event => setAssignmentReason(event.target.value)}
                    placeholder="说明本轮调整的原因，限 500 字" autoComplete="off" />
                </label>
                <button type="submit" className="btn btn-primary" disabled={disabled || rosterLoading || !!rosterError}>
                  {busy === '人员分配' ? '提交中…' : '提交人员分配'}
                </button>
              </div>
            </>}
          </form>
        </section>}

        {freeze && <section className="flow-section flow-freeze">
          <h3 className="sub-heading">命题冻结</h3>
          {missingPeople ? <p className="notice action-required">还缺 {missingPeople}。{assign ? '请在上方的关系轮补齐人员。' : '请联系任务创建者补齐人员，再刷新页面冻结命题。'}</p>
            : <p className="hint">两项均留空，将沿用统一裁定稿中已保存的依据。</p>}
          <form className="form-grid" onSubmitCapture={actionTarget.capture} onSubmit={submitFreeze}>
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
              <span>我确认冻结，<strong className="lock-warning">冻结后命题不可再修改</strong></span>
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={noIssueAcknowledged}
                onChange={(event) => setNoIssueAcknowledged(event.target.checked)}
              />
              <span>仅在全文没有争议焦点（IS）时勾选</span>
            </label>
            <div className="form-actions field-wide">
              {missingPeople ? <ActionHint>还缺 {missingPeople}</ActionHint>
                : !freezeConfirm && <ActionHint>请先勾选确认冻结</ActionHint>}
              <button type="submit" className="btn btn-primary" disabled={disabled || !!missingPeople || !freezeConfirm}>
                确认冻结命题集
              </button>
            </div>
          </form>
        </section>}

        {finalize && <section className="flow-section flow-finalize">
          <h3 className="sub-heading">关系定稿</h3>
          <p className="next-step-note">
            请确认最终关系草稿与采纳记录一致，并已核查最新图示。
          </p>
          <form className="form-grid" onSubmitCapture={actionTarget.capture} onSubmit={submitFinalize}>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={finalizeConfirm}
                onChange={(event) => setFinalizeConfirm(event.target.checked)}
              />
              <span>我确认定稿，<strong className="lock-warning">定稿后关系不可再修改</strong></span>
            </label>
            <label className="checkbox">
              <input
                type="checkbox"
                checked={finalizeNoRelationConfirmed}
                onChange={(event) => setFinalizeNoRelationConfirmed(event.target.checked)}
              />
              <span>仅在没有关系且无采纳认定时，确认无关系定稿</span>
            </label>
            <div className="form-actions field-wide">
              {!finalizeConfirm && <ActionHint>请先勾选确认定稿</ActionHint>}
              <button type="submit" className="btn btn-primary" disabled={disabled || !finalizeConfirm}>
                确认关系定稿
              </button>
            </div>
          </form>
        </section>}

        {reopen && <section className="flow-section flow-reopen">
          <h3 className="sub-heading">定稿前回退申请</h3>
          <p className="notice notice-warn">关系裁定者提出申请，任务创建者审批，命题裁定者执行。请将申请编号交给下一位处理人。</p>
          {rights.ra && <form className="form-grid" onSubmitCapture={actionTarget.capture} onSubmit={submitReopenRequest}>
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
                提交回退申请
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
          {rights.ra && reopenReqId && <p className="notice notice-info" role="status">申请编号 <code>{reopenReqId}</code>，请交给任务创建者审批。</p>}
          {(rights.owner || rights.pa) && <div className="form-grid">
            <label className="field field-wide">
              <span>回退申请编号</span>
              <input required value={reopenReqId} onChange={event => setReopenReqId(event.target.value)}
                placeholder="填写本工作项的申请编号" autoComplete="off"/>
            </label>
            <div className="form-actions field-wide">
              {rights.owner && <button type="button" className="btn btn-secondary" disabled={disabled}
                onClickCapture={actionTarget.capture} onClick={event => runReopenStep(event, 'approve')}>审批回退申请</button>}
              {rights.pa && <button type="button" className="btn btn-secondary" disabled={disabled}
                onClickCapture={actionTarget.capture} onClick={event => runReopenStep(event, 'execute')}>执行回退</button>}
            </div>
          </div>}
        </section>}
      </div>
    </div>
  )
}
