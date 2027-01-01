import { useActionTarget } from '../ActionFeedback'
import { ActionHint } from '../ActionHint'
import { shortWorkId, stateLabel, workLabel } from '../stages'
import { useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { WorkContext } from '../workNavigation'
import { getActorId, newIdempotencyKey } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link, useUnsavedChanges } from '../../../router'
import { submitCompareAction, type CompareOutcome } from '../compareActions'
import { RelationDraftPanel } from '../RelationDraftPanel'
import { RelationImpactBoard } from '../RelationImpactBoard'
import { rankFormalRelationReport } from '../relationImpact'
import { relationReview, type ReviewRow } from '../relationReview'
import { ErrorNotice, LoadingLine, PageHeader } from '../ui'
import { RecordSaveHint } from '../RecordSaveHint'
import {
  candidatesFor,
  loadRelationAdjudication,
  loadRelationAdjudicationContext,
  matchingCandidate,
  payloadProblems,
  saveRelationAdjudication,
  targetOf,
  toPayload,
  type AdjudicationContext,
  type Candidate,
  type Item,
  type Issue,
  type RecordView,
  type RelationSignature,
  type RelationTarget,
  type Report,
} from '../relationAdjudication'

const clausesText = (values: string[]) => values.join('\n')
const clausesArray = (value: string) => value.split('\n')

function signatureText(signature?: RelationSignature): string {
  return signature ? signature.type + '(' + signature.operands.join(', ') + ')' : ''
}

function targetSummary(target: RelationTarget): string {
  return [
    target.relationId,
    signatureText(target.signature),
  ].filter(Boolean).join(' · ')
}

function relationText(value: { expression?: string; signature?: RelationSignature | null } | null | undefined) {
  if (!value) return '—'
  const signature = signatureText(value.signature ?? undefined)
  return value.expression || signature || '—'
}

export function RelationAdjudicationPage({ workId }: { workId: string }) {
  const actor = useActorId()
  return actor && workId
    ? <Adjudication key={JSON.stringify([actor, workId])} actorId={actor} workId={workId} />
    : <section className="panel" data-relation-adjudication-page="work" data-work-id={workId}>
      <p className="notice action-required">请先选择主体和工作项</p>
    </section>
}

function Adjudication({ actorId, workId }: { actorId: string; workId: string }) {
  const workView = useContext(WorkContext)
  const readableName = workLabel(workView?.work?.assignment)
  const [context, setContext] = useState<AdjudicationContext | null>(null)
  const [record, setRecord] = useState<RecordView | null>(null)
  const [reports, setReports] = useState<Report[]>([])
  const [reportId, setReportId] = useState('')
  const [items, setItems] = useState<Item[]>([])
  const [issues, setIssues] = useState<Issue[]>([])
  const [selected, setSelected] = useState('')
  const board = useRef<HTMLDivElement>(null)
  const records = useRef<HTMLElement>(null)
  const [entry, goTo] = useState<{ id: string }>()
  useLayoutEffect(() => {
    if (!entry) return
    const form = records.current?.querySelector<HTMLElement>('[data-entry="' + entry.id + '"]')
    form?.scrollIntoView({ block: 'start' })
    form?.querySelector<HTMLElement>(entry.id.startsWith('issue-') ? 'input' : 'textarea')?.focus({ preventScroll: true })
  }, [entry])
  const actionTarget = useActionTarget()
  const [error, setError] = useState<unknown>(null)
  const [saving, setSaving] = useState(false)
  const [loading, setLoading] = useState(true)
  const [loadFailed, setLoadFailed] = useState(false)
  const [confirmedRecheck, setConfirmedRecheck] = useState(false)
  const [comparing, setComparing] = useState(false)
  const [draftEditing, setDraftEditing] = useState(false)
  const [generation, setGeneration] = useState(0)
  const mounted = useRef(false)
  const inFlight = useRef(false)
  const retry = useRef<{ fingerprint: string; key: string } | null>(null)

  useEffect(() => {
    mounted.current = true
    let active = true
    function current() {
      return active && getActorId() === actorId
    }
    setLoading(true)
    setLoadFailed(false)
    setError(null)
    async function load() {
      const nextContext = await loadRelationAdjudicationContext(workId, current)
      if (!current() || !nextContext) return
      setContext(nextContext)
      if (!nextContext.permissions.adjudicateRelation) {
        setRecord(null)
        setReports([])
        setItems([])
        setIssues([])
        setReportId('')
        setLoading(false)
        return
      }
      const data = await loadRelationAdjudication(nextContext, actorId, current)
      if (!current() || !data) return
      setRecord(data.record)
      setItems(data.record.items)
      setIssues(data.record.difficultIssues)
      setReports(data.reports)
      setReportId(data.record.reportId ?? data.reports.at(-1)?.reportId ?? '')
      setConfirmedRecheck(false)
      setSelected('')
      setLoading(false)
    }
    load().catch((failure: unknown) => {
      if (current()) {
        setError(failure)
        setLoadFailed(true)
        setLoading(false)
      }
    })
    return () => {
      active = false
      mounted.current = false
    }
  }, [workId, actorId, generation])

  const readOnly = !!context && (context.archived || context.state !== 'PENDING_RELATION_ADJUDICATION'
    || !context.permissions.adjudicateRelation)
  const report = reports.find((value) => value.reportId === reportId)
  const impactRanking = useMemo(
    () => context && report ? rankFormalRelationReport(report, context) : null,
    [context, report],
  )
  const candidates = useMemo(() => report ? candidatesFor(report, actorId) : [], [report, actorId])
  const review = useMemo(() => report && record && !readOnly ? relationReview(report, record, candidates) : null,
    [report, record, candidates, readOnly])
  const body = toPayload(reportId, items, issues)
  const problems = report ? payloadProblems(body, candidates) : []
  // 浏览报告不修改认定。仅在确认复核后才把新报告绑定计入待保存内容。
  const switchingReport = !!record?.reportId && record.reportId !== reportId
  const recheckRequired = switchingReport && !confirmedRecheck
  const contentChanged = !!record && JSON.stringify(body) !== JSON.stringify(
    toPayload(reportId, record.items, record.difficultIssues),
  )
  const dirty = contentChanged || (switchingReport && confirmedRecheck)
  const writable = !readOnly && !!record && !!report
  useUnsavedChanges(writable && dirty, '关系认定或疑难记录尚未保存，确定离开吗？', () => getActorId() === actorId)
  const busy = saving || !writable
  const available = candidates.filter(candidate => !candidate.blocked)
  const selectedTarget = available.find(candidate => candidate.key === selected)
    ?? (available.length === 1 ? available[0] : undefined)

  function editItem(index: number, value: Item) {
    setItems((previous) => previous.map((item, i) => i === index ? value : item))
    setError(null)
  }
  function editIssue(index: number, value: Issue) {
    setIssues((previous) => previous.map((issue, i) => i === index ? value : issue))
    setError(null)
  }
  function addItem(candidate: Candidate) {
    setSelected('')
    setItems((previous) => [...previous, { ...targetOf(candidate), method: 'REDRAW', guideClauses: [], reason: '' }])
    setError(null)
  }
  function addIssue(candidate: Candidate) {
    setSelected('')
    setIssues((previous) => [...previous, {
      ...targetOf(candidate), title: '', description: '', status: 'OPEN', guideClauses: [],
    }])
    setError(null)
  }

  function backToReview() {
    const focus = board.current?.querySelector<HTMLElement>('.rr45-focus')
    focus?.scrollIntoView({ block: 'start' })
    focus?.focus({ preventScroll: true })
  }

  function controls(row: ReviewRow) {
    const options = review?.optionsFor(row) ?? []
    if (!options.length) return null
    const current = options.find(c => !c.blocked && c.key === selected)
      ?? options.find(c => items.some(item => matchingCandidate(item, [c], item.sourceSubmissionId)))
      ?? options.find(c => !c.blocked)
    if (!current) return <p>涉及本人提交，须回避此项差异。</p>
    const item = items.findIndex(i => matchingCandidate(i, [current], i.sourceSubmissionId))
    const issue = issues.findIndex(i => matchingCandidate(i, [current]))
    return <div className="rr45-actions">
      <select value={current.key} aria-label="本处关系差异及来源" disabled={busy || comparing}
        onChange={event => setSelected(event.target.value)}>
        {options.map(c => <option key={c.key} disabled={c.blocked} value={c.key}>
          {c.sideUser} · {c.sideUser === row.a.userId ? row.left?.expression : row.right?.expression}
          {c.blocked ? '（须回避）' : items.some(i => matchingCandidate(i, [c], i.sourceSubmissionId)) ? '（已有记录）' : ''}
        </option>)}
      </select>
      <button type="button" disabled={busy || comparing} onClick={() => {
        if (item < 0) addItem(current)
        goTo({ id: 'item-' + (item < 0 ? items.length : item) })
      }}>{item < 0 ? '填写认定依据' : '查看认定记录'}</button>
      <button type="button" disabled={busy || comparing} onClick={() => {
        if (issue < 0) addIssue(current)
        goTo({ id: 'issue-' + (issue < 0 ? issues.length : issue) })
      }}>{issue < 0 ? '登记疑难' : '查看疑难'}</button>
    </div>
  }

  async function save() {
    if (!record || !writable || !dirty || problems.length || recheckRequired || inFlight.current
      || getActorId() !== actorId) return
    inFlight.current = true
    setSaving(true)
    setError(null)
    const fingerprint = JSON.stringify([record.etag, body])
    if (retry.current?.fingerprint !== fingerprint) {
      retry.current = { fingerprint, key: newIdempotencyKey() }
    }
    try {
      const next = await saveRelationAdjudication(context!, actorId, record.etag, retry.current.key, body)
      if (!mounted.current || getActorId() !== actorId) return
      setRecord(next)
      setItems(next.items)
      setIssues(next.difficultIssues)
      retry.current = null
    } catch (failure) {
      if (mounted.current && getActorId() === actorId) setError(failure)
    } finally {
      inFlight.current = false
      if (mounted.current && getActorId() === actorId) setSaving(false)
    }
  }

  useEffect(() => {
    if (!writable || !dirty || problems.length || recheckRequired || saving || error) return
    const timer = setTimeout(() => void save(), 850)
    return () => clearTimeout(timer)
  })

  async function generateReport() {
    if (!context || readOnly || comparing || saving || dirty || draftEditing || getActorId() !== actorId) return
    setComparing(true)
    setError(null)
    const outcome: CompareOutcome = await submitCompareAction({
      workId, round: 'RELATION', action: 'save-report', requestActor: actorId,
    })
    if (!mounted.current || getActorId() !== actorId) return
    if (outcome.kind === 'stale') { setComparing(false); return }
    if (outcome.kind === 'error') {
      setError(outcome.error)
      setComparing(false)
      return
    }
    setComparing(false)
    setGeneration((value) => value + 1)
  }

  const pendingHandover = (record?.handoverOpenIssues ?? [])
    .filter((issue) => !issues.some((own) => own.issueId && own.issueId === issue.issueId))

  return (
    <div className="page judge-page" data-relation-adjudication-page="work" data-work-id={workId}>
      <PageHeader
        title="关系裁定与定稿"
        subtitle={
          <>
            <Link to={`/platform/works/${encodeURIComponent(workId)}`} className="text-link" data-back>
              返回工作项概览
            </Link>
            <span className="work-heading-meta">
              {readableName && <span>{readableName}</span>}
              <span title={workId}>工作项 {shortWorkId(workId)}</span>
            </span>
          </>
        }
      />
      <ErrorNotice target={actionTarget} error={error} />
      {loading && <LoadingLine />}
      {!loading && !loadFailed && context && <>
        <section className="panel judge-start">
          <div className="section-head"><h2>核对关系版本</h2>
            <span className={readOnly ? 'badge badge-locked' : 'badge badge-muted'}>{stateLabel(context.state)}{readOnly && ' · 只读'}</span>
          </div>
          {!context.permissions.adjudicateRelation && <p className="notice notice-readonly" role="alert">
            当前账号未被分配为本工作项的关系裁定者。
          </p>}
          {context.permissions.adjudicateRelation && !readOnly && <div className="placeholder-actions">
            <button
              type="button"
              className={report ? 'btn btn-secondary' : 'btn btn-primary'}
              disabled={readOnly || comparing || saving || dirty || draftEditing || getActorId() !== actorId}
              onClickCapture={actionTarget.capture} onClick={() => void generateReport()}
            >{comparing ? '生成并保存中…' : report ? '另存一份正式报告' : '生成并保存正式报告'}</button>
            <button
              type="button"
              className="btn btn-secondary"
              disabled={loading || comparing || saving || dirty || draftEditing}
              onClickCapture={actionTarget.capture} onClick={() => setGeneration((value) => value + 1)}
            >刷新报告与认定</button>
            {(dirty || draftEditing) && <ActionHint>请先保存当前修改</ActionHint>}
          </div>}
          {context.permissions.adjudicateRelation && record && <div data-relation-report-panel>
            {reports.length > 0 && <label>正式比对报告
              <select
                value={reportId}
                disabled={saving || comparing || contentChanged || draftEditing}
                onChange={(event) => {
                  setReportId(event.target.value)
                  setSelected('')
                  setConfirmedRecheck(false)
                  setError(null)
                }}
              >
                <option value="" disabled={contentChanged}>请选择报告</option>
                {reportId && !report && <option value={reportId}>历史报告 {reportId}（请重新核对）</option>}
                {reports.map((value, i) => <option key={value.reportId} value={value.reportId} title={value.reportId}>
                  报告 {i+1} · {value.versions.length} 份提交{record.reportId === value.reportId ? ' · 已绑定认定' : ''}
                </option>)}
              </select>
            </label>}
            {!report && !readOnly && reports.length > 0 && <p className="next-step-note">
              请选择已有报告查看差异和认定记录。
            </p>}
            {!report && reports.length === 0 && <p className="next-step-note">{readOnly ? '暂无可查阅的报告。' :
              '先生成报告，再核对分歧、填写裁定依据和保存最终关系。'}</p>}
            {!!record.reportId && report && record.reportId !== reportId && !readOnly && <label>
              <input
                type="checkbox"
                checked={confirmedRecheck}
                disabled={saving || comparing}
                onChange={(event) => {
                  setConfirmedRecheck(event.target.checked)
                  setError(null)
                }}
              />已逐项核对新报告中的既有关系认定与疑难
            </label>}
            {report && <div data-relation-report={report.reportId}>
              {readOnly ? <ReportSummary report={report} /> :
                <div data-relation-impact-panel ref={board}>
                  <RelationImpactBoard actorId={actorId} workId={workId} ranking={impactRanking} reportId={report.reportId}
                    review={review ? { isSaved: review.isSaved, controls } : undefined} />
                  <details className="json-details"><summary>查看完整报告与提交记录</summary><ReportSummary report={report}/></details>
                </div>}
            </div>}
          </div>}
        </section>

        {context.permissions.adjudicateRelation && record && <>
          {(candidates.length > 0 || items.length > 0 || issues.length > 0 || pendingHandover.length > 0 || dirty) &&
          <section className="panel pp-review pp-paper" data-relation-adjudication-record ref={records}>
            <h2>差异认定与疑难</h2>
            {report && !readOnly && candidates.length > 0 && <>
              <p className="next-step-note">认定记录用于说明理由。请在下方草稿中带入或补画最终关系。</p>
              <div className="pp-targets"><label>选择差异及来源
              <select
                aria-label="新增关系认定目标"
                disabled={saving || comparing}
                value={selectedTarget?.key ?? ''}
                onChange={(event) => setSelected(event.target.value)}
              >
                {available.length !== 1 && <option value="">请选择差异及来源</option>}
                {candidates.map((candidate) => <option
                  key={candidate.key}
                  value={candidate.key}
                  disabled={candidate.blocked}
                >{candidate.label}{candidate.blocked ? '（须回避）' : ''}</option>)}
              </select></label>
              <button
                type="button"
                className="btn btn-secondary"
                disabled={!selectedTarget || busy || comparing || items.some(item => matchingCandidate(item, [selectedTarget]))}
                onClick={() => { if (selectedTarget) addItem(selectedTarget) }}
              >新增认定</button>
              <button
                type="button"
                className="btn btn-secondary"
                disabled={!selectedTarget || busy || comparing}
                onClick={() => { if (selectedTarget) addIssue(selectedTarget) }}
              >登记疑难</button></div>
            </>}

            {!!items.length && <h3>认定记录（{items.length}）</h3>}
            {items.map((item, index) => {
              const matched = matchingCandidate(
                item,
                candidates,
                item.method === 'ADOPT_ANNOTATOR' ? item.sourceSubmissionId : undefined,
              )
              return <article key={item.recordId ?? 'item-' + index} className="proposition-element rr-record" data-entry={'item-' + index}>
                {review && <button className="btn btn-ghost rr45-return" type="button" onClick={backToReview}>↑ 返回分歧</button>}
                {(readOnly || !matched) && <p>{matched?.label ?? item.differenceCode + ' · ' + targetSummary(item)
                  + ' · ' + item.versionUserIds.join(' / ')}</p>}
                {!readOnly && <TargetSelect
                  label="认定目标"
                  candidates={candidates}
                  chosen={matched?.key ?? ''}
                  disabled={busy || comparing}
                  onSelect={(candidate) => editItem(index, {
                    ...item,
                    ...targetOf(candidate),
                    sourceSubmissionId: item.method === 'ADOPT_ANNOTATOR'
                      ? candidate.submissionId
                      : undefined,
                  })}
                />}
                <label>认定方式<select
                  disabled={busy || comparing}
                  value={item.method}
                  onChange={(event) => {
                    const method = event.target.value as Item['method']
                    editItem(index, {
                      ...item,
                      method,
                      sourceSubmissionId: method === 'ADOPT_ANNOTATOR' ? matched?.submissionId : undefined,
                    })
                  }}
                >
                  <option value="REDRAW">自行重标</option>
                  <option
                    value="ADOPT_ANNOTATOR"
                    disabled={!matched?.submissionId && item.method !== 'ADOPT_ANNOTATOR'}
                  >采纳该标注员的关系</option>
                </select></label>
                {item.method === 'ADOPT_ANNOTATOR' && <label>采纳来源
                  <select
                    disabled={busy || comparing}
                    value={item.sourceSubmissionId ?? ''}
                    onChange={(event) => editItem(index, { ...item, sourceSubmissionId: event.target.value })}
                  >
                    <option value="">请选择来源版本</option>
                    {[...new Map(candidates.filter((candidate) => candidate.submissionId
                      && matchingCandidate(item, [candidate], candidate.submissionId))
                      .map((candidate) => [candidate.submissionId, candidate])).values()].map((candidate) =>
                      <option key={candidate.submissionId} value={candidate.submissionId}>
                        {candidate.sideUser} 的提交
                      </option>)}
                  </select>
                </label>}
                <label>指南条款（每行一条）<textarea
                  disabled={busy || comparing}
                  value={clausesText(item.guideClauses)}
                  onChange={(event) => editItem(index, { ...item, guideClauses: clausesArray(event.target.value) })}
                /></label>
                <label>裁定理由<textarea
                  disabled={busy || comparing}
                  value={item.reason}
                  onChange={(event) => editItem(index, { ...item, reason: event.target.value })}
                /></label>
                {!readOnly && <button
                  className="btn btn-ghost"
                  type="button"
                  disabled={busy || comparing}
                  onClick={() => {
                    setItems((previous) => previous.filter((_, i) => i !== index))
                    setError(null)
                  }}
                >移除此认定</button>}
              </article>
            })}

            {!!pendingHandover.length && <h3>待承接疑难（{pendingHandover.length}）</h3>}
            {pendingHandover.map((issue) => <article className="proposition-element" key={issue.issueId}>
              <strong>{issue.title}</strong>
              <p>{issue.description}</p>
              <p className="muted">
                原裁定者 {issue.sourceAdjudicatorId ?? '—'} · 原问题 {issue.issueId ?? '—'}
                · {issue.differenceCode} · {targetSummary(issue)}
                {issue.sourceRevision !== undefined ? ' · 原修订 ' + issue.sourceRevision : ''}
              </p>
              {!readOnly && <button
                type="button"
                className="btn btn-secondary"
                disabled={busy || comparing}
                onClick={() => {
                  setIssues((previous) => [...previous, { ...issue }])
                  setError(null)
                }}
              >承接此疑难</button>}
            </article>)}

            {!!issues.length && <h3>我的疑难（{issues.length}）</h3>}
            {issues.map((issue, index) => {
              const matched = matchingCandidate(issue, candidates)
              return <article key={issue.issueId ?? 'issue-' + index} className="proposition-element" data-entry={'issue-' + index}>
                {review && <button className="btn btn-ghost rr45-return" type="button" onClick={backToReview}>↑ 返回分歧</button>}
                <p>{matched?.label ?? issue.differenceCode + ' · ' + targetSummary(issue)
                  + ' · ' + issue.versionUserIds.join(' / ')}</p>
                {!readOnly && <TargetSelect
                  label="疑难定位"
                  candidates={candidates}
                  chosen={matched?.key ?? ''}
                  disabled={busy || comparing}
                  onSelect={(candidate) => editIssue(index, { ...issue, ...targetOf(candidate) })}
                />}
                <label>标题<input
                  disabled={busy || comparing}
                  value={issue.title}
                  onChange={(event) => editIssue(index, { ...issue, title: event.target.value })}
                /></label>
                <label>疑难说明<textarea
                  disabled={busy || comparing}
                  value={issue.description}
                  onChange={(event) => editIssue(index, { ...issue, description: event.target.value })}
                /></label>
                <label>状态<select
                  disabled={busy || comparing}
                  value={issue.status}
                  onChange={(event) => editIssue(index, {
                    ...issue,
                    status: event.target.value as Issue['status'],
                  })}
                >
                  <option value="OPEN">未决</option>
                  <option value="RESOLVED">已解决</option>
                </select></label>
                {issue.status === 'RESOLVED' && <label>专家裁决或处理结论<textarea
                  disabled={busy || comparing}
                  value={issue.resolution ?? ''}
                  onChange={(event) => editIssue(index, { ...issue, resolution: event.target.value })}
                /></label>}
                <label>指南条款（每行一条）<textarea
                  disabled={busy || comparing}
                  value={clausesText(issue.guideClauses)}
                  onChange={(event) => editIssue(index, { ...issue, guideClauses: clausesArray(event.target.value) })}
                /></label>
                {!readOnly && !issue.issueId && <button
                  type="button"
                  className="btn btn-ghost"
                  disabled={busy || comparing}
                  onClick={() => {
                    setIssues((previous) => previous.filter((_, i) => i !== index))
                    setError(null)
                  }}
                >移除尚未保存的疑难</button>}
                {issue.issueId && <p className={issue.status === 'OPEN' ? 'lock-warning' : 'muted'}>
                  {issue.issueId}{issue.status === 'OPEN' && ' · 请先解决此项，再定稿。'}
                </p>}
              </article>
            })}

            {!readOnly && (dirty || items.length > 0 || issues.length > 0 || !!record.savedAt) && <>
              {dirty && problems.length > 0 && <ul role="status" className="notice action-required">
                {problems.map((problem) => <li key={problem}>{problem}</li>)}
              </ul>}
              <button
                type="button"
                className="btn btn-primary"
                disabled={busy || comparing || !dirty || !!problems.length || recheckRequired}
                onClickCapture={actionTarget.capture} onClick={() => void save()}
              >{saving ? '保存中…' : '保存关系认定和疑难'}</button>
              <RecordSaveHint saving={saving} dirty={dirty} savedAt={record.savedAt} hasReport={!!report}
                recheckRequired={recheckRequired} incomplete={problems.length > 0} failed={!!error} />
            </>}
          </section>}

          <RelationDraftPanel
            workId={workId}
            actorId={actorId}
            readOnly={readOnly}
            candidates={candidates}
            report={report} context={context}
            onEditing={setDraftEditing}
          />
        </>}
      </>}
    </div>
  )
}

function ReportSummary({ report }: { report: Report }) {
  const versions = report.versions ?? []
  const comparisons = report.comparisons ?? []
  const presence = Array.isArray(report.presence) ? report.presence : []
  return (
    <div data-relation-report={report.reportId}>
      <p className="hint">
        报告 <code>{report.reportId}</code> · 轮次 {report.round} · 提交集合摘要{' '}
        <code>{report.submissionSetDigest || '—'}</code>
      </p>
      <details className="json-details" open={comparisons.length <= 2}>
        <summary>版本快照（{versions.length}）</summary>
        <div className="table-wrap">
          <table className="data-table">
            <thead><tr><th>标注员</th><th>草稿</th><th>修订</th><th>提交</th><th>关系</th></tr></thead>
            <tbody>
              {versions.map((version) => <tr key={version.userId}>
                <td>{version.userId || '—'}</td>
                <td><code>{version.draftId || '—'}</code></td>
                <td>{version.revision ?? '—'}</td>
                <td><code>{version.submissionId || '—'}</code></td>
                <td>
                  {(version.relations ?? []).length > 0
                    ? <ul className="endpoint-list">{(version.relations ?? []).map((relation, index) =>
                      <li key={relation.relationId ?? index}>
                        <code>{relation.relationId || '—'}</code> {relationText(relation)}
                      </li>)}</ul>
                    : '—'}
                </td>
              </tr>)}
            </tbody>
          </table>
        </div>
      </details>
      <h3 className="sub-heading">两两关系差异</h3>
      {comparisons.length === 0
        ? <p className="muted">暂无两两关系比对差异</p>
        : <div className="workflow-stack">
          {comparisons.map((comparison, index) => <details
            key={`${comparison.leftUserId}-${comparison.rightUserId}-${index}`}
            className="json-details"
            open={comparisons.length <= 2}
          >
            <summary>
              {comparison.leftUserId} ↔ {comparison.rightUserId} · 差异{' '}
              {(comparison.differences ?? []).length} 项
            </summary>
            {(comparison.differences ?? []).length > 0
              ? <div className="table-wrap">
                <table className="data-table">
                  <thead><tr><th>差异码</th><th>左侧</th><th>右侧</th></tr></thead>
                  <tbody>
                    {(comparison.differences ?? []).map((difference, diffIndex) => <tr key={diffIndex}>
                      <td><code>{difference.code || '—'}</code></td>
                      <td>{relationText(difference.left)}</td>
                      <td>{relationText(difference.right)}</td>
                    </tr>)}
                  </tbody>
                </table>
              </div>
              : <p className="hint">两版关系完全一致</p>}
          </details>)}
        </div>}
      <details className="json-details">
        <summary>版本存在性（presence）· {presence.length} 项</summary>
        {presence.length === 0
          ? <p className="muted">各版本关系签名一致，无需列出差异项</p>
          : <pre className="code-block">{JSON.stringify(presence, null, 2)}</pre>}
      </details>
    </div>
  )
}

function TargetSelect({ label, candidates, chosen, disabled, onSelect }: {
  label: string
  candidates: Candidate[]
  chosen: string
  disabled: boolean
  onSelect: (candidate: Candidate) => void
}) {
  return <label>{label}<select
    value={chosen}
    disabled={disabled}
    onChange={(event) => {
      const candidate = candidates.find((entry) => entry.key === event.target.value && !entry.blocked)
      if (candidate) onSelect(candidate)
    }}
  >
    <option value="">选择或复核实际差异</option>
    {candidates.map((candidate) => <option
      key={candidate.key}
      value={candidate.key}
      disabled={candidate.blocked}
    >{candidate.label}{candidate.blocked ? '（须回避）' : ''}</option>)}
  </select></label>
}
