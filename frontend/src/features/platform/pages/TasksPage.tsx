import { LocalTime } from '../ui'
import { stateLabel } from '../stages'
import { DocumentFields, parseDocuments } from './DocumentFields'
import { hasRole, useAccount } from '../access'
import { useEffect, useState, type FormEvent } from 'react'
import { apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link, useRouter } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import { listRecentTasks } from '../recentTasks'
import { submitCreateTask } from '../taskCreation'
import { EmptyLine, ErrorNotice, LoadingLine, PageHeader } from '../ui'
import { useReferenceOptions } from '../referenceOptions'
import { formatLocalDateTimeLabel, fromLocalDateTimeValue } from '../time'

type TaskSummary = {
  taskId: string
  name?: string
  description?: string
  course?: string
  guideRevisionId?: string | null
  taskStatus: string
  publishedAt?: string | null
  configLocked?: boolean
  archived?: boolean
  archivedAt?: string | null
  archivedBy?: string | null
  deadlineAt?: string | null
  createdBy?: string
  documentCount?: number
  workCount?: number
  missingForPublish?: string[]
  revision?: number
  etag?: string
}

type TaskListResponse = {
  tasks: TaskSummary[]
  total: number
}

type DocumentEntry = {
  docId: string
  dRev: string
  title?: string
  caseNo?: string
}

function splitIds(raw: string): string[] {
  return raw
    .split(/[,，\s]+/)
    .map((item) => item.trim())
    .filter(Boolean)
}

function buildRound(
  annotatorsRaw: string,
  adjudicatorRaw: string,
  coAcknowledged: boolean,
): Record<string, unknown> | null {
  const annotatorIds = splitIds(annotatorsRaw)
  const adjudicatorId = adjudicatorRaw.trim()
  if (annotatorIds.length === 0 && !adjudicatorId && !coAcknowledged) {
    return null
  }
  return {
    annotatorIds,
    adjudicatorId: adjudicatorId || null,
    coAssignmentAcknowledged: coAcknowledged,
  }
}

export function TasksPage() {
  const { navigate } = useRouter()
  const actorId = useActorId()
  const canCreate = hasRole(useAccount(), 'TASK_CREATOR')
  const [lookupId, setLookupId] = useState('')
  const reference = useReferenceOptions()
  const [creating, setCreating] = useState(false)
  const [step, setStep] = useState(1)
  const [stepError, setStepError] = useState<string | null>(null)
  const [listState, setListState] = useState<ActorScopedLoad<{ tasks: TaskSummary[] }>>({
    actorId: null,
    data: { tasks: [] },
    loading: false,
    error: null,
  })
  const [listReloadToken, setListReloadToken] = useState(0)

  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const [course, setCourse] = useState('')
  const [guideRevisionId, setGuideRevisionId] = useState('')
  const [documentsText, setDocumentsText] = useState('')
  const [diffThreshold, setDiffThreshold] = useState('0.10')
  const [cutToleranceChars, setCutToleranceChars] = useState('2')
  const [advanceMode, setAdvanceMode] = useState<'MANUAL' | 'AUTO'>('MANUAL')
  const [deadlineAt, setDeadlineAt] = useState('')
  const [propAnnotators, setPropAnnotators] = useState('')
  const [propAdjudicator, setPropAdjudicator] = useState('')
  const [relAnnotators, setRelAnnotators] = useState('')
  const [relAdjudicator, setRelAdjudicator] = useState('')
  const [propCoAck, setPropCoAck] = useState(false)
  const [relCoAck, setRelCoAck] = useState(false)

  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)

  useEffect(() => {
    setName('')
    setDescription('')
    setCourse('')
    setGuideRevisionId('')
    setDocumentsText('')
    setDiffThreshold('0.10')
    setCutToleranceChars('2')
    setAdvanceMode('MANUAL')
    setDeadlineAt('')
    setPropAnnotators('')
    setPropAdjudicator('')
    setRelAnnotators('')
    setRelAdjudicator('')
    setPropCoAck(false)
    setRelCoAck(false)
    setBusy(false)
    setError(null)
    setCreating(false)
    setStep(1)
    setStepError(null)
  }, [actorId])

  useEffect(() => {
    if (!actorId) {
      setListState({ actorId: '', data: { tasks: [] }, loading: false, error: null })
      return
    }
    let active = true
    const requestActor = actorId
    setListState((prev) =>
      prev.actorId === requestActor
        ? { ...prev, loading: true, error: null }
        : { actorId: requestActor, data: { tasks: [] }, loading: true, error: null },
    )
    apiRequest<TaskListResponse>('annotation/tasks')
      .then((data) => {
        if (active) {
          setListState({
            actorId: requestActor,
            data: { tasks: Array.isArray(data.tasks) ? data.tasks : [] },
            loading: false,
            error: null,
          })
        }
      })
      .catch((err: unknown) => {
        if (active) {
          setListState({
            actorId: requestActor,
            data: { tasks: [] },
            loading: false,
            error: err,
          })
        }
      })
    return () => {
      active = false
    }
  }, [actorId, listReloadToken])

  const openTask = (event: FormEvent) => {
    event.preventDefault()
    const id = lookupId.trim()
    if (!id) {
      return
    }
    navigate(`/platform/tasks/${encodeURIComponent(id)}`)
  }

  const createTask = async (event: FormEvent) => {
    event.preventDefault()
    if (step < 4) {
      nextStep()
      return
    }
    setError(null)

    let documents: DocumentEntry[]
    try { documents = parseDocuments(documentsText) }
    catch (err) { setError(err); return }

    const threshold = Number(diffThreshold)
    if (!Number.isFinite(threshold) || threshold < 0.05 || threshold > 0.3) {
      setError(new Error('差异阈值应为 0.05~0.30 之间的数值'))
      return
    }
    const tolerance = Number(cutToleranceChars)
    if (!Number.isInteger(tolerance) || tolerance < 0 || tolerance > 10) {
      setError(new Error('切点容差应为 0~10 之间的整数'))
      return
    }

    const payload: Record<string, unknown> = {
      diffThreshold: threshold,
      cutToleranceChars: tolerance,
      advanceMode,
    }
    if (name.trim()) payload.name = name.trim()
    if (description.trim()) payload.description = description.trim()
    if (course.trim()) payload.course = course.trim()
    if (guideRevisionId.trim()) payload.guideRevisionId = guideRevisionId.trim()
    if (documents.length > 0) payload.documents = documents
    const deadlineIso = fromLocalDateTimeValue(deadlineAt)
    if (deadlineIso) payload.deadlineAt = deadlineIso

    const rounds: Record<string, unknown> = {}
    const propRound = buildRound(propAnnotators, propAdjudicator, propCoAck)
    const relRound = buildRound(relAnnotators, relAdjudicator, relCoAck)
    if (propRound) rounds.proposition = propRound
    if (relRound) rounds.relation = relRound
    if (Object.keys(rounds).length > 0) payload.rounds = rounds

    const requestActor = actorId
    setBusy(true)
    try {
      const result = await submitCreateTask({
        requestActor,
        payload,
        taskName: name.trim(),
        navigate,
      })
      if (result.kind === 'error') {
        setError(result.error)
      }
    } finally {
      if (requestActor === getActorId()) {
        setBusy(false)
      }
    }
  }

  const nextStep = () => {
    if (step === 1 && !name.trim()) {
      setStepError('请先填写任务名称，便于其他人识别任务。')
      return
    }
    setStepError(null)
    setStep((value) => Math.min(4, value + 1))
  }

  const prevStep = () => {
    setStepError(null)
    setStep((value) => Math.max(1, value - 1))
  }

  const listView = actorScopedView(actorId, listState, { tasks: [] })
  const serverTasks = listView.data.tasks
  const listLoading = listView.loading
  const listError = listView.error
  const listLoaded =
    !!actorId && listView.actorId === actorId && !listLoading && !listError
  const visibleTaskIds = new Set(serverTasks.map((task) => task.taskId))
  const recent = listLoaded ? listRecentTasks(visibleTaskIds) : []

  return (
    <div className="page">
      <PageHeader
        title="任务列表"
        subtitle="打开任务，查看文书、人员分配和工作进度。"
        actions={canCreate ? (
          <button
            type="button"
            className="btn btn-primary"
            disabled={!actorId}
            onClick={() => {
              setCreating((value) => !value)
              setStep(1)
              setStepError(null)
            }}
          >
            {creating ? '收起新建表单' : '新建任务草稿'}
          </button>
        ) : undefined}
      />

      <section className="panel">
        <div className="section-head">
          <h2>我的任务</h2>
          <button
            type="button"
            className="btn btn-ghost"
            disabled={!actorId || listLoading}
            onClick={() => setListReloadToken((value) => value + 1)}
          >
            {listLoading ? '刷新中…' : '刷新'}
          </button>
        </div>
        {!actorId ? (
          <p className="hint">请先登录。</p>
        ) : (
          <>
            <ErrorNotice error={listError} />
            {listLoading && serverTasks.length === 0 && <LoadingLine />}
            {!listLoading && !listError && serverTasks.length === 0 && (
              <EmptyLine label="暂无任务。任务创建或分配后会在这里显示。" />
            )}
            {serverTasks.length > 0 && (
              <div className="table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>任务</th>
                      <th>状态</th>
                      <th>创建者</th>
                      <th>文书 / 工作项</th>
                      <th>发布缺项</th>
                      <th>截止时间</th>
                      <th>操作</th>
                    </tr>
                  </thead>
                  <tbody>
                    {serverTasks.map((task) => (
                      <tr key={task.taskId}>
                        <td>
                          <strong>{task.name || task.taskId}</strong>
                          <div className="muted">
                            <code>{task.taskId}</code>
                            {task.course ? ` · ${task.course}` : ''}
                          </div>
                        </td>
                        <td>
                          <div className="badge-row">
                            <span
                              className={
                                task.taskStatus === 'PUBLISHED'
                                  ? 'badge badge-ok'
                                  : 'badge badge-warn'
                              }
                            >
                              {stateLabel(task.taskStatus)}
                            </span>
                            {task.archived && <span className="badge badge-muted">已归档</span>}
                            {task.configLocked && (
                              <span className="badge badge-muted">配置已锁定</span>
                            )}
                          </div>
                        </td>
                        <td>{task.createdBy || '—'}</td>
                        <td>
                          {task.documentCount ?? 0} / {task.workCount ?? 0}
                        </td>
                        <td title={task.missingForPublish?.join('、')}>
                          {task.taskStatus === 'DRAFT'
                            ? task.missingForPublish && task.missingForPublish.length > 0
                              ? <>{task.missingForPublish.length} 项 <span className="muted">· {task.missingForPublish[0]}</span></>
                              : '已齐备'
                            : '—'}
                        </td>
                        <td><LocalTime value={task.deadlineAt}/></td>
                        <td>
                          <Link
                            to={`/platform/tasks/${encodeURIComponent(task.taskId)}`}
                            className="text-link"
                          >
                            打开任务
                          </Link>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </>
        )}
      </section>

      {canCreate && creating && (
        <section className="panel wizard-panel">
          <div className="section-head">
            <h2>新建任务草稿</h2>
            <span className="muted">第 {step} / 4 步</span>
          </div>
          <ol className="wizard-steps" aria-label="新建任务步骤">
            {['基本信息', '指南与文书', '人员分配', '规则与确认'].map((label, index) => (
              <li key={label} className={step === index + 1 ? 'active' : step > index + 1 ? 'done' : undefined}>
                <span className="wizard-index">{index + 1}</span>
                <span>{label}</span>
              </li>
            ))}
          </ol>
          {stepError && <p className="notice notice-error" role="alert">{stepError}</p>}
          <ErrorNotice error={error} />
          <form className="form-grid" onSubmit={createTask}>
            {step === 1 && (
              <>
                <label className="field">
                  <span>任务名称（必填）</span>
                  <input
                    value={name}
                    onChange={(event) => { setName(event.target.value); setStepError(null) }}
                    placeholder="例如：示例任务"
                    maxLength={100}
                  />
                </label>
                <label className="field">
                  <span>所属课程</span>
                  <input
                    value={course}
                    onChange={(event) => setCourse(event.target.value)}
                    placeholder="可选"
                    maxLength={100}
                  />
                </label>
                <label className="field field-wide">
                  <span>任务说明</span>
                  <textarea
                    value={description}
                    onChange={(event) => setDescription(event.target.value)}
                    rows={3}
                    placeholder="可选：说明任务背景、班级或注意事项"
                    maxLength={1000}
                  />
                </label>
              </>
            )}

            {step === 2 && (
              <>
                <label className="field">
                  <span>指南版本</span>
                  <input
                    value={guideRevisionId}
                    onChange={(event) => setGuideRevisionId(event.target.value)}
                    placeholder="例如 gRev_1，或从已导入指南选择"
                    maxLength={64}
                    list="task-create-guides"
                  />
                  <datalist id="task-create-guides">
                    {reference.guides.map((guide) => (
                      <option key={guide.gRev} value={guide.gRev}>
                        {[guide.title, guide.versionNumber, guide.status].filter(Boolean).join(' · ') || guide.gRev}
                      </option>
                    ))}
                  </datalist>
                </label>
                <label className="field">
                  <span>截止时间（可选，{formatLocalDateTimeLabel()}）</span>
                  <input
                    type="datetime-local"
                    value={deadlineAt}
                    onChange={(event) => setDeadlineAt(event.target.value)}
                  />
                </label>
                <DocumentFields value={documentsText} onChange={setDocumentsText} options={reference.documents} />
              </>
            )}

            {step === 3 && (
              <>
                <fieldset className="fieldset field-wide">
                  <legend>命题轮分配</legend>
                  <div className="form-grid">
                    <label className="field">
                      <span>标注员 ID（逗号分隔，发布需 ≥2 人）</span>
                      <input
                        value={propAnnotators}
                        onChange={(event) => setPropAnnotators(event.target.value)}
                        placeholder="u_ann1, u_ann2"
                      />
                      <small className="hint">示例账号：u_ann1、u_ann2</small>
                    </label>
                    <label className="field">
                      <span>裁定者 ID</span>
                      <input
                        value={propAdjudicator}
                        onChange={(event) => setPropAdjudicator(event.target.value)}
                        placeholder="u_adj"
                      />
                    </label>
                    <label className="checkbox">
                      <input
                        type="checkbox"
                        checked={propCoAck}
                        onChange={(event) => setPropCoAck(event.target.checked)}
                      />
                      <span>确认同轮标注员与裁定者可兼任</span>
                    </label>
                  </div>
                </fieldset>

                <fieldset className="fieldset field-wide">
                  <legend>关系轮分配（发布时可暂缺，冻结前补齐）</legend>
                  <div className="form-grid">
                    <label className="field">
                      <span>标注员 ID（逗号分隔）</span>
                      <input
                        value={relAnnotators}
                        onChange={(event) => setRelAnnotators(event.target.value)}
                        placeholder="u_rel1, u_rel2"
                      />
                      <small className="hint">示例账号：u_rel1、u_rel2</small>
                    </label>
                    <label className="field">
                      <span>裁定者 ID</span>
                      <input
                        value={relAdjudicator}
                        onChange={(event) => setRelAdjudicator(event.target.value)}
                        placeholder="u_rel_adj"
                      />
                    </label>
                    <label className="checkbox">
                      <input
                        type="checkbox"
                        checked={relCoAck}
                        onChange={(event) => setRelCoAck(event.target.checked)}
                      />
                      <span>确认同轮标注员与裁定者可兼任</span>
                    </label>
                  </div>
                </fieldset>
              </>
            )}

            {step === 4 && (
              <>
                <label className="field">
                  <span>差异阈值（0.05~0.30）</span>
                  <input
                    required value={diffThreshold}
                    onChange={(event) => setDiffThreshold(event.target.value)}
                    inputMode="decimal"
                  />
                </label>
                <label className="field">
                  <span>切点容差（0~10 字符）</span>
                  <input
                    required value={cutToleranceChars}
                    onChange={(event) => setCutToleranceChars(event.target.value)}
                    inputMode="numeric"
                  />
                </label>
                <label className="field">
                  <span>推进方式</span>
                  <select
                    value={advanceMode}
                    onChange={(event) => setAdvanceMode(event.target.value as 'MANUAL' | 'AUTO')}
                  >
                    <option value="MANUAL">人工确认推进</option>
                    <option value="AUTO">自动推进</option>
                  </select>
                </label>
                <div className="field field-wide review-summary">
                  <span>配置核对</span>
                  <dl className="meta-grid">
                    <div><dt>任务名称</dt><dd>{name.trim() || '未填写'}</dd></div>
                    <div><dt>所属课程</dt><dd>{course.trim() || '未填写'}</dd></div>
                    <div><dt>指南版本</dt><dd>{guideRevisionId.trim() || '未绑定'}</dd></div>
                    <div><dt>截止时间</dt><dd>{deadlineAt ? new Date(deadlineAt).toLocaleString() : '未设置'}</dd></div>
                    <div><dt>命题轮</dt><dd>标注员 {propAnnotators.trim() || '待分配'} · 裁定者 {propAdjudicator.trim() || '待分配'}</dd></div>
                    <div><dt>关系轮</dt><dd>标注员 {relAnnotators.trim() || '待分配'} · 裁定者 {relAdjudicator.trim() || '待分配'}</dd></div>
                  </dl>
                  <p className="hint">创建后可在任务详情页继续补全草稿配置，齐备后再发布。</p>
                </div>
              </>
            )}

            <div className="form-actions field-wide wizard-actions">
              {step > 1 && (
                <button type="button" className="btn btn-secondary" onClick={prevStep}>
                  上一步
                </button>
              )}
              {step < 4 && (
                <button type="button" className="btn btn-primary" onClick={nextStep}>
                  下一步
                </button>
              )}
              {step === 4 && (
                <button type="submit" className="btn btn-primary" disabled={busy}>
                  {busy ? '提交中…' : '创建草稿并打开'}
                </button>
              )}
              <span className="hint">可先保存草稿，发布前再补齐信息。</span>
            </div>
          </form>
        </section>
      )}

      <section className="panel">
        <details className="utility-details">
          <summary>
            <h2>按任务 ID 打开 / 最近打开</h2>
          </summary>
          <h3 className="sub-heading">按任务 ID 打开</h3>
          <form className="inline-form" onSubmit={openTask}>
            <input
              required value={lookupId}
              onChange={(event) => setLookupId(event.target.value)}
              placeholder="任务 ID，例如 t_1"
              aria-label="任务 ID"
            />
            <button type="submit" className="btn btn-primary">
              打开
            </button>
          </form>
          <p className="hint">
            知道任务编号时，可以直接打开有权查看的任务。
          </p>

          <h3 className="sub-heading">最近打开（本机记录）</h3>
          {!actorId ? (
            <p className="muted">设置操作人后仅显示该操作人经服务端授权可见的最近记录。</p>
          ) : !listLoaded ? (
            <p className="muted">任务列表加载完成后显示当前操作人可见的最近记录。</p>
          ) : recent.length === 0 ? (
            <p className="muted">暂无记录：打开当前操作人可见的任务后会出现在这里。</p>
          ) : (
            <ul className="recent-list">
              {recent.map((item) => (
                <li key={item.taskId}>
                  <Link to={`/platform/tasks/${encodeURIComponent(item.taskId)}`}>
                    <strong>{item.name}</strong>
                    <code>{item.taskId}</code>
                  </Link>
                </li>
              ))}
            </ul>
          )}
        </details>
      </section>
    </div>
  )
}
