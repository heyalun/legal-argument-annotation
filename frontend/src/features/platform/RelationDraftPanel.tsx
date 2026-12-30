import { SuccessNotice, useActionTarget } from './ActionFeedback'
import { ActionHint } from './ActionHint'
import { Link, useUnsavedChanges } from '../../router'
import { choices } from '../relation-render/editor/model'
import { elementGroup } from '../../elementGroup'
import { loadCompareReports } from './compareActions'
import { citations, type Context, type Frozen } from '../relation-render/adjudication/model'
import { useEffect, useState } from 'react'
import { getActorId } from '../../api/client'
import { GraphPreview } from '../relation-render/editor/GraphPreview'
import type { Layout } from '../relation-render/editor/workflow'
import { ErrorNotice, LoadingLine } from './ui'
import { confirmAction } from './confirm'
import type { Candidate, Report, AdjudicationContext } from './relationAdjudication'
import {
  addDraftRelation,
  addSignatureToDraft,
  deleteDraftRelation,
  loadAdjudicationWork,
  loadFrozenSnapshot,
  loadOwnAdjudicationDraft,
  openAdjudicationDraft,
  parseSignature,
  readRelationDraft,
  refreshDraftPreview,
  relationKinds,
  reviewDraftPreview,
  type AdjudicationWork,
  type FrozenSnapshot,
  type RelationDraft,
  type RelationKind,
} from './relationDraft'

const kindNames: Record<RelationKind, string> = {
  S: '支持',
  A: '反对',
  J: '组合',
  M: '匹配',
  I: '同一',
}

function draftLocked(draft: RelationDraft) {
  return draft.submitted !== false
}

export function RelationDraftPanel({
  workId,
  actorId,
  readOnly,
  candidates, report, onEditing, context,
}: {
  workId: string
  actorId: string
  readOnly: boolean
  candidates: Candidate[]
  report?: Report
  onEditing?: (busy: boolean) => void
  context?: AdjudicationContext
}) {
  return <Session
    key={JSON.stringify([workId, actorId])}
    workId={workId}
    actorId={actorId}
    readOnly={readOnly}
    candidates={candidates} report={report} onEditing={onEditing} context={context}
  />
}

function Session({
  workId,
  actorId,
  readOnly,
  candidates, report, onEditing, context,
}: {
  workId: string
  actorId: string
  readOnly: boolean
  candidates: Candidate[]
  report?: Report
  onEditing?: (busy: boolean) => void
  context?: AdjudicationContext
}) {
  const [work, setWork] = useState<AdjudicationWork | null>(null)
  const [frozen, setFrozen] = useState<FrozenSnapshot | null>(null)
  const [draft, setDraft] = useState<RelationDraft | null>(null)
  const [layout, setLayout] = useState<Layout | null>(null)
  const [loading, setLoading] = useState(true)
  const [loadFailed, setLoadFailed] = useState(false)
  const [busy, setBusy] = useState(false)
  const actionTarget = useActionTarget()
  const [error, setError] = useState<unknown>(null)
  const [message, setMessage] = useState('')
  const [quotes, setQuotes] = useState(new Map<string,string>())
  const [tick, setTick] = useState(0)
  const [candidateKey, setCandidateKey] = useState('')
  const [reason, setReason] = useState('')
  const [candidateReason, setCandidateReason] = useState('')
  const [kind, setKind] = useState<RelationKind>('S')
  const [manualIds, setManualIds] = useState<string[]>([])
  const pendingInput = manualIds.some(Boolean) || !!reason.trim() || !!candidateReason.trim()
  useEffect(() => { onEditing?.(busy || pendingInput) }, [busy, pendingInput, onEditing])
  useEffect(() => { setCandidateKey('') }, [report?.reportId])
  useUnsavedChanges(!readOnly && pendingInput,
    '裁定草稿还有未保存的端点或理由，确定离开吗？', () => getActorId() === actorId)

  useEffect(() => {
    let active = true
    setLoading(true)
    setLoadFailed(false)
    setError(null)
    async function load() {
      const nextWork = await loadAdjudicationWork(workId)
      if (!active) return
      setWork(nextWork)
      if (!nextWork.activePRev) {
        setFrozen(null)
        setDraft(null)
        setLayout(null)
        setLoading(false)
        return
      }
      const nextFrozen = await loadFrozenSnapshot(workId, nextWork.activePRev)
      if (!active) return
      // Reuse the exact authorized context that supplied the report. Unverified citations never appear.
      const checked = context ? await citations(context as Context, nextFrozen as Frozen & FrozenSnapshot, nextWork.activePRev).catch(() => null) : null
      if (!active) return
      setQuotes(new Map(checked?.map(el => [el.elementId,el.text])))
      setFrozen(nextFrozen)
      const nextDraft = await loadOwnAdjudicationDraft(workId, actorId, nextWork.activePRev)
      if (!active) return
      setDraft(nextDraft)
      setLayout(null)
      setLoading(false)
    }
    load().catch((failure: unknown) => {
      if (active) {
        setError(failure)
        setLoadFailed(true)
        setLoading(false)
      }
    })
    return () => { active = false }
  }, [workId, actorId, tick, context])

  const activePRev = work?.activePRev ?? null
  const editable = !readOnly && !busy && getActorId() === actorId
    && work?.state === 'PENDING_RELATION_ADJUDICATION' && !!activePRev
  const group = kind === 'J' || kind === 'I'
  const selectedCandidate = candidates.find((candidate) => candidate.key === candidateKey
    && !candidate.blocked)
  const points = (frozen?.elements ?? []).map(el => ({
    id:el.elementId, type:el.typeCode, seq:el.displayNo,
    text:quotes.get(el.elementId) || '原文 [' + el.start16 + ', ' + el.end16 + ')',
  }))
  const rows = (draft?.relations ?? []).map((row,i) => ({...row, seq:row.seq ?? i+1}))
  const allowed = [false,true].map(target => choices(points, rows, kind, target).map(o => ({
    value:(o.kind === 'PROPOSITION' ? 'P:' : 'R:') + o.id, label:o.label,
    tone:o.kind === 'PROPOSITION' ? elementGroup(points.find(p => p.id === o.id)?.type ?? '') : undefined,
  })))
  const manualOptions = allowed[0]
  const chosen = group ? manualIds : manualIds.slice(0,2)
  const validSelection = chosen.length >= 2 && new Set(chosen).size === chosen.length &&
    chosen.every((id,i) => allowed[group ? 0 : i]?.some(o => o.value === id))

  async function run(task: () => Promise<string>) {
    if (busy) return
    setBusy(true)
    setError(null)
    setMessage('')
    try {
      const nextMessage = await task()
      if (getActorId() === actorId) setMessage(nextMessage)
    } catch (failure) {
      if (getActorId() === actorId) setError(failure)
    } finally {
      if (getActorId() === actorId) setBusy(false)
    }
  }

  function selectManual(index: number, value: string) {
    if (group) {
      setManualIds((previous) => previous.includes(value)
        ? previous.filter((item) => item !== value)
        : [...previous, value])
      return
    }
    setManualIds((previous) => {
      const next = [previous[0] ?? '', previous[1] ?? '']
      next[index] = value
      if (next[0] && next[0] === next[1]) next[1 - index] = ''
      return next
    })
  }

  async function reloadAfterWrite() {
    if (!draft) return
    const fresh = await readRelationDraft(workId, draft.draftId)
    setDraft(fresh)
    setLayout(null)
  }

  async function openDraft() {
    await run(async () => {
      await openAdjudicationDraft(workId)
      setTick((value) => value + 1)
      return '已打开裁定草稿，请写入关系或确认零关系'
    })
  }

  async function reloadDraft() {
    await run(async () => {
      if (!draft) throw new Error('尚未打开裁定草稿')
      const fresh = await readRelationDraft(workId, draft.draftId)
      setDraft(fresh)
      setLayout(null)
      return '已回读裁定草稿（修订 ' + fresh.revision + '）'
    })
  }

  // Only append complete, non-recused submissions from the current report. The server applies
  // each signature with its own ETag, so on interruption re-read the actual draft before retrying.
  async function bringVersion(userId: string) {
    if (!editable || !draft || !report?.current || !activePRev || report.pRev !== activePRev
      || actorId === userId || candidates.some(item => item.blocked) || pendingInput) return
    const chosenVersion = report.versions.find(v => v.userId === userId)
    if (!chosenVersion?.submissionId || !chosenVersion.relations?.length) return
    if (!await confirmAction('将 ' + userId + ' 的 ' + chosenVersion.relations.length + ' 条关系写入独立裁定稿，已有关系保留并自动跳过重复项。请另行保存差异认定。', {
      title:'带入已提交的关系？',confirmLabel:'确认带入',cancelLabel:'继续核对',
    })) return
    await run(async () => {
      const result = await loadCompareReports({workId,round:'RELATION',requestActor:actorId})
      if (result.kind === 'error') throw result.error
      if (result.kind !== 'success') throw new Error('当前账号已变化。')
      const current = (result.data as {reports:Report[]}).reports.find(v => v.reportId === report.reportId
        && v.current && v.workId === workId && v.pRev === activePRev && v.submissionSetDigest === report.submissionSetDigest)
      const version = current?.versions.find(v => v.userId === userId && v.submissionId === chosenVersion.submissionId)
      if (!version?.relations?.length) throw new Error('比对报告已变化，请重新核对。')
      const roots = version.relations.map(rel => {
        if (!rel.signature) throw new Error('该版本缺少关系签名，请逐条添加。')
        return parseSignature(rel.signature)
      })
      let saved = draft
      const before = saved.relations.length
      setLayout(null)
      try {
        for (const root of roots) {
          const added = await addSignatureToDraft({ workId, actorId, pRev:activePRev, draft:saved, root })
          if (added.added) saved = await readRelationDraft(workId, draft.draftId)
          if (getActorId() !== actorId || saved.boundPRev !== activePRev || saved.ownerId !== actorId)
            throw new Error('裁定稿归属或命题版本已变化。')
        }
      } catch (error) {
        if (getActorId() === actorId) await reloadAfterWrite()
        throw new Error('带入中断，请核对已保存的关系。' + (error instanceof Error ? error.message : String(error)))
      }
      setDraft(saved)
      setCandidateKey('')
      return '已从 ' + userId + ' 新增 ' + (saved.relations.length - before) + ' 条关系，重复项已跳过。'
    })
  }

  async function adoptCandidate() {
    if (!draft || !activePRev || !selectedCandidate?.signature || !editable) return
    await run(async () => {
      const root = parseSignature(selectedCandidate.signature!)
      const result = await addSignatureToDraft({
        workId,
        actorId,
        pRev: activePRev,
        draft,
        root,
        reason: candidateReason,
      })
      const fresh = await readRelationDraft(workId, draft.draftId)
      setDraft(fresh)
      setLayout(null)
      setCandidateKey('')
      setCandidateReason('')
      return result.added > 0
        ? '已写入裁定草稿 ' + result.added + ' 条（含必要嵌套内层）'
        : '该关系签名已存在于裁定稿，未重复写入'
    })
  }

  async function addManual() {
    if (!draft || !activePRev || !editable || !validSelection) return
    const operands = chosen.map((value) => {
      if (value.startsWith('P:')) return { kind: 'PROPOSITION' as const, id: value.slice(2) }
      if (value.startsWith('R:')) return { kind: 'RELATION' as const, id: value.slice(2) }
      return null
    })
    if (operands.some((operand) => !operand) || chosen.length < 2
      || (!group && chosen.length !== 2) || new Set(chosen).size !== chosen.length) {
      setError(new Error('请选择至少两个不同的可用端点'))
      return
    }
    await run(async () => {
      const result = await addDraftRelation({
        workId,
        actorId,
        pRev: activePRev,
        draft,
        kind,
        operands: operands as Array<{ kind: 'PROPOSITION' | 'RELATION'; id: string }>,
        reason,
      })
      const fresh = await readRelationDraft(workId, draft.draftId)
      setDraft(fresh)
      setLayout(null)
      setManualIds([])
      setReason('')
      const added = fresh.relations.find((relation) => relation.relationId === result.relationId)
      return '已新增关系 ' + (added?.expression ?? result.relationId)
    })
  }

  async function removeRelation(relationId: string) {
    if (!draft || !editable) return
    if (!await confirmAction('删除后需要重新核对图示。', {title:'删除这条关系？',confirmLabel:'删除关系',cancelLabel:'取消',danger:true})) return
    await run(async () => {
      await deleteDraftRelation(workId, draft, relationId)
      await reloadAfterWrite()
      return '已删除关系 ' + relationId
    })
  }

  async function refreshGraph() {
    if (!draft || !editable) return
    await run(async () => {
      const result = await refreshDraftPreview(workId, draft)
      setDraft(result.draft)
      if (!result.layout) throw new Error('刷新预览回执缺少图示布局')
      setLayout(result.layout as Layout)
      return '已刷新预览图示（图版本 ' + result.draft.graphRevision + '），请核查'
    })
  }

  async function reviewGraph() {
    if (!draft || !editable || !layout || pendingInput) return
    await run(async () => {
      const next = await reviewDraftPreview(workId, draft)
      setDraft(next)
      return '已记录人工核查（核查人 ' + (next.graphReviewedBy ?? actorId)
        + '，图版本 ' + next.graphRevision + '）'
    })
  }

  const reviewed = !!draft && !draft.graphDirty && draft.graphRefreshedRevision === draft.graphRevision && draft.graphReviewedRevision === draft.graphRevision
    && draft.graphReviewedBy === actorId

  return <section className="panel pp-paper" data-relation-draft-panel data-work-id={workId}>
    <h2>最终关系草稿</h2>
    {readOnly ? <ActionHint state="readonly">当前关系裁定稿只读</ActionHint> :
      <p className="next-step-note">带入已提交的关系或手动添加，然后生成图示核查。</p>}
    <ErrorNotice target={actionTarget} error={error} />
    {loading && <LoadingLine label="正在读取裁定草稿…" />}
    {!loading && loadFailed && <button
      type="button"
      className="btn btn-secondary"
      onClick={() => setTick((value) => value + 1)}
    >重新读取裁定草稿</button>}
    {!loading && !loadFailed && !activePRev && <p className="notice notice-warn">当前工作项尚无活跃冻结命题版本。</p>}
    {!loading && !loadFailed && activePRev && frozen && <>
      <div className="badge-row">
        <span className="badge" title={activePRev}>已冻结 {frozen.elements.length} 个要素</span>
        {draft && <span className={draft.graphDirty ? 'badge badge-warn' : 'badge badge-ok'}>
          图版本 {draft.graphRevision}{draft.graphDirty ? ' · 待刷新' : ''}
        </span>}
        {draft && <span className={reviewed ? 'badge badge-ok' : 'badge badge-warn'}>
          {reviewed ? '已核查当前图' : '未核查当前图'}
        </span>}
      </div>
      {!draft && !readOnly && <div className="placeholder-actions">
        <p className="muted">打开草稿后可从提交版本带入关系。</p>
        <button
          type="button"
          className="btn btn-primary"
          disabled={!editable}
          onClickCapture={actionTarget.capture} onClick={() => void openDraft()}
        >{busy ? '处理中…' : '打开裁定草稿'}</button>
      </div>}
      {draft && <>
        <div className="placeholder-actions rr-saved-header">
          <h3>已保存关系（{draft.relations.length}）</h3>
          <button
            type="button"
            className="btn btn-secondary"
            disabled={busy || getActorId() !== actorId}
            onClickCapture={actionTarget.capture} onClick={() => void reloadDraft()}
          >刷新草稿</button>
          {!readOnly && (draftLocked(draft) || work?.state !== 'PENDING_RELATION_ADJUDICATION') &&
            <span className="badge badge-locked">裁定草稿只读</span>}
        </div>

        {draft.relations.length === 0 && <p className="muted">
          暂未添加关系。如本案确无关系，定稿时需明确确认。
        </p>}
        {!!draft.relations.length && <div className="rr-saved-list">{draft.relations.map((relation) => <article
          className="proposition-element"
          key={relation.relationId}
          data-draft-relation-id={relation.relationId}
        >
          <p>
            <code>#{relation.seq ?? '—'}</code>{' '}
            <strong>{relation.expression}</strong>{' '}
            <span className="muted">{kindNames[relation.kind]}</span>
          </p>
          {!!relation.warnings?.length && <ul className="notice notice-warn">
            {relation.warnings.map((warning) => <li key={warning.code}>
              {warning.code} · {warning.message}
            </li>)}
          </ul>}
          {!readOnly && <button
            type="button"
            className="btn btn-delete"
            disabled={!editable || draftLocked(draft) || draft.relations.some(r => r.operands.some(o => o.kind === 'RELATION' && o.id === relation.relationId))}
            onClickCapture={actionTarget.capture} onClick={() => void removeRelation(relation.relationId)}
          >删除此关系</button>}
        </article>)}</div>}

        {!readOnly && <div className="rr-judge-grid">
          <div className="rr-judge-import">
            <h3>从提交版本带入</h3>
            <div className="pp-line">
              {report?.current && report.pRev === activePRev && !candidates.some(c => c.blocked) &&
                report.versions.filter(v => v.userId !== actorId && v.submissionId && v.relations?.length).map(v =>
                  <button className="btn btn-secondary" type="button" key={v.submissionId} disabled={!editable || pendingInput}
                    onClickCapture={actionTarget.capture} onClick={() => void bringVersion(v.userId)}>
                    带入 {v.userId} · {v.relations!.length} 条
                  </button>)}
            </div>
            {!report ? <p className="next-step-note">生成并选择正式报告后可带入。</p> :
              candidates.some(c => c.blocked) ? <p className="notice notice-warn">涉及本人提交，须回避相关差异。</p>
              : <p className="hint">保留已有关系，跳过重复项。也可以只添加有分歧的关系。</p>}
            {!!candidates.length && <><label>选择一条差异关系
              <select
                aria-label="采纳关系差异候选"
                value={candidateKey}
                disabled={!editable || candidates.length === 0}
                onChange={(event) => setCandidateKey(event.target.value)}
              >
                <option value="">请选择要带入的关系</option>
                {candidates.map((candidate) => <option
                  key={candidate.key}
                  value={candidate.key}
                  disabled={candidate.blocked || !candidate.signature}
                >{candidate.label}{candidate.blocked ? '（须回避）' : ''}</option>)}
              </select>
            </label></>}
            {!!candidates.length && <label>例外理由（仅特殊关系填写）
              <input
                maxLength={500}
                value={candidateReason}
                disabled={!editable}
                onChange={(event) => setCandidateReason(event.target.value)}
              />
            </label>}
            {!!candidates.length && <button
              type="button"
              className="btn btn-primary"
              disabled={!editable || !selectedCandidate?.signature}
              onClickCapture={actionTarget.capture} onClick={() => void adoptCandidate()}
            >{busy ? '写入中…' : '添加所选关系'}</button>}
          </div>
          <div>
            <h3>手动添加关系</h3>
            <label>关系类型
              <select
                value={kind}
                disabled={!editable}
                onChange={(event) => {
                  const next = event.target.value as RelationKind
                  void (async () => {
                    if (manualIds.some(Boolean) && !(await confirmAction('切换类型会清空已选端点，确定继续吗？', {
                      title: '切换关系类型',
                      confirmLabel: '清空端点并切换',
                      cancelLabel: '保留当前选择',
                      danger: true,
                    }))) return
                    setKind(next)
                    setManualIds([])
                  })()
                }}
              >
                {relationKinds.map((value) => <option key={value} value={value}>
                  {value} · {kindNames[value]}
                </option>)}
              </select>
            </label>
            {group ? <fieldset className="workflow-stack">
              <legend>选择至少两个成员（命题或已存关系）</legend>
              {manualOptions.map((option) => <label key={option.value}>
                <input
                  type="checkbox"
                  checked={manualIds.includes(option.value)}
                  disabled={!editable}
                  onChange={() => selectManual(0, option.value)}
                />{option.label}
              </label>)}
            </fieldset> : <>
              <label>{kind === 'M' ? '个别判断侧' : kind === 'A' ? '反对者侧' : '支持者侧'}
                <select
                  data-element={allowed[0].find(o=>o.value===manualIds[0])?.tone}
                  aria-label={'手工重画端点 1'}
                  value={manualIds[0] ?? ''}
                  disabled={!editable}
                  onChange={(event) => selectManual(0, event.target.value)}
                >
                  <option value="">请选择命题或已存关系</option>
                  {allowed[0].map((option) => <option key={option.value} value={option.value} disabled={option.value===manualIds[1]}>
                    {option.label}
                  </option>)}
                </select>
              </label>
              <label>{kind === 'M' ? '一般判断侧' : kind === 'A' ? '被反对者侧' : '被支持者侧'}
                <select
                  data-element={allowed[1].find(o=>o.value===manualIds[1])?.tone}
                  aria-label={'手工重画端点 2'}
                  value={manualIds[1] ?? ''}
                  disabled={!editable}
                  onChange={(event) => selectManual(1, event.target.value)}
                >
                  <option value="">请选择命题或已存关系</option>
                  {allowed[1].map((option) => <option key={option.value} value={option.value} disabled={option.value===manualIds[0]}>
                    {option.label}
                  </option>)}
                </select>
              </label>
            </>}
            {(validSelection || reason) && <label>例外理由（仅特殊关系填写）
              <input maxLength={500} value={reason} disabled={!editable}
                onChange={event => setReason(event.target.value)} />
            </label>}
            <button
              type="button"
              className="btn btn-secondary"
              disabled={!editable || !validSelection}
              onClickCapture={actionTarget.capture} onClick={() => void addManual()}
            >新增关系</button>
            {pendingInput && <button className="btn btn-ghost" disabled={!editable} onClick={() => {
              setManualIds([]); setReason(''); setCandidateReason(''); setCandidateKey('')
            }}>清空端点与理由</button>}
          </div>
        </div>}

        {!readOnly && <div className="workflow-stack rr-judge-review">
          <h3>核对最终图示</h3>
          <div className="placeholder-actions">
            <button
              type="button"
              className={layout || reviewed ? "btn btn-secondary" : "btn btn-primary"}
              disabled={!editable || draftLocked(draft)}
              onClickCapture={actionTarget.capture} onClick={() => void refreshGraph()}
            >刷新预览图示</button>
            <button
              type="button"
              className={layout && !reviewed ? "btn btn-primary" : "btn btn-secondary"}
              disabled={!editable || !layout || pendingInput || draftLocked(draft) || draft.graphDirty
                || draft.graphRefreshedRevision !== draft.graphRevision || reviewed}
              onClickCapture={actionTarget.capture} onClick={() => void reviewGraph()}
            >{reviewed ? '已核查当前图示' : '我已核查当前图示'}</button>
            {reviewed && !pendingInput && <Link className="btn btn-primary" to={'/platform/works/' + encodeURIComponent(workId)}>前往定稿 →</Link>}
          </div>
          {pendingInput && <ActionHint>请先保存或清空端点与理由</ActionHint>}
          {layout ? <GraphPreview layout={layout}/> : !reviewed && !pendingInput && !draftLocked(draft) && <ActionHint>
            {draft.graphDirty ? '请按当前关系生成图示，核对方向和完整性。' : '请重新加载图示再核查。'}
          </ActionHint>}
        </div>}

        <SuccessNotice target={actionTarget}>{message}</SuccessNotice>

      </>}
    </>}
  </section>
}
