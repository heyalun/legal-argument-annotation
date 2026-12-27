import { stateLabel } from './stages'
import { useEffect, useState } from 'react'
import { useUnsavedChanges } from '../../router'
import { getActorId } from '../../api/client'
import { GraphPreview } from '../relation-render/editor/GraphPreview'
import type { Layout } from '../relation-render/editor/workflow'
import { ErrorNotice, LoadingLine } from './ui'
import { confirmAction } from './confirm'
import type { Candidate } from './relationAdjudication'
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
  candidates,
}: {
  workId: string
  actorId: string
  readOnly: boolean
  candidates: Candidate[]
}) {
  return <Session
    key={JSON.stringify([workId, actorId])}
    workId={workId}
    actorId={actorId}
    readOnly={readOnly}
    candidates={candidates}
  />
}

function Session({
  workId,
  actorId,
  readOnly,
  candidates,
}: {
  workId: string
  actorId: string
  readOnly: boolean
  candidates: Candidate[]
}) {
  const [work, setWork] = useState<AdjudicationWork | null>(null)
  const [frozen, setFrozen] = useState<FrozenSnapshot | null>(null)
  const [draft, setDraft] = useState<RelationDraft | null>(null)
  const [layout, setLayout] = useState<Layout | null>(null)
  const [loading, setLoading] = useState(true)
  const [loadFailed, setLoadFailed] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const [message, setMessage] = useState('')
  const [tick, setTick] = useState(0)
  const [candidateKey, setCandidateKey] = useState('')
  const [reason, setReason] = useState('')
  const [kind, setKind] = useState<RelationKind>('S')
  const [manualIds, setManualIds] = useState<string[]>([])
  useUnsavedChanges(!readOnly && (manualIds.some(Boolean) || !!reason.trim()),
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
  }, [workId, actorId, tick])

  const activePRev = work?.activePRev ?? null
  const editable = !readOnly && !busy && getActorId() === actorId
    && work?.state === 'PENDING_RELATION_ADJUDICATION' && !!activePRev
  const group = kind === 'J' || kind === 'I'
  const selectedCandidate = candidates.find((candidate) => candidate.key === candidateKey
    && !candidate.blocked)
  const manualOptions = [
    ...(frozen?.elements ?? []).map((element) => ({
      value: 'P:' + element.elementId,
      label: 'p' + element.displayNo + ' · ' + element.typeCode + ' · ' + element.elementId,
    })),
    ...(draft?.relations ?? []).map((relation) => ({
      value: 'R:' + relation.relationId,
      label: '#' + (relation.seq ?? '—') + ' · ' + relation.expression,
    })),
  ]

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
      return '已开通权威关系草稿，请写入关系或确认零关系'
    })
  }

  async function reloadDraft() {
    await run(async () => {
      if (!draft) throw new Error('尚未开通权威关系草稿')
      const fresh = await readRelationDraft(workId, draft.draftId)
      setDraft(fresh)
      setLayout(null)
      return '已回读权威关系草稿（修订 ' + fresh.revision + '）'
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
        reason,
      })
      const fresh = await readRelationDraft(workId, draft.draftId)
      setDraft(fresh)
      setLayout(null)
      setCandidateKey('')
      setReason('')
      return result.added > 0
        ? '已写入权威关系草稿 ' + result.added + ' 条（含必要嵌套内层）'
        : '该关系签名已存在于权威草稿，未重复写入'
    })
  }

  async function addManual() {
    if (!draft || !activePRev || !editable) return
    const chosen = group ? manualIds : manualIds.slice(0, 2)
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
    if (!draft || !editable) return
    await run(async () => {
      const next = await reviewDraftPreview(workId, draft)
      setDraft(next)
      return '已记录人工核查（核查人 ' + (next.graphReviewedBy ?? actorId)
        + '，图版本 ' + next.graphRevision + '）'
    })
  }

  const reviewed = !!draft && draft.graphReviewedRevision === draft.graphRevision
    && draft.graphReviewedBy === actorId

  return <section className="panel" data-relation-draft-panel data-work-id={workId}>
    <h2>最终关系草稿</h2>
    <p className="muted">
      认定记录只保存裁定依据。定稿使用你在当前命题版本下保存的最终关系草稿。
      未开通草稿或草稿为空时，须明确确认本案无关系。
    </p>
    <ErrorNotice error={error} />
    {loading && <LoadingLine label="正在读取权威关系草稿…" />}
    {!loading && loadFailed && <button
      type="button"
      className="btn btn-secondary"
      onClick={() => setTick((value) => value + 1)}
    >重新读取权威关系草稿</button>}
    {!loading && !loadFailed && !activePRev && <p className="muted">当前工作项尚无活跃冻结命题版本。</p>}
    {!loading && !loadFailed && activePRev && frozen && <>
      <div className="badge-row">
        <span className="badge">{work?.state ? stateLabel(work.state) : '—'}</span>
        <span className="badge">命题版本 {activePRev}</span>
        {draft && <span className="badge">草稿 {draft.draftId}</span>}
        {draft && <span className="badge">修订 {draft.revision}</span>}
        {draft && <span className={draft.graphDirty ? 'badge badge-warn' : 'badge badge-ok'}>
          图版本 {draft.graphRevision}{draft.graphDirty ? ' · 待刷新' : ''}
        </span>}
        {draft && <span className={reviewed ? 'badge badge-ok' : 'badge'}>
          {reviewed ? '已核查当前图' : '未核查当前图'}
        </span>}
      </div>
      {!draft && <div className="placeholder-actions">
        <p className="muted">尚未开通权威关系草稿。当前按合法零关系处理；如需写入非空关系，请先开通草稿。</p>
        <button
          type="button"
          className="btn btn-primary"
          disabled={!editable}
          onClick={() => void openDraft()}
        >{busy ? '处理中…' : '开通权威关系草稿'}</button>
      </div>}
      {draft && <>
        <div className="placeholder-actions">
          <button
            type="button"
            className="btn btn-secondary"
            disabled={busy || getActorId() !== actorId}
            onClick={() => void reloadDraft()}
          >回读最新草稿</button>
          {readOnly && <span className="badge badge-warn">只读回读</span>}
          {!readOnly && work?.state !== 'PENDING_RELATION_ADJUDICATION' && <span className="muted">
            当前阶段不可写权威关系草稿。
          </span>}
        </div>

        <h3>当前权威关系（{draft.relations.length}）</h3>
        {draft.relations.length === 0 && <p className="muted">
          权威草稿为空：当前为合法零关系；定稿仍需显式确认零关系。
        </p>}
        {draft.relations.map((relation) => <article
          className="proposition-element"
          key={relation.relationId}
          data-draft-relation-id={relation.relationId}
        >
          <p>
            <code>#{relation.seq ?? '—'}</code>{' '}
            <strong>{relation.expression}</strong>{' '}
            <span className="muted">{kindNames[relation.kind]} · {relation.relationId}</span>
          </p>
          {!!relation.warnings?.length && <ul className="notice notice-warn">
            {relation.warnings.map((warning) => <li key={warning.code}>
              {warning.code} · {warning.message}
            </li>)}
          </ul>}
          {!readOnly && <button
            type="button"
            className="btn btn-ghost"
            disabled={!editable || draftLocked(draft)}
            onClick={() => void removeRelation(relation.relationId)}
          >删除此关系</button>}
        </article>)}

        {!readOnly && <div className="workflow-stack">
          <div>
            <h3>采纳比对差异侧至权威草稿</h3>
            <label>关系比对差异候选
              <select
                aria-label="采纳关系差异候选"
                value={candidateKey}
                disabled={!editable || candidates.length === 0}
                onChange={(event) => setCandidateKey(event.target.value)}
              >
                <option value="">选择非回避差异侧</option>
                {candidates.map((candidate) => <option
                  key={candidate.key}
                  value={candidate.key}
                  disabled={candidate.blocked || !candidate.signature}
                >{candidate.label}{candidate.blocked ? '（须回避）' : ''}</option>)}
              </select>
            </label>
            <label>确认/例外理由（跨类型或不典型关系时填写）
              <input
                maxLength={500}
                value={reason}
                disabled={!editable}
                onChange={(event) => setReason(event.target.value)}
              />
            </label>
            <button
              type="button"
              className="btn btn-primary"
              disabled={!editable || !selectedCandidate?.signature}
              onClick={() => void adoptCandidate()}
            >{busy ? '写入中…' : '将所选差异侧写入权威草稿'}</button>
            <p className="muted">嵌套关系会先补齐内层关系，再写入外层；已存在的同签名关系不重复写入。</p>
          </div>

          <div>
            <h3>手工重画关系</h3>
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
                  aria-label={'手工重画端点 1'}
                  value={manualIds[0] ?? ''}
                  disabled={!editable}
                  onChange={(event) => selectManual(0, event.target.value)}
                >
                  <option value="">请选择命题或已存关系</option>
                  {manualOptions.map((option) => <option key={option.value} value={option.value}>
                    {option.label}
                  </option>)}
                </select>
              </label>
              <label>{kind === 'M' ? '一般判断侧' : kind === 'A' ? '被反对者侧' : '被支持者侧'}
                <select
                  aria-label={'手工重画端点 2'}
                  value={manualIds[1] ?? ''}
                  disabled={!editable}
                  onChange={(event) => selectManual(1, event.target.value)}
                >
                  <option value="">请选择命题或已存关系</option>
                  {manualOptions.map((option) => <option key={option.value} value={option.value}>
                    {option.label}
                  </option>)}
                </select>
              </label>
            </>}
            <button
              type="button"
              className="btn btn-secondary"
              disabled={!editable}
              onClick={() => void addManual()}
            >新增关系</button>
          </div>
        </div>}

        <div className="workflow-stack">
          <h3>图示刷新与核查</h3>
          <div className="placeholder-actions">
            <button
              type="button"
              className="btn btn-secondary"
              disabled={!editable || draftLocked(draft)}
              onClick={() => void refreshGraph()}
            >刷新预览图示</button>
            <button
              type="button"
              className="btn btn-secondary"
              disabled={!editable || draftLocked(draft) || draft.graphDirty
                || draft.graphRefreshedRevision !== draft.graphRevision || reviewed}
              onClick={() => void reviewGraph()}
            >{reviewed ? '已核查当前图示' : '我已核查当前图示'}</button>
          </div>
          {layout ? <GraphPreview layout={layout}/> : <p className="muted">
            {draft.relations.length
              ? '请刷新预览图示并核查后再执行 定稿。'
              : '草稿为空时不生成非空关系图；仍可在定稿页显式确认零关系。'}
          </p>}
          {draft.graphDirty && <p className="notice notice-warn">关系已变更，图示待刷新；请刷新并重新核查。</p>}
        </div>

        <p role="status" className="muted">{message || '权威关系草稿已读取'}</p>
      </>}
    </>}
  </section>
}
