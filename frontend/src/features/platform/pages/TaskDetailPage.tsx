import { useEffect, useState } from 'react'
import { apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { rememberTask } from '../recentTasks'
import { EmptyLine, ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'
import { TaskConfigEditor } from './TaskConfigEditor'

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
  documents?: unknown[]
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
    const requestActor = actorId
    setBusyAction(action)
    try {
      await apiRequest(`annotation/tasks/${encodeURIComponent(taskId)}/${action}`, {
        method: 'POST',
        ifMatch: task.etag,
        autoIdempotency: true,
      })
      if (requestActor === getActorId()) {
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
              {task.taskStatus === 'DRAFT' && (
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={busyAction !== null}
                  onClick={() => runAction('publish')}
                >
                  {busyAction === 'publish' ? '发布中…' : ACTION_LABEL.publish}
                </button>
              )}
              {task.taskStatus === 'PUBLISHED' && !task.archived && (
                <button
                  type="button"
                  className="btn btn-secondary"
                  disabled={busyAction !== null}
                  onClick={() => runAction('archive')}
                >
                  {busyAction === 'archive' ? '归档中…' : ACTION_LABEL.archive}
                </button>
              )}
              {task.archived && (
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
      {loading && <LoadingLine />}

      {task && (
        <>
          <section className="panel">
            <div className="badge-row">
              <span
                className={
                  task.taskStatus === 'PUBLISHED' ? 'badge badge-ok' : 'badge badge-warn'
                }
              >
                {task.taskStatus}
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
                <dd>{task.publishedAt || '—'}</dd>
              </div>
              <div>
                <dt>修订 / ETag</dt>
                <dd>
                  <code>{task.revision ?? '—'}</code> / <code>{task.etag ?? '—'}</code>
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
                  <pre className="json-block">{JSON.stringify(task.documents, null, 2)}</pre>
                ) : (
                  <EmptyLine label="未选入文书" />
                )}
              </div>
              <div>
                <h3 className="sub-heading">两轮配置快照</h3>
                <pre className="json-block">{JSON.stringify(task.rounds ?? {}, null, 2)}</pre>
              </div>
            </div>
          </section>

          {task.taskStatus === 'DRAFT' && !task.archived && (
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
                      <th>workId</th>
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
                          {work.docId || '—'} <span className="muted">/ {work.dRev || '—'}</span>
                        </td>
                        <td>
                          <span className="badge badge-muted">{work.state}</span>
                        </td>
                        <td>
                          {work.subFlags && work.subFlags.length > 0
                            ? work.subFlags.join('、')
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

          <JsonDetails value={task} label="查看任务原始响应" />
        </>
      )}
    </div>
  )
}
