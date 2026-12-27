import { LocalTime } from '../ui'
import { useAccount, useTaskOwner } from '../access'
import { flagLabel, stateLabel } from '../stages'
import { useEffect, useState } from 'react'
import { apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { rememberTask } from '../recentTasks'
import { EmptyLine, ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'
import { TaskConfigEditor } from './TaskConfigEditor'
import { confirmAction } from '../confirm'

type WorkSummary = {
  workId: string
  docId?: string
  dRev?: string
  state: string
  subFlags?: string[]
  currentAssignments?: Record<string, unknown>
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

const ACTION_LABEL: Record<TaskAction, string> = {
  publish: '发布任务',
  archive: '归档任务（只读封存）',
  unarchive: '恢复归档',
}

export function TaskDetailPage({ taskId }: { taskId: string }) {
  const actorId = useActorId()
  const owner = useTaskOwner(taskId, useAccount())
  const [success, setSuccess] = useState('')
  const [taskState, setTaskState] = useState<ActorScopedLoad<TaskDetail | null>>({
    actorId: null,
    data: null,
    loading: false,
    error: null,
  })
  const [busyAction, setBusyAction] = useState<TaskAction | null>(null)
  const [reloadToken, setReloadToken] = useState(0)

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

  const runAction = async (action: TaskAction) => {
    if (!task?.etag) {
      return
    }
    if (action === 'archive' && !(await confirmAction('归档后任务及其工作项将变为只读，需要时可恢复归档。确定归档吗？', {
      title: '归档任务',
      confirmLabel: '确认归档',
      cancelLabel: '取消',
      danger: true,
    }))) return
    const requestActor = actorId
    setSuccess('')
    setBusyAction(action)
    try {
      await apiRequest(`annotation/tasks/${encodeURIComponent(taskId)}/${action}`, {
        method: 'POST',
        ifMatch: task.etag,
        autoIdempotency: true,
      })
      if (requestActor === getActorId()) {
        setSuccess(({publish:'任务已发布',archive:'任务已归档',unarchive:'已恢复归档任务'})[action])
        setReloadToken((value) => value + 1)
      }
    } catch (err) {
      if (requestActor === getActorId()) {
        setTaskState({ actorId: requestActor, data: task, loading: false, error: err })
      }
    } finally {
      setBusyAction(null)
    }
  }

  return (
    <div className="page">
      <PageHeader
        title={task ? `任务 ${task.taskId}` : `任务 ${taskId}`}
        subtitle={
          <>
            <Link to="/platform/tasks" className="text-link">
              ← 返回任务列表
            </Link>
            {task?.name ? ` · ${task.name}` : ''}
          </>
        }
        actions={
          task && (
            <>
              {owner && task.taskStatus === 'DRAFT' && (
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={busyAction !== null || (task.missingForPublish?.length ?? 0) > 0}
                  title={(task.missingForPublish?.length ?? 0) > 0 ? '请先补齐发布缺项' : undefined}
                  onClick={() => runAction('publish')}
                >
                  {busyAction === 'publish' ? '发布中…' : ACTION_LABEL.publish}
                </button>
              )}
              {owner && task.taskStatus === 'PUBLISHED' && !task.archived && (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={busyAction !== null}
                  onClick={() => runAction('archive')}
                >
                  {busyAction === 'archive' ? '归档中…' : ACTION_LABEL.archive}
                </button>
              )}
              {owner && task.archived && (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={busyAction !== null}
                  onClick={() => runAction('unarchive')}
                >
                  {busyAction === 'unarchive' ? '恢复中…' : ACTION_LABEL.unarchive}
                </button>
              )}
              <button
                type="button"
                className="btn btn-ghost"
                disabled={loading}
                onClick={() => setReloadToken((value) => value + 1)}
              >
                刷新
              </button>
            </>
          )
        }
      />

      <ErrorNotice error={error} />
      {success && !error && <p className="notice notice-ok" role="status">{success}</p>}
      {loading && <LoadingLine />}

      {task && owner && task.taskStatus === 'DRAFT' && !task.archived && (task.missingForPublish?.length ?? 0) > 0 && (
        <div className="notice notice-warn publish-missing" role="status">
          <strong>发布前还需补齐 {task.missingForPublish!.length} 项</strong>
          <ul className="missing-list">
            {task.missingForPublish!.map((item, index) => <li key={`${index}-${item}`}>{item}</li>)}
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
          <section className="panel">
            <div className="badge-row">
              <span
                className={
                  task.taskStatus === 'PUBLISHED' ? 'badge badge-ok' : 'badge badge-warn'
                }
              >
                {stateLabel(task.taskStatus)}
              </span>
              {task.archived && <span className="badge badge-muted">已归档</span>}
              {task.configLocked && <span className="badge badge-muted">配置已锁定</span>}
            </div>
            <dl className="meta-grid">
              <div>
                <dt>任务名称</dt>
                <dd>{task.name || '—'}</dd>
              </div>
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
            <div className="detail-columns">
              <div>
                <h3 className="sub-heading">文书清单</h3>
                {task.documents && task.documents.length > 0 ? (
                  <ul className="document-list">{task.documents.map(doc => (
                    <li key={JSON.stringify([doc.docId,doc.dRev])}>
                      <strong>{doc.title || doc.docId}</strong> {doc.caseNo}
                      <small>版本 {doc.dRev}</small>
                    </li>
                  ))}</ul>
                ) : (
                  <EmptyLine label="未选入文书" />
                )}
              </div>
              <div>
                <h3 className="sub-heading">两轮配置快照</h3>
                <dl className="round-summary">
                  {(['proposition','relation'] as const).map(key => {
                    const round = task.rounds?.[key]
                    return <div key={key}>
                      <dt>{key === 'proposition' ? '命题轮' : '关系轮'}</dt>
                      <dd>标注员　{round?.annotatorIds?.join('、') || '待分配'}</dd>
                      <dd>裁定者　{round?.adjudicatorId || '待分配'}</dd>
                    </div>
                  })}
                </dl>
              </div>
            </div>
          </section>

          {owner && task.taskStatus === 'DRAFT' && !task.archived && (
            <TaskConfigEditor
              key={`${actorId}:${task.taskId}`}
              task={task}
              onSaved={() => setReloadToken((value) => value + 1)}
            />
          )}

          <section className="panel">
            <div className="section-head">
              <h2>工作项</h2>
              <span className="muted">共 {task.works?.length ?? 0} 项当前可见工作项</span>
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
                            return label ? `${label} · ` : ''
                          })()}
                          {work.docId || '—'} <span className="muted">/ {work.dRev || '—'}</span>
                        </td>
                        <td>
                          <span className="badge badge-muted">{stateLabel(work.state)}</span>
                        </td>
                        <td>
                          {work.subFlags && work.subFlags.length > 0
                            ? work.subFlags.map(flagLabel).join('、')
                            : '—'}
                        </td>
                        <td>
                          <Link
                            to={`/platform/works/${encodeURIComponent(work.workId)}`}
                            className="text-link"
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

          <JsonDetails value={task} label="技术详情" />
        </>
      )}
    </div>
  )
}
