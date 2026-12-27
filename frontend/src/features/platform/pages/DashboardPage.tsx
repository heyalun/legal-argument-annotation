import { useEffect, useMemo, useState } from 'react'
import { showEntry, useAccount } from '../access'
import { useActorId } from '../../../api/useActor'
import { apiRequest } from '../../../api/client'
import { Link } from '../../../router'
import { ErrorNotice, LoadingLine, PageHeader } from '../ui'
import { collectPendingWork, type PendingTaskSource } from '../workNext'

const FLOW_STEPS: {
  step: string
  title: string
  to: string
  description: string
}[] = [
  {
    step: '01',
    title: '任务配置与发布',
    to: '/platform/tasks',
    description: '创建任务草稿、绑定指南版本与文书、分配两轮人员并发布任务。',
  },
  {
    step: '02',
    title: '输入准备与切分',
    to: '/platform/input',
    description: '导入指南与裁判文书，确认裁判理由范围，完成切割对齐与校验。',
  },
  {
    step: '03',
    title: '命题标注与冻结',
    to: '/platform/tasks',
    description: '标注员提交命题草稿，裁定者统一裁定并冻结命题；冻结后不可修改。',
  },
  {
    step: '04',
    title: '命题比对报告',
    to: '/platform/tasks',
    description: '查看两两差异报告，并保存正式比对报告。',
  },
  {
    step: '05',
    title: '关系标注与定稿',
    to: '/platform/tasks',
    description: '标注员编辑并提交关系草稿；裁定者逐条认定差异并完成定稿。',
  },
  {
    step: '06',
    title: '图示与导出',
    to: '/platform/tasks',
    description: '关系定稿后查看正式图示，并按需导出文件。',
  },
]

const PLATFORM_ENTRIES = [
  {
    title: '任务工作区',
    to: '/platform/tasks',
    description: '打开已有任务、新建任务草稿，并进入任务下的工作项。',
  },
  {
    title: '站内通知',
    to: '/platform/notifications',
    description: '按类型查看任务分配、阶段推进与截止提醒通知。',
  },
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
  {
    title: '教学支持',
    to: '/teaching',
    description: '教师端发布练习/标准、学生端练习与反馈。',
  },
]

type TaskSummary = PendingTaskSource & { description?: string; documentCount?: number; workCount?: number }

export function DashboardPage() {
  const actorId = useActorId()
  const me = useAccount()
  const tasks = showEntry(me, '/platform/tasks')
  const entries = PLATFORM_ENTRIES.filter(entry => showEntry(me, entry.to))
  const [sources, setSources] = useState<PendingTaskSource[]>([])
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<unknown>(null)

  useEffect(() => {
    if (!actorId || !tasks) {
      setSources([])
      setLoading(false)
      setError(null)
      return
    }
    let active = true
    setLoading(true)
    setError(null)
    apiRequest<{ tasks?: TaskSummary[] }>('annotation/tasks')
      .then(async (list) => {
        const summaries = list.tasks ?? []
        const settled = await Promise.allSettled(
          summaries.map((task) =>
            apiRequest<PendingTaskSource>(`annotation/tasks/${encodeURIComponent(task.taskId)}`)
              .then((detail) => ({ ...task, ...detail, documents: detail.documents ?? task.documents }))
              .catch(() => task),
          ),
        )
        return settled.map((item, index) =>
          item.status === 'fulfilled' ? item.value : summaries[index],
        )
      })
      .then((merged) => {
        if (active) {
          setSources(merged)
          setLoading(false)
        }
      })
      .catch((err: unknown) => {
        if (active) {
          setSources([])
          setLoading(false)
          setError(err)
        }
      })
    return () => {
      active = false
    }
  }, [actorId, tasks])

  const pending = useMemo(
    () => collectPendingWork(me, actorId, sources),
    [me, actorId, sources],
  )

  return (
    <div className="page">
      <PageHeader title="平台总览" subtitle={tasks ? "选择任务，进入工作项继续标注。" : "选择当前账号可用的功能。"} />

      {!actorId && (
        <div className="notice notice-warn">
          <strong>登录状态已失效</strong>
          <p>请重新登录后继续操作。</p>
        </div>
      )}

      {tasks && (
        <section className="section">
          <div className="section-head">
            <h2>待我处理</h2>
            <span className="muted">
              {loading ? '正在汇总…' : pending.length > 0 ? `${pending.length} 项需要你处理` : '暂无待办'}
            </span>
          </div>
          {loading && sources.length === 0 && <LoadingLine />}
          {!loading && !!error && <ErrorNotice error={error} />}
          {!loading && !error && pending.length === 0 && (
            <div className="panel empty-next-step">
              <p className="muted">当前没有分配到你当前阶段的待办事项。</p>
              <Link to="/platform/tasks" className="btn btn-secondary">查看全部任务</Link>
            </div>
          )}
          {pending.length > 0 && (
            <div className="next-step-grid">
              {pending.map((item) => (
                <Link key={item.key} to={item.to} className="next-step-card">
                  <div className="next-step-head">
                    <span className="badge badge-warn">{item.stateLabel}</span>
                    <span className="next-step-task">{item.taskName}</span>
                  </div>
                  <h3>{item.title}</h3>
                  <p>{item.subtitle}</p>
                  <span className="text-link">{item.actionLabel} →</span>
                </Link>
              ))}
            </div>
          )}
        </section>
      )}

      {tasks && <section className="section">
        <div className="section-head">
          <h2>标注流程</h2>
          <span className="muted">先选任务，再打开对应工作项</span>
        </div>
        <div className="flow-grid">
          {FLOW_STEPS.map((item) => (
            <Link key={item.step} to={showEntry(me, item.to) ? item.to : '/platform/tasks'} className="flow-card">
              <div className="flow-card-top">
                <span className="step-index">{item.step}</span>
              </div>
              <h3>{item.title}</h3>
              <p>{item.description}</p>
            </Link>
          ))}
        </div>
      </section>}

      <section className="section">
        <div className="section-head">
          <h2>常用功能</h2>
        </div>
        <div className="entry-grid">
          {entries.map((entry) => (
            <Link key={entry.to} to={entry.to} className="entry-card">
              <h3>{entry.title}</h3>
              <p>{entry.description}</p>
            </Link>
          ))}
        </div>
      </section>
    </div>
  )
}
