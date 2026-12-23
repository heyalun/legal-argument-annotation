import { useEffect, useState } from 'react'
import { apiRequest, getActorId } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link } from '../../router'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../platform/ui'
import { loadWorkView, type DraftSummary, type WorkView } from './workView'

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
  return <div className="page" data-proposition-page="work" data-work-id={workId}>
    <PageHeader title="命题标注" subtitle={<Link className="text-link"
      to={'/platform/works/' + encodeURIComponent(workId)}>← 返回工作项概览</Link>}
      actions={<button type="button" className="btn btn-secondary" disabled={detailBusy}
        onClick={() => { setView(null); setDetail(null); setGeneration((value) => value + 1) }}>刷新</button>} />
    {!actorId && <p className="notice">请先选择登录主体。</p>}
    <ErrorNotice error={error} />
    {actorId && !view && !error && <LoadingLine />}
    {view && <>
      <section className="panel">
        <h2>{view.work.stateName ?? view.work.state}</h2>
        <p>文书 {view.work.docId} · 指南 {view.work.gRev} · 文书版本 {view.work.dRev}</p>
        {view.frozen ? <p>活跃冻结版 {view.frozen.pRev} · 统一切割版 {view.frozen.cRev} · 只读</p>
          : <p className="muted">等待平台提供本工作项已绑定的裁判理由原文、统一切割版及当前主体写权限，编辑和提交暂不可用。</p>}
      </section>
      {view.frozen ? <section className="panel">
        <h2>冻结命题集（{view.frozen.elements.length}）</h2>
        <ol>{view.frozen.elements.map((element) => <li key={element.elementId}>
          {element.displayNo} · {element.typeCode} · [{element.start16}, {element.end16}) · {element.elementId}
        </li>)}</ol>
        <JsonDetails value={view.frozen} label="查看冻结版本及引文哈希" />
      </section> : <section className="panel">
        <h2>个人命题草稿</h2>
        {view.drafts.length === 0 && <p className="muted">暂无个人命题草稿。</p>}
        {view.drafts.map((draft) => <p key={draft.draftId}>{draft.draftId} · 修订 {draft.revision}
          {' · '}{draft.submitted ? '已提交，只读' : '未提交'}{' '}
          <button className="btn btn-secondary" type="button" disabled={detailBusy}
            onClick={() => void readDraft(draft)}>查看</button>
        </p>)}
        {detailBusy && <LoadingLine />}
        <ErrorNotice error={detailError} />
        {detail && <JsonDetails label={'草稿 ' + detail.draft.draftId + ' 已保存内容'} value={detail.content} />}
      </section>}
    </>}
  </div>
}
