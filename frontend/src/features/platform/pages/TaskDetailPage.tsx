import { SuccessNotice, useActionTarget } from '../ActionFeedback'
import { DiscussionButton } from '../discussion/TaskDiscussion'
import { LocalTime } from '../ui'
import { useAccount, useOwnedTaskSummary } from '../access'
import { flagLabel, stages, stateLabel } from '../stages'
import { useCallback, useEffect, useRef, useState } from 'react'
import { apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { rememberTask } from '../recentTasks'
import { EmptyLine, ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'
import {
  TaskConfigEditor,
  type SaveDraftOutcome,
  type TaskConfigEditorHandle,
} from './TaskConfigEditor'
import { confirmAction } from '../confirm'

type WorkSummary = {
  workId: string
  docId?: string
  dRev?: string
  state: string
  subFlags?: string[]
  currentAssignments?: TaskDetail['rounds']
}

type TaskDetail = {
  taskId: string
  name?: string
  description?: string
  course?: string
  guideRevisionId?: string | null
  documents?: { docId: string; dRev: string; title?: string; caseNo?: string }[]
  enabledLabelCodes?: string[]
  cancelRequiredSubclassAcknowledged?: boolean
  diffThreshold?: number
  cutToleranceChars?: number
  advanceMode?: string
  deadlineAt?: string | null
  rounds?: {
    proposition?: {
      annotatorIds?: string[]
      adjudicatorId?: string | null
      coAssignmentAcknowledged?: boolean
    }
    relation?: {
      annotatorIds?: string[]
      adjudicatorId?: string | null
      coAssignmentAcknowledged?: boolean
    }
  }
  taskStatus: string
  publishedAt?: string
  configLocked?: boolean
  missingForPublish?: string[]
  archived?: boolean
  archivedAt?: string
  archivedBy?: string
  works?: WorkSummary[]
  revision?: number
  etag?: string
}

type TaskAction = 'publish' | 'archive' | 'unarchive'
type ArchiveAction = 'archive' | 'unarchive'
type TaskBusy = 'save' | 'publish' | 'savePublish' | ArchiveAction

const ACTION_LABEL: Record<TaskAction, string> = {
  publish: '发布任务',
  archive: '归档任务（只读封存）',
  unarchive: '恢复归档',
}

const ACTION_DONE: Record<TaskAction, string> = {
  publish: '任务已发布',
  archive: '任务已归档',
  unarchive: '已恢复归档任务',
}

type DocRef = { docId: string; dRev: string; title?: string; caseNo?: string }

function DocumentViewer({ doc, onClose }: { doc: DocRef; onClose: () => void }) {
  const [content, setContent] = useState<{ fullText?: string; reasoningText?: string } | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<unknown>(null)

  useEffect(() => {
    let active = true
    setLoading(true)
    setError(null)
    setContent(null)
    apiRequest<{ fullText?: string; reasoningText?: string }>(
      `annotation/documents/${encodeURIComponent(doc.docId)}/${encodeURIComponent(doc.dRev)}`,
    )
      .then((data) => { if (active) setContent(data) })
      .catch((err: unknown) => { if (active) setError(err) })
      .finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [doc.docId, doc.dRev])

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.key === 'Escape') onClose() }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  return (
    <div className="confirm-backdrop" role="presentation" onMouseDown={onClose}>
      <div
        className="confirm-dialog doc-viewer"
        role="dialog"
        aria-modal="true"
        aria-labelledby="doc-viewer-title"
        onMouseDown={(event) => event.stopPropagation()}
      >
        <div className="doc-viewer-head">
          <div>
            <h2 id="doc-viewer-title">{doc.title || doc.docId}</h2>
            <p className="doc-viewer-meta">
              {doc.caseNo && <span>{doc.caseNo}</span>}
              <span>{doc.docId} · 版本 {doc.dRev}</span>
            </p>
          </div>
          <button type="button" className="btn btn-secondary" onClick={onClose}>关闭</button>
        </div>
        {loading && <LoadingLine label="读取文书原文…" />}
        <ErrorNotice inline error={error} />
        {content && <>
          {content.reasoningText && <section className="doc-viewer-section">
            <h3>裁判理由区</h3>
            <p className="doc-viewer-text">{content.reasoningText}</p>
          </section>}
          <section className="doc-viewer-section">
            <h3>文书全文</h3>
            <p className="doc-viewer-text">{content.fullText || '（空）'}</p>
          </section>
        </>}
      </div>
    </div>
  )
}

function CreatorProgress({ task }: { task: TaskDetail }) {
  const works = task.works ?? []
  const [filter, setFilter] = useState('')
  const counts = new Map<string, number>()
  for (const work of works) counts.set(work.state, (counts.get(work.state) ?? 0) + 1)
  const selected = counts.has(filter) ? filter : ''
  const visible = selected ? works.filter(work => work.state === selected) : works
  const done = counts.get('FINALIZED') ?? 0
  const order: string[] = stages.map(stage => stage[0])
  const options = [...counts.keys()].sort((a,b) => order.indexOf(a) - order.indexOf(b))
  return <section className="panel task-works creator-progress">
    <div className="section-head">
      <h2>工作项进度</h2>
      {works.length > 0 && <div className="creator-meter">
        <progress value={done} max={works.length} aria-label="已定稿工作项" />
        已定稿 <strong>{done} / {works.length}</strong>
      </div>}
    </div>
    {options.length > 1 && <div className="creator-filters" role="group" aria-label="按阶段筛选工作项">
      {['', ...options].map(state => <button type="button" key={state} aria-pressed={selected === state}
        onClick={() => setFilter(state)}>{state ? stateLabel(state) : '全部'} <b>{state ? counts.get(state) : works.length}</b></button>)}
    </div>}
    {!works.length ? <EmptyLine label="暂无可见工作项" /> :
      <div className="creator-scroll">
        <table className="data-table" aria-label="工作项进度">
          <thead><tr><th>文书与工作项</th><th>当前阶段</th><th>命题轮人员</th><th>关系轮人员</th><th>操作</th></tr></thead>
          <tbody>{visible.map(work => {
            const doc = task.documents?.find(item => item.docId === work.docId && (!work.dRev || item.dRev === work.dRev))
            const name = doc?.caseNo || doc?.title || work.docId || work.workId
            return <tr key={work.workId}>
              <td><strong className="work-doc">{name}</strong><span className="work-ref">{work.workId}</span></td>
              <td><span className={'badge ' + (work.state === 'FINALIZED' ? 'badge-ok' : 'badge-warn')}>{stateLabel(work.state)}</span>
                {work.subFlags?.map(flag => <span key={flag} className="work-flag">{flagLabel(flag)}</span>)}</td>
              {(['proposition','relation'] as const).map(key => {
                const round = work.currentAssignments?.[key]
                return <td key={key} data-round={key === 'proposition' ? '命题轮' : '关系轮'}>
                  {round ? <><div><small>标注</small>{round.annotatorIds?.join('、') || '待分配'}</div>
                    <div><small>裁定</small>{round.adjudicatorId || '待分配'}</div></> : '暂无人员信息'}
                </td>
              })}
              <td><Link className="text-link work-open" to={'/platform/works/' + encodeURIComponent(work.workId)}>打开工作项 →</Link></td>
            </tr>
          })}</tbody>
        </table>
      </div>}
  </section>
}



export function TaskDetailPage({ taskId }: { taskId: string }) {
  const actorId = useActorId()
  const [reloadToken, setReloadToken] = useState(0)
  const ownedTask = useOwnedTaskSummary(taskId, useAccount(), reloadToken)
  const owner = !!ownedTask
  const actionTarget = useActionTarget()
  const [headerError, setHeaderError] = useState<unknown>(null)
  const [headerSuccess, setHeaderSuccess] = useState('')
  const [archiveError, setArchiveError] = useState<unknown>(null)
  const [archiveSuccess, setArchiveSuccess] = useState('')
  const [dirty, setDirty] = useState(false)
  const [taskState, setTaskState] = useState<ActorScopedLoad<TaskDetail | null>>({
    actorId: null,
    data: null,
    loading: false,
    error: null,
  })
  const [busy, setBusy] = useState<TaskBusy | null>(null)
  const [viewingDoc, setViewingDoc] = useState<DocRef | null>(null)
  const editorRef = useRef<TaskConfigEditorHandle>(null)
  const activeFlowRef = useRef(0)
  const flowCounterRef = useRef(0)

  const handleDirtyChange = useCallback((next: boolean) => {
    setDirty(next)
    if (next) {
      setHeaderSuccess('')
    }
  }, [])

  const beginFlow = () => {
    if (activeFlowRef.current !== 0) {
      return 0
    }
    const flowId = flowCounterRef.current + 1
    flowCounterRef.current = flowId
    activeFlowRef.current = flowId
    return flowId
  }

  const endFlow = (flowId: number) => {
    if (activeFlowRef.current === flowId) {
      activeFlowRef.current = 0
      setBusy(null)
    }
  }

  const applySavedDraft = (
    saved: Extract<SaveDraftOutcome, { kind: 'saved' }>,
    requestActor: string,
  ) => {
    setTaskState((prev) => {
      if (prev.actorId !== requestActor || prev.data?.taskId !== taskId) {
        return prev
      }
      return {
        ...prev,
        data: {
          ...prev.data,
          etag: saved.etag ?? prev.data.etag,
          revision: saved.revision ?? prev.data.revision,
          missingForPublish: saved.missingForPublish,
        },
      }
    })
  }

  useEffect(() => {
    setViewingDoc(null)
    setHeaderError(null)
    setHeaderSuccess('')
    setArchiveError(null)
    setArchiveSuccess('')
    setDirty(false)
    setBusy(null)
    activeFlowRef.current = 0
  }, [actorId, taskId])

  useEffect(() => {
    let active = true
    const requestActor = actorId
    setTaskState((prev) =>
      prev.actorId === requestActor && prev.data?.taskId === taskId
        ? { ...prev, loading: true, error: null }
        : { actorId: requestActor, data: null, loading: true, error: null },
    )
    apiRequest<TaskDetail>(`annotation/tasks/${encodeURIComponent(taskId)}`)
      .then((data) => {
        if (!active) {
          return
        }
        setTaskState({ actorId: requestActor, data, loading: false, error: null })
        rememberTask(data.taskId, data.name)
      })
      .catch((err: unknown) => {
        if (active) {
          setTaskState({ actorId: requestActor, data: null, loading: false, error: err })
        }
      })
    return () => {
      active = false
    }
  }, [taskId, actorId, reloadToken])

  const view = actorScopedView(actorId, taskState, null)
  const task = view.data
  const loading = view.loading
  const error = view.error

  const handleSave = async () => {
    const editor = editorRef.current
    if (!editor || !task?.etag || !actorId) {
      return
    }
    const flowId = beginFlow()
    if (!flowId) {
      return
    }
    const requestActor = actorId
    setHeaderError(null)
    setHeaderSuccess('')
    setBusy('save')
    try {
      const outcome = await editor.saveDraft()
      if (activeFlowRef.current !== flowId || requestActor !== getActorId() || outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'invalid' || outcome.kind === 'error') {
        setHeaderError(outcome.error)
        return
      }
      applySavedDraft(outcome, requestActor)
      const missing = outcome.missingForPublish.length
      setHeaderSuccess(
        outcome.hasUnsavedChanges
          ? '草稿已保存，但保存期间配置又有修改，请再次保存。'
          : missing > 0
            ? `草稿已保存，发布前还需补齐 ${missing} 项。`
            : '草稿已保存。',
      )
      setReloadToken((value) => value + 1)
    } finally {
      endFlow(flowId)
    }
  }

  const handlePublish = async () => {
    const editor = editorRef.current
    if (!editor || !task?.etag || !actorId) {
      return
    }
    const needsSave = dirty || editor.isDirty()
    const flowId = beginFlow()
    if (!flowId) {
      return
    }
    const requestActor = actorId
    try {
      let publishEtag = task.etag
      if (needsSave) {
        const accepted = await confirmAction(
          '当前草稿配置有未保存的修改。是否先保存草稿，再发布任务？',
          {
            title: '保存并发布任务',
            confirmLabel: '保存并发布',
            cancelLabel: '取消',
          },
        )
        if (!accepted || activeFlowRef.current !== flowId || requestActor !== getActorId()) {
          return
        }
        setHeaderError(null)
        setHeaderSuccess('')
        setBusy('savePublish')
        const saved = await editor.saveDraft()
        if (activeFlowRef.current !== flowId || requestActor !== getActorId() || saved.kind === 'stale') {
          return
        }
        if (saved.kind === 'invalid' || saved.kind === 'error') {
          setHeaderError(saved.error)
          return
        }
        applySavedDraft(saved, requestActor)
        if (!saved.etag) {
          setHeaderError(new Error('草稿已保存，但未获取到最新任务版本，请刷新后重试。'))
          setReloadToken((value) => value + 1)
          return
        }
        if (saved.hasUnsavedChanges) {
          setHeaderError(new Error('草稿已保存，但保存期间配置又有修改，请确认后再点击发布任务。'))
          setReloadToken((value) => value + 1)
          return
        }
        if (saved.missingForPublish.length) {
          setHeaderSuccess('草稿已保存，补齐下方缺项后即可发布。')
          setReloadToken(value => value + 1)
          return
        }
        publishEtag = saved.etag
      } else {
        setHeaderError(null)
        setHeaderSuccess('')
        setBusy('publish')
      }
      try {
        await apiRequest(`annotation/tasks/${encodeURIComponent(taskId)}/publish`, {
          method: 'POST',
          ifMatch: publishEtag,
          autoIdempotency: true,
        })
        if (activeFlowRef.current === flowId && requestActor === getActorId()) {
          setHeaderError(null)
          setHeaderSuccess(ACTION_DONE.publish)
          setReloadToken((value) => value + 1)
        }
      } catch (err) {
        if (activeFlowRef.current === flowId && requestActor === getActorId()) {
          setHeaderSuccess('')
          setHeaderError(err)
          setReloadToken((value) => value + 1)
        }
      }
    } finally {
      endFlow(flowId)
    }
  }

  const runArchive = async (action: ArchiveAction) => {
    if (!task?.etag || !actorId) {
      return
    }
    const flowId = beginFlow()
    if (!flowId) {
      return
    }
    const requestActor = actorId
    try {
      if (action === 'archive' && !(await confirmAction('归档后任务及其工作项将变为只读，需要时可恢复归档。确定归档吗？', {
        title: '归档任务',
        confirmLabel: '确认归档',
        cancelLabel: '取消',
        danger: true,
      }))) return
      if (activeFlowRef.current !== flowId || requestActor !== getActorId()) {
        return
      }
      setArchiveError(null)
      setArchiveSuccess('')
      setBusy(action)
      await apiRequest(`annotation/tasks/${encodeURIComponent(taskId)}/${action}`, {
        method: 'POST',
        ifMatch: task.etag,
        autoIdempotency: true,
      })
      if (activeFlowRef.current === flowId && requestActor === getActorId()) {
        setArchiveSuccess(ACTION_DONE[action])
        setReloadToken((value) => value + 1)
      }
    } catch (err) {
      if (activeFlowRef.current === flowId && requestActor === getActorId()) {
        setArchiveSuccess('')
        setArchiveError(err)
      }
    } finally {
      endFlow(flowId)
    }
  }

  const roundList = task && <>
    <dl className="round-summary">
                  {(['proposition','relation'] as const).map(key => {
                    const round = task.rounds?.[key]
                    return <div key={key}>
                      <dt>{key === 'proposition' ? '命题轮' : '关系轮'}</dt>
                      <dd>
                        <span className="round-role">标注员</span>
                        {round?.annotatorIds?.length
                          ? round.annotatorIds.map((id, index) => <span className="round-chip" key={`${index}-${id}`}>{id}</span>)
                          : <span className="round-todo">待分配</span>}
                      </dd>
                      <dd>
                        <span className="round-role">裁定者</span>
                        {round?.adjudicatorId
                          ? <span className="round-chip">{round.adjudicatorId}</span>
                          : <span className="round-todo">待分配</span>}
                      </dd>
                    </div>
                  })}
                </dl>
  </>

  const metadata = task && <>
    <dl className="meta-grid">
              <div>
                <dt>所属课程</dt>
                <dd>{task.course || '—'}</dd>
              </div>
              <div>
                <dt>指南版本</dt>
                <dd>{task.guideRevisionId || '未绑定'}</dd>
              </div>
              <div>
                <dt>发布时间</dt>
                <dd><LocalTime value={task.publishedAt}/></dd>
              </div>
              <div>
                <dt>修订版本</dt>
                <dd>
                  <code>{task.revision ?? '—'}</code>
                </dd>
              </div>
              {task.archived && (
                <div>
                  <dt>归档信息</dt>
                  <dd>
                    {task.archivedBy || '—'} · {task.archivedAt || '—'}
                  </dd>
                </div>
              )}
            </dl>
            {task.description && <p className="description-line">{task.description}</p>}
  </>

  const documents = task && <>
    <h3 className="sub-heading">文书清单</h3>
                {task.documents && task.documents.length > 0 ? (
                  <ul className="document-list">{task.documents.map(doc => (
                    <li key={JSON.stringify([doc.docId,doc.dRev])}>
                      <button
                        type="button"
                        className="doc-open"
                        onClick={() => setViewingDoc(doc)}
                        title="点击查看文书原文"
                      >
                        <strong>{doc.title || doc.docId}</strong>
                        <span className="doc-meta">
                          {doc.caseNo && <span>{doc.caseNo}</span>}
                          <small>版本 {doc.dRev}</small>
                        </span>
                      </button>
                    </li>
                  ))}</ul>
                ) : (
                  <EmptyLine label="未选入文书" />
                )}
  </>

  const missingForPublish = task?.missingForPublish ??
    (task?.etag && task.etag === ownedTask?.etag ? ownedTask.missingForPublish : undefined) ?? []
  const publishBlockedByMissing = missingForPublish.length > 0 && !dirty
  const refresh = () => {
    setHeaderError(null)
    setHeaderSuccess('')
    setArchiveError(null)
    setArchiveSuccess('')
    setReloadToken((value) => value + 1)
  }

  return (
    <div className={owner ? 'page task-detail creator-detail' : 'page task-detail'}>
      <PageHeader
        title={owner && task?.name?.trim() ? task.name : '任务 ' + taskId}
        subtitle={
          owner && task ? <div className="creator-context">
            <span className={'badge ' + (task.archived ? 'badge-archived' : task.taskStatus === 'PUBLISHED' ? 'badge-ok' : 'badge-warn')}>
              {task.archived ? '已归档' : stateLabel(task.taskStatus)}
            </span>
            <span>编号 {task.taskId}</span>
            {task.course && <span>{task.course}</span>}
            <span>文书 {task.documents?.length ?? 0} 份</span>
            <span>{task.deadlineAt ? <>截止 <LocalTime value={task.deadlineAt} /></> : '未设截止时间'}</span>
            <Link to="/platform/tasks" className="text-link" data-back>返回任务列表</Link>
          </div> : <Link to="/platform/tasks" className="text-link task-back" data-back>
            返回任务列表
          </Link>
        }
        actions={
          task && (
            <>
              {(owner || task.taskStatus === 'PUBLISHED') && <DiscussionButton taskId={task.taskId}/>}
              {owner && task.taskStatus === 'DRAFT' && !task.archived && (
                <>
                  <button
                    type="button"
                    className="btn btn-secondary"
                    disabled={busy !== null || !actorId || !task.etag}
                    onClickCapture={actionTarget.capture}
                    onClick={() => { void handleSave() }}
                  >
                    {busy === 'save' ? '保存中…' : '保存草稿配置'}
                  </button>
                  <button
                    type="button"
                    className="btn btn-primary"
                    disabled={busy !== null || !actorId || !task.etag || publishBlockedByMissing}
                    title={publishBlockedByMissing ? '请先补齐发布缺项' : undefined}
                    onClickCapture={actionTarget.capture}
                    onClick={() => { void handlePublish() }}
                  >
                    {busy === 'publish'
                      ? '发布中…'
                      : busy === 'savePublish'
                        ? '保存并发布中…'
                        : ACTION_LABEL.publish}
                  </button>
                </>
              )}
              <button
                type="button"
                className="btn btn-ghost"
                disabled={loading}
                onClickCapture={actionTarget.capture}
                onClick={refresh}
              >
                刷新
              </button>
            </>
          )
        }
      />

      <ErrorNotice inline error={error} />
      <ErrorNotice target={actionTarget} error={headerError} />
      <SuccessNotice target={actionTarget}>{!headerError && headerSuccess}</SuccessNotice>
      {loading && <LoadingLine />}

      {task && owner && task.taskStatus === 'DRAFT' && !task.archived && missingForPublish.length > 0 && (
        <div className="notice action-required publish-missing" role="status">
          <strong>{dirty ? '上次保存时还缺' : '发布前还需补齐'} {missingForPublish.length} 项</strong>
          <ul className="missing-list">
            {missingForPublish.map((item, index) => <li key={`${index}-${item}`}>
              {item.replace('（guideRevisionId 为空）', '').replace('须记录兼任标记 coAssignmentAcknowledged=true', '请勾选确认兼任')}
            </li>)}
          </ul>
          <button
            type="button"
            className="btn btn-secondary"
            onClick={() => document.getElementById('task-config-editor')?.scrollIntoView({ behavior: 'smooth', block: 'start' })}
          >
            去补全配置
          </button>
        </div>
      )}
      {task && (
        <>
          {owner ? <>
            {task.taskStatus !== 'DRAFT' && <CreatorProgress key={task.taskId} task={task} />}
          {owner && task.taskStatus === 'DRAFT' && !task.archived && (
            <TaskConfigEditor
              key={`${actorId}:${task.taskId}`}
              ref={editorRef}
              task={task}
              onRequestSave={() => { void handleSave() }}
              onDirtyChange={handleDirtyChange}
            />
          )}


            <section className="panel creator-record">
              <div className="section-head">
                <h2>{task.configLocked ? '发布时的人员配置' : '已保存的人员配置'}</h2>
                {task.configLocked && <span className="badge badge-locked">配置已锁定</span>}
              </div>
                {roundList}
              <details key={task.taskId} className="task-overview creator-files" open>
                <summary>文书清单与任务信息</summary>
            {metadata}
                {documents}

              </details>
            </section>
            {(task.taskStatus === 'PUBLISHED' || task.archived) && <div className="creator-archive">
              <span>{task.archived ? '任务已归档，当前仅供查阅。' : '归档后任务将进入只读状态。'}</span>
          {owner && task.taskStatus === 'PUBLISHED' && !task.archived && (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={busy !== null}
                  onClick={() => { void runArchive('archive') }}
                >
                  {busy === 'archive' ? '归档中…' : ACTION_LABEL.archive}
                </button>
              )}
              {owner && task.archived && (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={busy !== null}
                  onClick={() => { void runArchive('unarchive') }}
                >
                  {busy === 'unarchive' ? '恢复中…' : ACTION_LABEL.unarchive}
                </button>
              )}

              <ErrorNotice inline error={archiveError} />
              <SuccessNotice>{archiveSuccess}</SuccessNotice>
            </div>}
          </> : <>
          <section className="panel task-overview">
            <div className="task-hero">
              <div className="task-name-block">
                <span className="task-name-label">任务名称</span>
                <h2 className="task-name">{task.name || '—'}</h2>
              </div>
              <div className="badge-row">
                <span
                  className={
                    task.taskStatus === 'PUBLISHED' ? 'badge badge-ok' : 'badge badge-warn'
                  }
                >
                  {stateLabel(task.taskStatus)}
                </span>
                {task.archived && <span className="badge badge-archived">已归档</span>}
                {task.configLocked && <span className="badge badge-locked">配置已锁定</span>}
              </div>
            </div>
            {metadata}
            <div className="detail-columns">
              <div className="detail-col">
                {documents}
              </div>
              <div className="detail-col">
                <h3 className="sub-heading">两轮配置快照</h3>
                {roundList}
              </div>
            </div>
          </section>

          <section className="panel task-works">
            <div className="section-head">
              <h2>工作项</h2>
              <span className="works-hint">共 {task.works?.length ?? 0} 项当前可见工作项</span>
            </div>
            {!task.works || task.works.length === 0 ? (
              <EmptyLine label="暂无可见工作项（草稿任务发布后生成，或当前角色未被分配到工作项）" />
            ) : (
              <div className="table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>工作项编号</th>
                      <th>文书</th>
                      <th>状态</th>
                      <th>子标记</th>
                      <th>操作</th>
                    </tr>
                  </thead>
                  <tbody>
                    {task.works.map((work) => (
                      <tr key={work.workId}>
                        <td>
                          <code>{work.workId}</code>
                        </td>
                        <td>
                          {(() => {
                            const doc = task.documents?.find((item) => item.docId === work.docId)
                            const label = doc?.title || doc?.caseNo
                            return label ? <strong className="work-doc">{label}</strong> : null
                          })()}
                          <span className="work-ref">
                            {work.docId || '—'} <span className="muted">/ {work.dRev || '—'}</span>
                          </span>
                        </td>
                        <td>
                          <span className={work.state === 'FINALIZED' ? 'badge badge-ok' : 'badge badge-muted'}>
                            {stateLabel(work.state)}
                          </span>
                        </td>
                        <td>
                          {work.subFlags && work.subFlags.length > 0 ? (
                            <span className="work-flags">
                              {work.subFlags.map((flag, index) => (
                                <span className="work-flag" key={`${index}-${flag}`}>{flagLabel(flag)}</span>
                              ))}
                            </span>
                          ) : '—'}
                        </td>
                        <td>
                          <Link
                            to={`/platform/works/${encodeURIComponent(work.workId)}`}
                            className="text-link work-open"
                          >
                            打开工作项 →
                          </Link>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </section>

          </>}
          <JsonDetails value={task} label="技术详情" />
        </>
      )}
      {viewingDoc && <DocumentViewer doc={viewingDoc} onClose={() => setViewingDoc(null)} />}
    </div>
  )
}
