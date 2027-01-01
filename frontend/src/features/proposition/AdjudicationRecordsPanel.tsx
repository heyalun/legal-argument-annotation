import { useActionTarget } from '../platform/ActionFeedback'
import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { getActorId, newIdempotencyKey } from '../../api/client'
import { Link, useRouter } from '../../router'
import { ErrorNotice, LoadingLine } from '../platform/ui'
import { ActionHint } from '../platform/ActionHint'
import { RecordSaveHint } from '../platform/RecordSaveHint'
import { candidatesFor, loadAdjudication, matchingCandidate, payloadProblems,
  saveAdjudication, targetOf, toPayload, type Candidate, type Item, type Issue, type RecordView, type Report } from './adjudication'
import type { ReasoningContext } from './workView'
import { DisagreementMap } from './DisagreementMap'
import { buildHeatMap, conflictFor, differenceNames, reviewProgress, type HeatCell } from './disagreement'

const clausesText = (values: string[]) => values.join('\n')
const clausesArray = (value: string) => value.split('\n')

// Both annotators can use the same local element ID. Remember the chosen
// side while editing without persisting a source for a REDRAW decision.
type EditingItem = Item & { chosenSide?: string }
type EditingIssue = Issue & { chosenSide?: string }

export function AdjudicationRecordsPanel({ source, actorId, renderEditor, editorBusy, onDirty }: {
  source: ReasoningContext; actorId: string; editorBusy: boolean; onDirty?: (dirty: boolean) => void
  renderEditor?: (report?: Report, jump?: { start16: number }, back?: () => void) => ReactNode
}) {
  const { location } = useRouter()
  const preferred = location.query.get('report')
  const preferredUnit = Number(location.query.get('unit'))
  const [jump, setJump] = useState<{ start16: number }>()
  const [targetRow, goToRow] = useState<{ id: string }>()
  const mapBox = useRef<HTMLDivElement>(null)
  const review = useRef<HTMLElement>(null)
  const [record, setRecord] = useState<RecordView | null>(null)
  const [reports, setReports] = useState<Report[]>([])
  const [reportId, setReportId] = useState('')
  const [items, setItems] = useState<EditingItem[]>([])
  const [issues, setIssues] = useState<EditingIssue[]>([])
  const [selected, setSelected] = useState('')
  const actionTarget = useActionTarget()
  const [error, setError] = useState<unknown>(null)
  const [dirty, setDirty] = useState(false)
  const [saving, setSaving] = useState(false)
  const [loadFailed, setLoadFailed] = useState(false)
  const [confirmedRecheck, setConfirmedRecheck] = useState(false)
  const mounted = useRef(false)
  const inFlight = useRef(false)
  const retry = useRef<{ fingerprint: string; key: string } | null>(null)
  const readOnly = source.archived || source.state !== 'PENDING_PROPOSITION_ADJUDICATION'
    || !source.permissions.adjudicateProposition

  useEffect(() => {
    mounted.current = true
    let active = true
    function current() { return active && getActorId() === actorId }
    loadAdjudication(source, actorId, current).then(data => {
      if (!current() || !data) return
      setRecord(data.record)
      setItems(data.record.items)
      setIssues(data.record.difficultIssues)
      setReports(data.reports)
      // A deep link can select an authorized report but must never rebind existing decisions.
      const entry = data.reports.find(r => r.reportId === preferred)
      setReportId(data.record.reportId ?? entry?.reportId ?? data.reports.at(-1)?.reportId ?? '')
    }).catch((failure: unknown) => {
      if (current()) { setError(failure); setLoadFailed(true) }
    })
    return () => { active = false; mounted.current = false }
  }, [source, actorId])

  const report = reports.find(value => value.reportId === reportId)
  useEffect(() => { onDirty?.(dirty || saving) }, [dirty, saving, onDirty])
  const candidates = useMemo(() => report ? candidatesFor(report, actorId) : [], [report, actorId])
  const showMap = !readOnly && !!renderEditor
  const map = useMemo(() => report && showMap ? buildHeatMap(source, report) : null, [report, source, showMap])
  const progress = useMemo(() => map && report && record ? reviewProgress(map, report, record) : undefined,
    [map, report, record])
  useLayoutEffect(() => {
    if (!targetRow) return
    const row = review.current?.querySelector<HTMLElement>('[data-entry="' + targetRow.id + '"]')
    row?.scrollIntoView({ block: 'start' })
    row?.querySelector<HTMLElement>(targetRow.id.startsWith('issue-') ? 'input' : 'textarea')?.focus({ preventScroll: true })
  }, [targetRow])
  const body = toPayload(reportId, items, issues)
  const problems = report ? payloadProblems(body, candidates) : []
  const recheckRequired = !!record?.reportId && record.reportId !== reportId && !confirmedRecheck
  const writable = !readOnly && !!record && !!report
  const busy = saving || !writable
  const selectedTarget = candidates.find(candidate => candidate.key === selected && !candidate.blocked)

  function changed() { setDirty(true); setError(null) }
  function editItem(index: number, value: EditingItem) {
    setItems(previous => previous.map((item, i) => i === index ? value : item))
    changed()
  }
  function editIssue(index: number, value: EditingIssue) {
    setIssues(previous => previous.map((issue, i) => i === index ? value : issue))
    changed()
  }
  function addItem(candidate: Candidate) {
    setSelected('')
    setItems(previous => [...previous, { ...targetOf(candidate), chosenSide: candidate.sideUser, method: 'REDRAW', guideClauses: [], reason: '' }])
    changed()
  }
  function addIssue(candidate: Candidate) {
    setSelected('')
    setIssues(previous => [...previous, { ...targetOf(candidate), chosenSide: candidate.sideUser, title: '', description: '', status: 'OPEN', guideClauses: [] }])
    changed()
  }
  function backToMap() {
    mapBox.current?.scrollIntoView({ block: 'start' })
    mapBox.current?.querySelector<HTMLElement>('.dm-tile[aria-pressed=true]')?.focus({ preventScroll: true })
  }
  function showActions(cell: HeatCell) {
    const options = candidates.filter(c => conflictFor(cell, c))
    const locate = <button type="button" disabled={editorBusy} onClick={() => setJump({ start16: cell.start16 })}>定位裁定稿</button>
    if (!options.length) return locate
    const resolved = (c: Candidate) => progress?.resolved.has(conflictFor(cell, c)!)
    const recorded = (c: Candidate) => items.some(item => matchingCandidate(item, [c], item.sourceSubmissionId))
    const active = options.find(c => !c.blocked && c.key === selected)
      ?? options.find(c => !c.blocked && !resolved(c))
      ?? options.find(recorded) ?? options.find(c => !c.blocked)
    if (!active) return <>{locate}<small>本处分歧涉及本人提交，须回避。</small></>
    const itemIndex = items.findIndex(item => matchingCandidate(item, [active], item.sourceSubmissionId))
    const issueIndex = issues.findIndex(issue => matchingCandidate(issue, [active]))
    const done = cell.conflicts.filter(diff => progress?.resolved.has(diff)).length
    return <>{locate}<div className="dm-targets">
      {cell.conflicts.length > 1 && <small>本句已认定 {done} / {cell.conflicts.length} 项</small>}
      <select value={active.key} aria-label="本句差异及来源" disabled={busy}
        onChange={event => setSelected(event.target.value)}>
        {options.map(c => {
          const mark = cell.marks.find(m => m.user === c.sideUser && m.mark.elementId === c.elementId)?.mark
          return <option key={c.key} value={c.key} disabled={c.blocked}>
            {differenceNames[c.differenceCode]} · {c.sideUser} {mark && 'P' + mark.displayNo + ' ' + mark.typeCode}
            {' / 对照 ' + c.versionUserIds.find(id => id !== c.sideUser)}
            {c.blocked ? '（须回避）' : recorded(c) ? '（已有记录）' : resolved(c) ? '（对方已有认定）' : ''}
          </option>
        })}
      </select>
      <button type="button" className="dm-primary" disabled={busy} onClick={() => {
        if (itemIndex < 0) addItem(active)
        goToRow({ id: 'item-' + (itemIndex < 0 ? items.length : itemIndex) })
      }}>{itemIndex < 0 ? '填写认定依据' : '查看认定记录'}</button>
      <button type="button" disabled={busy} onClick={() => {
        if (issueIndex < 0) addIssue(active)
        goToRow({ id: 'issue-' + (issueIndex < 0 ? issues.length : issueIndex) })
      }}>{issueIndex < 0 ? '登记疑难' : '查看疑难'}</button>
    </div></>
  }

  async function save() {
    if (!record || !writable || !dirty || problems.length || recheckRequired || inFlight.current || getActorId() !== actorId) return
    inFlight.current = true
    setSaving(true); setError(null)
    const fingerprint = JSON.stringify([record.etag, body])
    if (retry.current?.fingerprint !== fingerprint) {
      retry.current = { fingerprint, key: newIdempotencyKey() }
    }
    try {
      const next = await saveAdjudication(source, actorId, record.etag, retry.current.key, body)
      if (!mounted.current || getActorId() !== actorId) return
      setRecord(next); setItems(next.items); setIssues(next.difficultIssues); setDirty(false)
      retry.current = null
    } catch (failure) {
      if (mounted.current && getActorId() === actorId) setError(failure)
    } finally {
      inFlight.current = false
      if (mounted.current && getActorId() === actorId) setSaving(false)
    }
  }

  // Coalesce edits. Do not automatically retry delivery failures or save incomplete rows.
  useEffect(() => {
    if (!writable || !dirty || problems.length || recheckRequired || saving || error) return
    const timer = setTimeout(() => void save(), 850)
    return () => clearTimeout(timer)
  })

  const handovers = record?.handoverOpenIssues.filter(issue => !issues.some(own => own.issueId === issue.issueId)) ?? []
  function excerpt(candidate?: Candidate) {
    const el = candidate && report?.versions.find(v => v.userId === candidate.sideUser)?.elements?.find(e => e.elementId === candidate.elementId)
    return el ? source.reasoningText.slice(el.start16, el.end16) : ''
  }
  return <>
  {map && <div className="pp-paper dm-wrap" ref={mapBox}>
    <DisagreementMap key={reportId} source={source} map={map} saved={progress?.saved} actions={showActions} discuss
      initialUnit={reportId === preferred && Number.isInteger(preferredUnit) ? preferredUnit : undefined}/>
    {preferred && preferred !== reportId && <p className="notice notice-warn">已保留原认定绑定的报告，切换报告须在下方复核。</p>}
  </div>}
  {renderEditor?.(report, jump, map ? backToMap : undefined)}
  <section className="pp-paper pp-review" data-proposition-adjudication ref={review}>
    <h2>差异认定与疑难</h2>
    <ErrorNotice target={actionTarget} error={error} />
    {!record && !loadFailed && <LoadingLine />}
    {record && <>
      {readOnly ? <ActionHint state="readonly">当前认定记录只读</ActionHint> :
        <p className="next-step-note">认定记录与上方的裁定稿分开保存。</p>}
      <label>当前正式比对报告
        <select value={reportId} disabled={saving || readOnly} onChange={event => {
          setReportId(event.target.value); setSelected(''); setConfirmedRecheck(false); setJump(undefined); changed()
        }}>
          <option value="">请选择报告</option>
          {reportId && !report && <option value={reportId}>历史报告 {reportId}（请重新核对）</option>}
          {reports.map(value => <option key={value.reportId} value={value.reportId}>{value.reportId} · 当前有效</option>)}
        </select>
      </label>
      {!report && !readOnly && <ActionHint>请在<Link to={'/platform/works/' + encodeURIComponent(source.workId) + '/compare'}
        className="text-link">比对裁定页面</Link>保存当前报告，再选择报告并逐项核对已有认定。</ActionHint>}
      {!!record.reportId && report && record.reportId !== reportId && !readOnly && <label>
        <input type="checkbox" checked={confirmedRecheck} disabled={saving} onChange={event => {
          setConfirmedRecheck(event.target.checked); changed()
        }} />已逐项核对新报告中的既有认定与疑难
      </label>}
      {report && !readOnly && !candidates.length && <p className="hint">当前报告没有需定位的差异。</p>}
      {report && !readOnly && candidates.length > 0 && <>
        <div className="pp-targets">
        <label>选择差异及来源
        <select aria-label="新增认定目标" disabled={saving} value={selected} onChange={event => setSelected(event.target.value)}>
          <option value="">选择实际差异及版本</option>
          {candidates.map(candidate => <option key={candidate.key} value={candidate.key} disabled={candidate.blocked}>
            {candidate.label}{candidate.blocked ? '（须回避）' : ''}
          </option>)}
        </select></label>
        <button type="button" className="btn btn-secondary" disabled={!selectedTarget || busy}
          onClick={() => { if (selectedTarget) addItem(selectedTarget) }}>新增认定</button>
        <button type="button" className="btn btn-secondary" disabled={!selectedTarget || busy}
          onClick={() => { if (selectedTarget) addIssue(selectedTarget) }}>登记疑难</button>
        </div>
        {selectedTarget && <p className="pp-quote">{excerpt(selectedTarget)}</p>}
      </>}
      {!!items.length && <h3>认定记录（{items.length}）</h3>}
      {items.map((item, index) => {
        const target = matchingCandidate(item, item.chosenSide && !item.sourceSubmissionId
          ? candidates.filter(c => c.sideUser === item.chosenSide) : candidates, item.sourceSubmissionId)
        return <article key={item.recordId ?? 'item-' + index} className="proposition-element" data-entry={'item-' + index}>
          {map && <button className="dm-jump" type="button" onClick={backToMap}>↑ 返回分歧</button>}
          <p>{excerpt(target) || target?.label || item.differenceCode + ' · ' + item.elementId + ' · ' + item.versionUserIds.join(' / ')}</p>
          {!readOnly && <TargetSelect label="认定目标" candidates={candidates} chosen={target?.key ?? ''} disabled={busy}
            onSelect={candidate => editItem(index, { ...item, ...targetOf(candidate), chosenSide: candidate.sideUser,
              sourceSubmissionId: item.method === 'ADOPT_ANNOTATOR' ? candidate.submissionId : undefined })} />}
          <label>认定方式<select disabled={busy} value={item.method} onChange={event => {
            const method = event.target.value as Item['method']
            editItem(index, { ...item, method, chosenSide: target?.sideUser, sourceSubmissionId: method === 'ADOPT_ANNOTATOR' ? target?.submissionId : undefined })
          }}>
            <option value="REDRAW">自行重标</option>
            <option value="ADOPT_ANNOTATOR" disabled={!target?.submissionId && item.method !== 'ADOPT_ANNOTATOR'}>认可所选版本标注员</option>
          </select></label>
          {item.method === 'ADOPT_ANNOTATOR' && <label>认可来源提交
            <select disabled={busy} value={item.sourceSubmissionId ?? ''} onChange={event =>
              editItem(index, { ...item, sourceSubmissionId: event.target.value })}>
              <option value="">请选择真实来源</option>
              {[...new Map(candidates.filter(candidate => candidate.submissionId
                && matchingCandidate(item, [candidate], candidate.submissionId))
                .map(candidate => [candidate.submissionId, candidate])).values()].map(candidate =>
                <option key={candidate.submissionId} value={candidate.submissionId}>{candidate.sideUser} · {candidate.submissionId}</option>)}
            </select>
          </label>}
          <label>指南条款（每行一条）<textarea disabled={busy} value={clausesText(item.guideClauses)}
            onChange={event => editItem(index, { ...item, guideClauses: clausesArray(event.target.value) })} /></label>
          <label>裁定理由<textarea disabled={busy} value={item.reason}
            onChange={event => editItem(index, { ...item, reason: event.target.value })} /></label>
          {!readOnly && <button className="btn btn-ghost" type="button" disabled={busy} onClick={() => {
            setItems(previous => previous.filter((_, i) => i !== index)); changed()
          }}>移除此认定</button>}
        </article>
      })}
      {!!handovers.length && <h3>待承接疑难（{handovers.length}）</h3>}
      {handovers.map(issue =>
        <article className="proposition-element" key={issue.issueId}>
          <strong>{issue.title}</strong><p>{issue.description}</p>
          <p className="muted">原裁定者 {issue.sourceAdjudicatorId} · 原问题 {issue.issueId} · {issue.differenceCode} / {issue.elementId}</p>
          {!readOnly && <button type="button" className="btn btn-secondary" disabled={busy} onClick={() => {
            setIssues(previous => [...previous, { ...issue }]); changed()
          }}>承接此疑难</button>}
        </article>)}
      {!!issues.length && <h3>我的疑难（{issues.length}）</h3>}
      {issues.map((issue, index) => {
        const target = matchingCandidate(issue, issue.chosenSide ? candidates.filter(c => c.sideUser === issue.chosenSide) : candidates)
        return <article key={issue.issueId ?? 'issue-' + index} className="proposition-element" data-entry={'issue-' + index}>
          {map && <button className="dm-jump" type="button" onClick={backToMap}>↑ 返回分歧</button>}
          <p>{excerpt(target) || target?.label || issue.differenceCode + ' · ' + issue.elementId + ' · ' + issue.versionUserIds.join(' / ')}</p>
          {!readOnly && <TargetSelect label="疑难定位" candidates={candidates} chosen={target?.key ?? ''} disabled={busy}
            onSelect={candidate => editIssue(index, { ...issue, ...targetOf(candidate), chosenSide: candidate.sideUser })} />}
          <label>标题<input disabled={busy} value={issue.title}
            onChange={event => editIssue(index, { ...issue, title: event.target.value })} /></label>
          <label>疑难说明<textarea disabled={busy} value={issue.description}
            onChange={event => editIssue(index, { ...issue, description: event.target.value })} /></label>
          <label>状态<select disabled={busy} value={issue.status} onChange={event =>
            editIssue(index, { ...issue, status: event.target.value as Issue['status'] })}>
            <option value="OPEN">未决</option><option value="RESOLVED">已解决</option>
          </select></label>
          {issue.status === 'RESOLVED' && <label>专家裁决或处理结论<textarea disabled={busy} value={issue.resolution ?? ''}
            onChange={event => editIssue(index, { ...issue, resolution: event.target.value })} /></label>}
          <label>指南条款（每行一条）<textarea disabled={busy} value={clausesText(issue.guideClauses)}
            onChange={event => editIssue(index, { ...issue, guideClauses: clausesArray(event.target.value) })} /></label>
          {!readOnly && !issue.issueId && <button type="button" className="btn btn-ghost" disabled={busy} onClick={() => {
            setIssues(previous => previous.filter((_, i) => i !== index)); changed()
          }}>移除尚未保存的疑难</button>}
          {issue.issueId && <p className={issue.status === 'OPEN' ? 'lock-warning' : 'muted'}>
            {issue.issueId}{issue.status === 'OPEN' && ' · 请先解决此项，再冻结命题。'}
          </p>}
        </article>
      })}
      {!readOnly && (dirty || saving || items.length > 0 || issues.length > 0 || !!record.savedAt) && <>
        {dirty && problems.length > 0 && <ul role="status" className="notice action-required">{problems.map(problem => <li key={problem}>{problem}</li>)}</ul>}
        <div className="pp-line"><button type="button" className="btn btn-primary" disabled={busy || !dirty || !!problems.length || recheckRequired}
          onClickCapture={actionTarget.capture} onClick={() => void save()}>{saving ? '保存中…' : '保存认定和疑难'}</button>
          <RecordSaveHint saving={saving} dirty={dirty} savedAt={record.savedAt} hasReport={!!report}
            recheckRequired={recheckRequired} incomplete={problems.length > 0} failed={!!error} />
        </div>
      </>}
    </>}
  </section>
  </>
}

function TargetSelect({ label, candidates, chosen, disabled, onSelect }: {
  label: string; candidates: Candidate[]; chosen: string; disabled: boolean; onSelect: (candidate: Candidate) => void
}) {
  return <label>{label}<select value={chosen} disabled={disabled} onChange={event => {
    const candidate = candidates.find(entry => entry.key === event.target.value && !entry.blocked)
    if (candidate) onSelect(candidate)
  }}>
    <option value="">选择或复核实际差异</option>
    {candidates.map(candidate => <option key={candidate.key} value={candidate.key} disabled={candidate.blocked}>
      {candidate.label}{candidate.blocked ? '（须回避）' : ''}
    </option>)}
  </select></label>
}
