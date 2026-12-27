import { useEffect, useState } from 'react'
import { apiRequest, getActorId } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link, useUnsavedChanges } from '../../router'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../platform/ui'
import { confirmAction } from '../platform/confirm'
import { loadWorkView, type DraftSummary, type WorkView } from './workView'
import { PropositionEditor } from './PropositionEditor'
import { AdjudicationRecordsPanel } from './AdjudicationRecordsPanel'
import { PropositionWritePanel } from './PropositionWritePanel'
import { availableEditOperations, type PropositionOperation } from './writeFlow'

export function WorkPropositionPage({ workId }: { workId: string }) {
  const actorId = useActorId()
  // The key isolates all local state before a render of another actor or work item.
  return <ScopedWorkPropositionPage key={JSON.stringify([actorId, workId])} workId={workId} actorId={actorId} />
}

function ScopedWorkPropositionPage({ workId, actorId }: { workId: string; actorId: string }) {
  const [view, setView] = useState<WorkView | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [detail, setDetail] = useState<{ draft: DraftSummary; content: unknown } | null>(null)
  const [detailError, setDetailError] = useState<unknown>(null)
  const [detailBusy, setDetailBusy] = useState(false)
  const [generation, setGeneration] = useState(0)
  const [editorDirty, setEditorDirty] = useState(false)
  useUnsavedChanges(editorDirty, '命题草稿有未保存的修改。确定丢弃修改并离开吗？', () => getActorId() === actorId)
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

  async function readDraft(draft: DraftSummary) {
    setDetail(null); setDetailError(null); setDetailBusy(true)
    try {
      const value = await apiRequest<DraftSummary & { content: string }>(
        'annotation/works/' + encodeURIComponent(workId) + '/drafts/' + encodeURIComponent(draft.draftId))
      if (getActorId() !== actorId) return
      if (value.ownerId !== actorId || value.workId !== workId || value.draftId !== draft.draftId
        || value.kind !== 'PROPOSITION') throw new Error('个人草稿身份不一致')
      setDetail({ draft: value, content: value.content ? JSON.parse(value.content) : null })
    } catch (failure) {
      if (getActorId() === actorId) setDetailError(failure)
    } finally {
      if (getActorId() === actorId) setDetailBusy(false)
    }
  }
  const operations = view?.source && !view.frozen ? availableEditOperations(view.source) : []
  const operation = selectedOperation && operations.includes(selectedOperation)
    ? selectedOperation : operations[0] ?? null
  function reload() {
    setView(null); setDetail(null); setGeneration(value => value + 1)
  }
  return <div className="page" data-proposition-page="work" data-work-id={workId}>
    <PageHeader title="命题标注" subtitle={<Link className="text-link"
      to={'/platform/works/' + encodeURIComponent(workId)}>← 返回工作项概览</Link>}
      actions={<button type="button" className="btn btn-secondary" disabled={detailBusy || editorBusy}
        onClick={() => void (async () => {
          if (!editorDirty || await confirmAction('有未保存的命题草稿，确认丢弃本地修改并刷新？', {
            title: '刷新命题草稿',
            confirmLabel: '丢弃本地修改并刷新',
            cancelLabel: '继续编辑',
            danger: true,
          })) reload()
        })()}>刷新</button>} />
    {writeNotice && <p className="notice notice-ok" role="status">{writeNotice}</p>}
    {!actorId && <p className="notice">请先选择登录主体。</p>}
    <ErrorNotice error={error} />
    {actorId && !view && !error && <LoadingLine />}
    {view && <>
      <section className="panel">
        <h2>{view.work.stateName ?? view.work.state}</h2>
        <p>文书 {view.work.docId} · 指南 {view.work.gRev} · 文书版本 {view.work.dRev}</p>
        {view.frozen ? <p>活跃冻结版 {view.frozen.pRev} · 统一切割版 {view.frozen.cRev} · 只读</p>
          : view.source
            ? <p>统一切割版 {view.source.cRev} · {view.source.archived ? '已归档' : '未归档'} ·
              {view.source.permissions.annotateProposition ? ' 已分配命题标注' : ''}
              {view.source.permissions.adjudicateProposition ? ' 已分配命题裁定' : ''}
              {!view.source.permissions.annotateProposition && !view.source.permissions.adjudicateProposition
                ? ' 无命题写权限' : ''} · {operation ? '当前阶段可保存对应命题草稿。' : '当前阶段仅可查看。'}</p>
            : <p className="muted">本工作项尚未完成命题绑定，原文、编辑和提交暂不可用。</p>}
        {view.frozen && view.source?.archived && <p className="muted">已归档，只读封存。</p>}
      </section>
      {view.frozen && view.source ? <>
        <PropositionEditor source={view.source} elements={view.frozen.elements} readOnly onChange={() => {}} />
        <section className="panel">
        <JsonDetails value={view.frozen} label="查看冻结版本及引文哈希" />
        </section>
      </> : <>
        {view.source && <section className="panel">
          <h2>裁判理由原文</h2>
          <textarea readOnly className="proposition-original" aria-label="裁判理由原文"
            value={view.source.reasoningText} />
          <details>
            <summary>统一切割版（{view.source.cutUnits.length} 个单元）</summary>
            <ol>{view.source.cutUnits.map(unit => <li key={unit.unitId}>
              {view.source!.reasoningText.slice(unit.start16, unit.end16)} [{unit.start16}, {unit.end16})
            </li>)}</ol>
          </details>
          <p className="muted">启用标签：{view.source.enabledLabelCodes.join('、')}</p>
        </section>}
        <section className="panel">
        <h2>本人命题草稿</h2>
        {view.drafts.length === 0 && <p className="muted">暂无命题草稿。</p>}
        {view.drafts.map((draft) => <p key={draft.draftId}>{draft.draftId} · 修订 {draft.revision}
          {' · '}{draft.operation === 'ADJUDICATE_PROPOSITION' ? '统一裁定' : '个人标注'}
          {' · '}{draft.submitted ? '已提交，只读' : '未提交'}{' '}
          <button className="btn btn-secondary" type="button" disabled={detailBusy}
            onClick={() => void readDraft(draft)}>查看</button>
        </p>)}
        {detailBusy && <LoadingLine />}
        <ErrorNotice error={detailError} />
        {detail && <JsonDetails label={'草稿 ' + detail.draft.draftId + ' 已保存内容'} value={detail.content} />}
        </section>
      </>}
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
      {view.source && operation && <PropositionWritePanel key={operation} source={view.source} actorId={actorId}
        operation={operation} onDirtyChange={setEditorDirty} onBusyChange={setEditorBusy}
        onSubmitted={message => { setWriteNotice(message); reload() }} />}
      {view.source?.permissions.adjudicateProposition && (view.frozen || view.work.state === 'PENDING_PROPOSITION_ADJUDICATION') &&
        <AdjudicationRecordsPanel source={view.source} actorId={actorId} />}
    </>}
  </div>
}
