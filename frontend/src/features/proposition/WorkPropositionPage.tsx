import { personalReceipt } from '../platform/receipt'
import { ActionHint } from '../platform/ActionHint'
import { useEffect, useState } from 'react'
import { apiRequest, getActorId } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link, useUnsavedChanges } from '../../router'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../platform/ui'
import { confirmAction } from '../platform/confirm'
import { loadWorkView, type DraftSummary, type WorkView } from './workView'
import { CutPreview, PropositionEditor } from './PropositionEditor'
import type { Report } from './adjudication'
import { AdjudicationRecordsPanel } from './AdjudicationRecordsPanel'
import { PropositionWritePanel } from './PropositionWritePanel'
import { availableEditOperations, readContent, type DraftContent, type PropositionOperation } from './writeFlow'

export function WorkPropositionPage({ workId }: { workId: string }) {
  const actorId = useActorId()
  // The key isolates all local state before a render of another actor or work item.
  return <ScopedWorkPropositionPage key={JSON.stringify([actorId, workId])} workId={workId} actorId={actorId} />
}

function ScopedWorkPropositionPage({ workId, actorId }: { workId: string; actorId: string }) {
  const [view, setView] = useState<WorkView | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [detail, setDetail] = useState<{ draft: DraftSummary; content: unknown; parsed: DraftContent | null } | null>(null)
  const [detailError, setDetailError] = useState<unknown>(null)
  const [detailBusy, setDetailBusy] = useState(false)
  const [generation, setGeneration] = useState(0)
  const [recordDirty, setRecordDirty] = useState(false)
  const [editorDirty, setEditorDirty] = useState(false)
  useUnsavedChanges(editorDirty || recordDirty, '命题草稿或差异认定有未保存的修改。确定丢弃修改并离开吗？', () => getActorId() === actorId)
  const [editorBusy, setEditorBusy] = useState(false)
  const [selectedOperation, setSelectedOperation] = useState<PropositionOperation | null>(null)
  const [writeNotice, setWriteNotice] = useState('')
  useEffect(() => {
    let active = true
    if (!actorId) return
    setView(null); setError(null); setDetail(null); setDetailError(null); setDetailBusy(false)
    loadWorkView(workId, actorId, () => active && getActorId() === actorId)
      .then((value) => { if (active && getActorId() === actorId) setView(value) })
      .catch((failure: unknown) => { if (active && getActorId() === actorId) setError(failure) })
    return () => { active = false }
  }, [workId, actorId, generation])

  async function readDraft(draft: DraftSummary, stillHere: () => boolean = () => true) {
    setDetail(null); setDetailError(null); setDetailBusy(true)
    try {
      const value = await apiRequest<DraftSummary & { content: string }>(
        'annotation/works/' + encodeURIComponent(workId) + '/drafts/' + encodeURIComponent(draft.draftId))
      if (!stillHere() || getActorId() !== actorId) return
      if (value.ownerId !== actorId || value.workId !== workId || value.draftId !== draft.draftId
        || value.kind !== 'PROPOSITION' || value.operation !== draft.operation || value.submitted !== draft.submitted) throw new Error('个人草稿身份不一致')
      const parsed = view?.source ? await readContent(view.source, value.content) : null
      if (stillHere() && getActorId() === actorId) setDetail({ draft: value, content: value.content ? JSON.parse(value.content) : null, parsed })
    } catch (failure) {
      if (stillHere() && getActorId() === actorId) setDetailError(failure)
    } finally {
      if (stillHere() && getActorId() === actorId) setDetailBusy(false)
    }
  }
  const submitted = view && personalReceipt(actorId, workId, view.work.state, view.drafts) === 'submitted'
  const mine = view?.drafts.filter(d => d.operation === 'ANNOTATE_PROPOSITION') ?? []
  const locked = submitted || (mine.length > 0 && mine.every(d => d.submitted))
  const operations = view?.source && !view.frozen ? availableEditOperations(view.source).filter(op => !locked || op !== 'ANNOTATE_PROPOSITION') : []
  const operation = selectedOperation && operations.includes(selectedOperation)
    ? selectedOperation : operations[0] ?? null
  const editable = view?.drafts.filter(d => !d.submitted && d.operation === operation) ?? []
  const existing = editable.length === 1 ? editable[0].draftId : undefined
  const lockedVersion = locked && !operation && mine.length === 1 ? mine[0] : null
  useEffect(() => {
    if (!lockedVersion) return
    let active = true
    void readDraft(lockedVersion, () => active)
    return () => { active = false }
  }, [lockedVersion])

  function reload() {
    setView(null); setRecordDirty(false); setDetail(null); setGeneration(value => value + 1)
  }
  function editor(report?: Report, jump?: { start16: number }, onReturn?: () => void) {
    return view?.source && operation && <PropositionWritePanel existing={existing} key={operation} source={view.source} actorId={actorId}
      report={report} operation={operation} jump={jump} onReturn={onReturn} onDirtyChange={setEditorDirty} onBusyChange={setEditorBusy}
      onSubmitted={message => { setWriteNotice(message); reload() }} />
  }
  return <div className="page" data-proposition-page="work" data-work-id={workId}>
    <PageHeader title={operation === 'ADJUDICATE_PROPOSITION' ? '命题裁定' : '命题标注'} subtitle={<><Link className="text-link"
      to={'/platform/works/' + encodeURIComponent(workId)} data-back>返回工作项概览</Link>{view && <span className="badge badge-muted">{view.work.stateName ?? view.work.state}</span>}</>}
      actions={<button type="button" className="btn btn-secondary" disabled={detailBusy || editorBusy}
        onClick={() => void (async () => {
          if (!(editorDirty || recordDirty) || await confirmAction('草稿或差异认定有未保存的修改，确认丢弃修改并刷新？', {
            title: '刷新命题草稿',
            confirmLabel: '丢弃本地修改并刷新',
            cancelLabel: '继续编辑',
            danger: true,
          })) reload()
        })()}>刷新</button>} />
    {writeNotice && <p className="notice notice-ok" role="status">{writeNotice}</p>}
    {!actorId && <p className="notice action-required">请先选择登录主体。</p>}
    <ErrorNotice error={error} />
    {actorId && !view && !error && <LoadingLine />}
    {view && <>
      {submitted && <div className="pp-bar pp-paper">
        <ActionHint state="readonly">已提交个人标注，等待本轮推进</ActionHint>
        <Link to="/platform" className="text-link" data-back>返回待办</Link>
      </div>}
      {!view.source && <div className="notice notice-error" role="alert">
        <strong>暂时无法加载标注原文</strong>
        <p>当前工作项缺少统一切分绑定。请核对切分进度，若已放行，请联系管理员检查绑定。</p>
        <Link className="text-link" to={'/platform/works/' + encodeURIComponent(workId) + '/input'}>查看切分对齐</Link>
      </div>}
      {view.source && view.frozen && <div className="pp-paper">
        <header className="pp-bar"><h2>已冻结命题</h2><span className="badge badge-locked">只读</span></header>
        <PropositionEditor source={view.source} elements={view.frozen.elements} readOnly onChange={() => {}} />
      </div>}
      {view.source && !operation && !view.frozen && !detail?.parsed && <div className="pp-paper">
        <header className="pp-bar"><h2>裁判理由 · {view.source.cutUnits.length} 个分句</h2>
          {!submitted && <span className="badge badge-locked">{view.source.archived ? '已归档 · 只读' : '当前只读'}</span>}
        </header>
        <CutPreview source={view.source} />
      </div>}
      {operation === 'ADJUDICATE_PROPOSITION' && <div className="pp-line pp-advice">
        <span>认定记录和裁定稿分别保存，冻结前请核对裁定稿。</span>
        <Link className="btn btn-secondary" to={'/platform/works/' + encodeURIComponent(workId) + '/compare'}>查看命题比对 →</Link>
      </div>}
      {operations.length > 1 && <section className="panel">
        <label>命题草稿用途 <select value={operation ?? ''} disabled={editorBusy}
          onChange={event => {
            const next = event.target.value as PropositionOperation
            void (async () => {
              if (!editorDirty || await confirmAction('有未保存的命题草稿，确认丢弃本地修改并切换用途？', {
                title: '切换草稿用途',
                confirmLabel: '丢弃本地修改并切换',
                cancelLabel: '继续编辑',
                danger: true,
              })) {
                setSelectedOperation(next)
              }
            })()
          }}>
          <option value="ADJUDICATE_PROPOSITION">统一裁定</option>
          <option value="ANNOTATE_PROPOSITION">个人标注 / 补交</option>
        </select></label>
      </section>}
      {operation !== 'ADJUDICATE_PROPOSITION' && editor()}
      {view.source?.permissions.adjudicateProposition && (view.frozen || view.work.state === 'PENDING_PROPOSITION_ADJUDICATION') &&
        <AdjudicationRecordsPanel source={view.source} actorId={actorId} editorBusy={editorBusy}
          renderEditor={operation === 'ADJUDICATE_PROPOSITION' ? editor : undefined} onDirty={setRecordDirty} />}
      {!view.frozen && view.drafts.some(d => d.submitted || d.operation !== operation) && <section className="pp-paper pp-history">
        <h3>本人草稿与提交记录</h3>
        {view.drafts.filter(d => d.submitted || d.operation !== operation).map(draft =>
          <div className="pp-line" key={draft.draftId}>
            <strong>{draft.operation === 'ADJUDICATE_PROPOSITION' ? '统一裁定' : '个人标注'}</strong>
            <span className="pp-hint">修订 {draft.revision}</span>
            <span className={draft.submitted ? 'badge badge-ok' : 'badge badge-warn'}>{draft.submitted ? '已提交' : '未提交'}</span>
            <button type="button" className="btn btn-secondary" disabled={detailBusy}
              onClick={() => detail?.draft.draftId === draft.draftId ? setDetail(null) : void readDraft(draft)}>
              {detail?.draft.draftId === draft.draftId ? '收起' : '查看标注'}</button>
          </div>)}
        {detailBusy && <LoadingLine />}
        <ErrorNotice error={detailError} />
        {detail && view.source && detail.parsed && <PropositionEditor key={detail.draft.draftId} source={view.source} elements={detail.parsed.elements} readOnly onChange={() => {}} />}
        {detail && <JsonDetails label="查看草稿技术详情" value={detail.content} />}
      </section>}
      <details className="json-details pp-meta">
        <summary>版本与分工</summary>
        <p>文书 {view.work.docId} · 版本 {view.work.dRev} · 指南 {view.work.gRev}</p>
        {view.source && <p>统一切分 {view.source.cRev} · {view.source.archived ? '已归档' : '未归档'}
          {view.source.permissions.annotateProposition && ' · 已分配命题标注'}
          {view.source.permissions.adjudicateProposition && ' · 已分配命题裁定'}</p>}
        {view.frozen && <JsonDetails value={view.frozen} label="查看冻结版本及引文哈希" />}
      </details>
    </>}
  </div>
}
