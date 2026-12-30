import { useEffect, useState } from 'react'
import { hasRole, showEntry, useAccount } from '../access'
import { useActorId } from '../../../api/useActor'
import { apiRequest } from '../../../api/client'
import { Link } from '../../../router'
import { ErrorNotice, LoadingLine, PageHeader } from '../ui'
import { collectPendingWork, type PendingTaskSource, type PendingWorkItem } from '../workNext'
import { RoleHome } from './StudentHome'

import { readReceipt, type Receipt } from '../receipt'

const PLATFORM_ENTRIES = [
  {
    title: '审计日志',
    to: '/platform/audit',
    description: '按操作人、对象、动作、分类检索系统操作记录。',
  },
  {
    title: '账号管理',
    to: '/platform/accounts',
    description: '管理员创建与维护账号、调整角色与系统权限、停用账号与重置密码。',
  },
  {
    title: '备份与恢复',
    to: '/platform/backup',
    description: '备份或恢复整套系统数据。',
  },
]

const FLOW_STEPS: [title: string, text: string][] = [
  ['导入发布', '导入指南与裁判文书，配置并发布任务'],
  ['切分对齐', '分别切分，校验并统一切割版'],
  ['命题裁定', '提交命题 → 比对差异 → 裁定并冻结'],
  ['关系定稿', '建立关系并核图 → 提交 → 比对裁定 → 定稿'],
  ['图示导出', '查看正式图示，按权限导出'],
]

type TaskSummary = PendingTaskSource & { description?: string; documentCount?: number; workCount?: number }

export function DashboardPage() {
  const actorId = useActorId()
  return <Inbox key={actorId} />
}

function Inbox() {
  const actorId = useActorId()
  const me = useAccount()
  const tasks = showEntry(me, '/platform/tasks')
  const creator = hasRole(me, 'TASK_CREATOR')
  const entries = PLATFORM_ENTRIES.filter(entry => showEntry(me, entry.to) && !(creator && entry.to === '/platform/audit'))
  const [taskCount, setTaskCount] = useState<number | null>(null)
  const [items, setItems] = useState<(PendingWorkItem & { receipt: Receipt })[]>([])
  const [attempt, retry] = useState(0)
  const [partial, setPartial] = useState(false)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<unknown>(null)

  useEffect(() => {
    if (!actorId || !tasks) {
      setItems([])
      setLoading(false)
      setError(null)
      return
    }
    let active = true
    setItems([])
    setTaskCount(null)
    setPartial(false)
    setLoading(true)
    setError(null)
    apiRequest<{ tasks?: TaskSummary[] }>('annotation/tasks')
      .then(async (list) => {
        const summaries = list.tasks ?? []
        const results = await Promise.allSettled(summaries.map(async task => {
          const detail = await apiRequest<PendingTaskSource>('annotation/tasks/' + encodeURIComponent(task.taskId))
          return { ...task, ...detail, documents: detail.documents ?? task.documents }
        }))
        if (!active) return
        const sources = results.flatMap(result => result.status === 'fulfilled' ? [result.value] : [])
        setTaskCount(summaries.length)
        setPartial(sources.length !== summaries.length)
        const candidates = collectPendingWork(me, actorId, sources)
        const checked = []
        for (let i = 0; i < candidates.length && active; i += 4) {
          checked.push(...await Promise.all(candidates.slice(i, i + 4).map(async item => ({
            ...item,
            receipt: item.workId ? await readReceipt(actorId, item.workId, item.state, apiRequest, item.checkAdvance) : 'pending' as const,
          }))))
        }
        if (active) {
          setItems(checked)
          setLoading(false)
        }
      })
      .catch((err: unknown) => {
        if (active) {
          setItems([])
          setLoading(false)
          setError(err)
        }
      })
    return () => {
      active = false
    }
  }, [actorId, tasks, me, attempt])

  const pending = items.filter(item => item.receipt === 'advance' ||
    (!item.advanceOnly && (item.receipt === 'pending' || item.receipt === 'editing')))
  const waiting = items.filter(item => (!item.advanceOnly && item.receipt === 'submitted') || item.receipt === 'unknown')
  if (!me) {
    return (
      <div className="page inbox">
        <PageHeader title="系统首页" />
        {actorId
          ? <LoadingLine label="正在读取账号信息…" />
          : <div className="notice notice-warn">
              <strong>登录状态已失效</strong>
              <p>请重新登录后继续操作。</p>
            </div>}
      </div>
    )
  }
  const jobLabels = [
    ['TASK_CREATOR', '任务创建'],
    ['PROPOSITION_ANNOTATOR', '命题标注'],
    ['PROPOSITION_ADJUDICATOR', '命题裁定'],
    ['RELATION_ANNOTATOR', '关系标注'],
    ['RELATION_ADJUDICATOR', '关系裁定'],
  ].filter(([role]) => hasRole(me, role)).map(([, label]) => label)
  const stageCounts = new Map<string, number>()
  for (const item of pending) stageCounts.set(item.stateLabel, (stageCounts.get(item.stateLabel) ?? 0) + 1)
  const stages = Array.from(stageCounts, ([label, count]) => label + ' ' + count + ' 项').join(' · ')
  const heading = creator ? '任务管理' : jobLabels.length === 1 ? jobLabels[0] + '待办' : '我的工作项'
  const ready = !loading && !error && !partial && taskCount !== null
  const work = tasks ? {
    creator,
    label: jobLabels.join(' · '),
    count: ready ? pending.length : null,
    status: loading ? '正在汇总…' : error || partial ? '待办未完整加载，请刷新' :
      pending.length ? stages : '暂无待办',
    total: taskCount,
    submitted: ready && !waiting.some(item => item.receipt === 'unknown') ? waiting.filter(item => item.receipt === 'submitted').length : null,
    panel: (
      <section className="panel home-panel role-work">
        <div className="section-head">
          <h2>{heading}</h2>
          <div className={creator ? 'role-links creator-links' : 'role-links'}>
            <button className={creator ? 'creator-refresh' : 'btn btn-secondary btn-sm'}
              aria-label="刷新待办" title="刷新待办" disabled={loading} onClick={() => retry(n => n + 1)}>
              {creator ? (
                <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor"
                  strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                  <path d="M20 10a8 8 0 0 0-14-3L4 9m0-5v5h5M4 14a8 8 0 0 0 14 3l2-2m0 5v-5h-5"/>
                </svg>
              ) : '刷新待办'}
            </button>
            <Link to="/platform/tasks" className="text-link">
              任务列表{creator ? (
                <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor"
                  strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                  <path d="M2 8h12m-5-5 5 5-5 5"/>
                </svg>
              ) : ' →'}
            </Link>
          </div>
        </div>
        <div className="work-scroll" role="region" aria-label={heading} tabIndex={0}>
          {creator && <div className="creator-actions">
            <Link to="/platform/input">
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M4 15v5h16v-5M12 16V3m-5 5 5-5 5 5"/>
              </svg>
              <span><strong>输入准备</strong><small>导入指南与裁判文书</small></span>
            </Link>
            <Link to="/platform/tasks?create=1">
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M14 3H5v18h14V8l-5-5Zm0 0v5h5M9 14h6m-3-3v6"/>
              </svg>
              <span><strong>新建任务草稿</strong><small>选择文书并分配人员</small></span>
            </Link>
          </div>}
          {(partial || waiting.some(item => item.receipt === 'unknown')) &&
            <span className="notice notice-warn" role="status">部分状态暂时无法核实，请刷新待办。</span>}
          {loading && <LoadingLine />}
          {!loading && !!error && <ErrorNotice error={error} />}
          {!loading && !error && !partial && pending.length === 0 && !waiting.length && (
            <p className="home-todo-empty muted">{creator ? '暂无待处理的任务。' :
              '暂无待办，分派给你的工作进入相应阶段后会显示在这里。'}</p>
          )}
          {!loading && pending.length > 0 && (
            <div className="role-jobs">
              {pending.map((item) => (
                <Link key={item.key} to={item.receipt === 'advance' ? '/platform/works/' + encodeURIComponent(item.workId!) : item.to} className="role-job">
                  <div className="home-todo-body">
                    <span className="badge badge-warn">{item.stateLabel}</span>
                    <strong>{item.title}</strong>
                    <small>{item.kind === 'task' ? item.subtitle : item.taskName}</small>
                  </div>
                  <span className="home-mini-btn">{item.receipt === 'advance' ? '全员已提交 · 确认推进' :
                    ['PENDING_ELEMENT_ANNOTATION','PENDING_RELATION_ANNOTATION'].includes(item.state)
                      ? (item.receipt === 'editing' ? '继续标注' : '开始标注') : item.actionLabel} →</span>
                </Link>
              ))}
            </div>
          )}
          {!loading && waiting.length > 0 && <h2>提交回执</h2>}
          {!loading && !error && waiting.map(item => (
            <div key={item.key} className="panel receipt-row">
              <div><strong>{item.title}</strong> · {item.taskName}
                <p className={item.receipt === 'submitted' ? 'next-step-note' : 'lock-warning'}>{item.receipt === 'submitted' ? '本人已提交，等待本轮推进' : '暂时无法核实本人提交状态，请刷新待办。'}</p>
              </div>
              <Link className="text-link" to={item.receipt === 'unknown' ? '/platform/works/' + encodeURIComponent(item.workId!) : item.to}>{item.receipt === 'unknown' ? '查看工作项' : '查看本人草稿'} →</Link>
            </div>
          ))}
        </div>
      </section>
    ),
  } : null
  return (
    <RoleHome actorId={actorId} work={work} entries={entries}
      student={hasRole(me, 'STUDENT')} teacher={hasRole(me, 'TEACHER')}>
      {tasks && <section className="panel home-flow" aria-labelledby="home-flow-title">
        <div className="flow-head">
          <h2 id="home-flow-title">标注流程</h2>
          <span className="flow-hint">从导入到导出 · 共五步</span>
        </div>
        <ol className="flow-steps">
          {FLOW_STEPS.map(([title, text], index) => (
            <li className="flow-step" key={title}>
              <span className="flow-no" aria-hidden="true">{String(index + 1).padStart(2, '0')}</span>
              <strong>{title}</strong>
              <p>{text.replace(/→ /g, '→\u00a0')}</p>
            </li>
          ))}
        </ol>
      </section>}

    </RoleHome>
  )
}
