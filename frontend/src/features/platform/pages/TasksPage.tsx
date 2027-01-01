import { LocalTime } from '../ui'
import { DiscussionButton, useDiscussionCounts } from '../discussion/TaskDiscussion'
import { stateLabel } from '../stages'
import { DocumentFields, parseDocuments } from './DocumentFields'
import { GuidePicker } from './GuidePicker'
import { AdjudicatorPicker, AnnotatorPicker } from './ActorPickers'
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

function buildRound(
  annotatorIds: string[],
  adjudicatorRaw: string,
  coAcknowledged: boolean,
): Record<string, unknown> | null {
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
  const { navigate, location } = useRouter()
  const actorId = useActorId()
  const canCreate = hasRole(useAccount(), 'TASK_CREATOR')
  const [filter, setFilter] = useState('全部')
  const [lookupId, setLookupId] = useState('')
  const reference = useReferenceOptions()
  const creating = location.query.get('create') === '1'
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
  const [propAnnotators, setPropAnnotators] = useState<string[]>([])
  const [propAdjudicator, setPropAdjudicator] = useState('')
  const [relAnnotators, setRelAnnotators] = useState<string[]>([])
  const [relAdjudicator, setRelAdjudicator] = useState('')
  const [propCoAck, setPropCoAck] = useState(false)
  const [relCoAck, setRelCoAck] = useState(false)

  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)

  useEffect(() => {
    setFilter('全部')
    setLookupId('')
    setName('')
    setDescription('')
    setCourse('')
    setGuideRevisionId('')
    setDocumentsText('')
    setDiffThreshold('0.10')
    setCutToleranceChars('2')
    setAdvanceMode('MANUAL')
    setDeadlineAt('')
    setPropAnnotators([])
    setPropAdjudicator('')
    setRelAnnotators([])
    setRelAdjudicator('')
    setPropCoAck(false)
    setRelCoAck(false)
    setBusy(false)
    setError(null)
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
    if (!id || !actorId) return
    if (!exactId && matches.length > 0) {
      if (matches.length === 1) navigate('/platform/tasks/' + encodeURIComponent(matches[0].taskId))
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
    setError(null)
    setStepError(null)
    setStep((value) => Math.max(1, value - 1))
  }

  const listView = actorScopedView(actorId, listState, { tasks: [] })
  const serverTasks = listView.data.tasks
  const listLoading = listView.loading
  const listError = listView.error
  const listLoaded =
    !!actorId && listView.actorId === actorId && !listLoading && !listError
  const discussions = useDiscussionCounts(actorId, listLoaded && !!serverTasks.length, listReloadToken)
  const visibleTaskIds = new Set(serverTasks.map((task) => task.taskId))
  const recent = listLoaded ? listRecentTasks(visibleTaskIds) : []

  const byId = new Map(serverTasks.map(task => [task.taskId, task]))
  const groups = [
    {label:'全部', items:serverTasks},
    {label:'草稿', items:serverTasks.filter(t => !t.archived && t.taskStatus === 'DRAFT')},
    {label:'已发布', items:serverTasks.filter(t => !t.archived && t.taskStatus === 'PUBLISHED')},
    {label:'已归档', items:serverTasks.filter(t => t.archived)},
    {label:'最近打开', items:recent.flatMap(r => byId.get(r.taskId) ?? [])},
  ]
  const keyword = lookupId.trim().toLowerCase()
  const matches = (groups.find(group => group.label === filter)?.items ?? []).filter(task =>
    [task.name,task.taskId,task.course,task.createdBy].some(value => value?.toLowerCase().includes(keyword)))
  const exactId = byId.has(lookupId.trim())

  return (
    <div className="page task-browser">
      <PageHeader
        title="任务列表"
        subtitle="按状态查找任务，查看文书、分工与进度。"
        actions={canCreate ? (
          <>
          {!creating && <Link className="btn btn-secondary" to="/platform/input">输入准备</Link>}
          <button
            type="button"
            className="btn btn-primary"
            disabled={!actorId}
            onClick={() => {
              navigate(creating ? '/platform/tasks' : '/platform/tasks?create=1', { replace: true })
              setError(null)
              setStep(1)
              setStepError(null)
            }}
          >
            {!creating && <span aria-hidden="true">＋ </span>}{creating ? '收起新建表单' : '新建任务草稿'}
          </button>
          </>
        ) : undefined}
      />

      {canCreate && creating && (
        <section className="panel wizard-panel" aria-label="配置新任务">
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
                <GuidePicker
                  id="task-create-guide"
                  value={guideRevisionId}
                  onChange={setGuideRevisionId}
                  guides={reference.guides}
                />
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
                  <AnnotatorPicker
                    id="task-create-prop-annotators"
                    actors={reference.actors}
                    role="PROPOSITION_ANNOTATOR"
                    value={propAnnotators}
                    onChange={setPropAnnotators}
                    hint="发布任务需至少 2 名命题标注员。"
                    wide
                  />
                  <AdjudicatorPicker
                    id="task-create-prop-adjudicator"
                    actors={reference.actors}
                    role="PROPOSITION_ADJUDICATOR"
                    value={propAdjudicator}
                    onChange={setPropAdjudicator}
                    hint="发布任务需恰好 1 名命题裁定者。"
                    wide
                  />
                  <label className="checkbox">
                    <input
                      type="checkbox"
                      checked={propCoAck}
                      onChange={(event) => setPropCoAck(event.target.checked)}
                    />
                    <span>确认同轮标注员与裁定者可兼任</span>
                  </label>
                </fieldset>

                <fieldset className="fieldset field-wide">
                  <legend>关系轮分配（发布时可暂缺，冻结前补齐）</legend>
                  <AnnotatorPicker
                    id="task-create-rel-annotators"
                    actors={reference.actors}
                    role="RELATION_ANNOTATOR"
                    value={relAnnotators}
                    onChange={setRelAnnotators}
                    hint="可暂时不选；发布后须在冻结前补齐同轮标注员与裁定者。"
                    wide
                  />
                  <AdjudicatorPicker
                    id="task-create-rel-adjudicator"
                    actors={reference.actors}
                    role="RELATION_ADJUDICATOR"
                    value={relAdjudicator}
                    onChange={setRelAdjudicator}
                    wide
                  />
                  <label className="checkbox">
                    <input
                      type="checkbox"
                      checked={relCoAck}
                      onChange={(event) => setRelCoAck(event.target.checked)}
                    />
                    <span>确认同轮标注员与裁定者可兼任</span>
                  </label>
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
                    <div><dt>命题轮</dt><dd>标注员 {propAnnotators.join('、') || '待分配'} · 裁定者 {propAdjudicator.trim() || '待分配'}</dd></div>
                    <div><dt>关系轮</dt><dd>标注员 {relAnnotators.join('、') || '待分配'} · 裁定者 {relAdjudicator.trim() || '待分配'}</dd></div>
                  </dl>
                  <div className="notice field-wide">
                    <strong>{name.trim()}</strong> · {advanceMode === 'MANUAL' ? '全员提交后由裁定者手动推进' : '全员提交后自动推进'}
                  </div>
                  <p className="hint">创建后可在任务详情页继续补全草稿配置，齐备后再发布。</p>
                </div>
              </>
            )}

            <div className="form-actions field-wide wizard-actions">
              {step > 1 && (
                <button type="button" className="btn btn-secondary" onClick={prevStep} data-back>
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
            <ErrorNotice inline error={stepError || error} />
          </form>
        </section>
      )}

      <section className="panel task-catalog" aria-label="我的任务">
        <div className="catalog-bar">
          <div className="catalog-filters" role="group" aria-label="筛选任务">
            {groups.map(({label,items}) => (
              <button key={label} type="button" aria-pressed={filter === label}
                onClick={() => setFilter(label)}>
                {label}<span>{listLoaded ? items.length : '–'}</span>
              </button>
            ))}
          </div>
          <form className="catalog-search" role="search" onSubmit={openTask}>
            <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="10" cy="10" r="7"/><path d="m15 15 6 6"/></svg>
            <input type="search" value={lookupId} onChange={e => setLookupId(e.target.value)}
              placeholder="搜索任务名称、编号或创建者" aria-label="查找任务或按任务 ID 打开"/>
            {keyword && actorId && (exactId || !matches.length) && <button type="submit">按 ID 打开</button>}
          </form>
          <button type="button" className="catalog-refresh" disabled={!actorId || listLoading}
            title="刷新任务列表" aria-label="刷新任务列表" onClick={() => setListReloadToken(v => v+1)}>
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M20 10a8 8 0 0 0-14-3L4 9m0-5v5h5M4 14a8 8 0 0 0 14 3l2-2m0 5v-5h-5"/></svg>
          </button>
        </div>
        {!actorId ? <p className="notice action-required">请先登录。</p> : <>
          <ErrorNotice inline error={listError}/>
          {listLoading && <LoadingLine/>}
          {listLoaded && !matches.length && <div className="catalog-empty" role="status">
            <EmptyLine label={!serverTasks.length ? '暂无任务。任务创建或分配后会在这里显示。' :
              keyword ? '当前范围内没有匹配任务。' : filter === '最近打开' ? '本机暂无最近打开的任务。' : '这个分类下暂无任务。'}/>
            {(keyword || filter !== '全部') && <button type="button" onClick={() => {setLookupId('');setFilter('全部')}}>查看全部任务</button>}
          </div>}
          {!!matches.length && <div className="catalog-body">
            <table aria-label="任务列表">
              <thead><tr><th>任务名称</th><th>状态</th><th>文书 / 工作项</th><th>发布准备</th><th>截止时间</th><th>操作</th></tr></thead>
              <tbody>{matches.map(task => {
                const to = '/platform/tasks/' + encodeURIComponent(task.taskId)
                const missing = task.missingForPublish ?? []
                return <tr key={task.taskId}>
                  <td className="catalog-title">
                    <div className="td-title-line">
                      <Link to={to}>{task.name || task.taskId}</Link>
                      {(task.taskStatus === 'PUBLISHED' || canCreate && task.createdBy === actorId) &&
                        <DiscussionButton variant="compact" taskId={task.taskId}
                          count={discussions.counts[task.taskId]} onChange={discussions.refresh}/>}
                    </div>
                    <small>{task.taskId}{task.course && ' · '+task.course}{task.createdBy && ' · 创建者 '+task.createdBy}</small>
                  </td>
                  <td className="catalog-status">
                    <span className={'badge '+(task.archived ? 'badge-archived' : task.taskStatus === 'PUBLISHED' ? 'badge-ok' : 'badge-warn')}>
                      {task.archived ? '已归档' : stateLabel(task.taskStatus)}
                    </span>
                    {task.archived && <small>{stateLabel(task.taskStatus)}</small>}
                  </td>
                  <td data-caption="文书 / 工作项">{task.documentCount ?? 0} / {task.workCount ?? 0}</td>
                  <td data-caption="发布准备">
                    {task.taskStatus === 'DRAFT' ? missing.length ? (
                      <details>
                        <summary>待补齐 {missing.length} 项</summary>
                        <ul>{missing.map((reason,i) => <li key={i}>{reason.replace(/（guideRevisionId 为空）/g,'') || reason}</li>)}</ul>
                      </details>
                    ) : '已齐备' : task.configLocked ? <span className="badge badge-locked">配置已锁定</span> : '—'}
                    {task.configLocked && task.taskStatus === 'DRAFT' && <span className="badge badge-locked">配置已锁定</span>}
                  </td>
                  <td data-caption="截止时间">{task.deadlineAt ? <LocalTime value={task.deadlineAt}/> : '未设置'}</td>
                  <td><Link className="catalog-open" to={to}>打开任务 <span aria-hidden="true">→</span></Link></td>
                </tr>
              })}</tbody>
            </table>
          </div>}
        </>}
      </section>
    </div>
  )
}
