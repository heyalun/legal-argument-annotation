import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { PageHeader } from '../ui'

type FlowStatus = 'ready' | 'partial' | 'pending'

const FLOW_STATUS: Record<FlowStatus, { label: string; className: string }> = {
  ready: { label: '已接入真实页面', className: 'badge badge-ok' },
  partial: { label: '部分接入', className: 'badge badge-warn' },
  pending: { label: '域页面待实现', className: 'badge badge-muted' },
}

const FLOW_STEPS: {
  step: string
  title: string
  owner: string
  to: string
  description: string
  status: FlowStatus
}[] = [
  {
    step: '01',
    title: '任务配置与发布',
    owner: '平台（甲）',
    to: '/platform/tasks',
    description: '创建任务草稿、绑定指南版本与文书、分配两轮人员并发布任务。',
    status: 'ready',
  },
  {
    step: '02',
    title: '输入准备与切分',
    owner: '输入域（乙）',
    to: '/platform/input',
    description: '指南/文书导入与切分对齐页面已接入路由；输入域 HTTP 导入与切分路由待乙接入。',
    status: 'partial',
  },
  {
    step: '03',
    title: '命题标注与冻结',
    owner: '命题域（丙）',
    to: '/platform/tasks',
    description: '工作项内命题标注员开通、编辑并提交个人草稿，裁定者保存统一裁定草稿与理由；冻结后命题集只读。',
    status: 'ready',
  },
  {
    step: '04',
    title: '命题比对报告',
    owner: '命题域（丙）/ 平台（甲）',
    to: '/platform/tasks',
    description: '基于工作项读取两两差异报告并保存不可变比对报告（比对裁定页面已接入）。',
    status: 'ready',
  },
  {
    step: '05',
    title: '关系标注与定稿',
    owner: '关系域（丁）',
    to: '/platform/tasks',
    description: '关系标注员编辑提交页已接入（本人草稿、预览核查、提交）；关系裁定员页面已接入（比对报告、逐条认定、疑难承接与交接，定稿与回退命令见工作项流程命令）。',
    status: 'partial',
  },
  {
    step: '06',
    title: '图示与导出',
    owner: '关系域（丁）',
    to: '/platform/tasks',
    description: '导出作业、分卷下载与正式图示页面已接入（正式图仅关系轮定稿后可读）。',
    status: 'ready',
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
    description: '按操作人、对象、动作、分类检索只追加审计事件（需 AUDIT_READ）。',
  },
  {
    title: '账号管理',
    to: '/platform/accounts',
    description: '管理员创建与维护账号、整份维护角色与系统权限、停用账号与重置密码（需 ACCOUNT_MANAGE）。',
  },
  {
    title: '整场备份与恢复',
    to: '/platform/backup',
    description: '下载整场运行态备份、查看当前状态摘要，并在显式确认后从备份恢复（需 BACKUP_RESTORE）。',
  },
  {
    title: '教学支持',
    to: '/teaching',
    description: '教师端发布练习/标准、学生端练习与反馈。',
  },
]

export function DashboardPage() {
  const actorId = useActorId()

  return (
    <div className="page">
      <PageHeader
        title="平台总览"
        subtitle="法律论证标注全流程平台端骨架：先按路由进入各阶段，具体标注交互由对应域 owner 填充。"
      />

      {!actorId && (
        <div className="notice notice-warn">
          <strong>尚未设置操作人</strong>
          <p>
            在右上角填写已在后端主体目录注册的主体 ID 并点击“应用”，请求会携带{' '}
            <code>X-Actor-Id</code>。未设置时所有需要认证的接口都会返回 401。
          </p>
        </div>
      )}

      <section className="section">
        <div className="section-head">
          <h2>主流程路由</h2>
          <span className="muted">从任务进入工作项后，左侧会显示工作项子页面</span>
        </div>
        <div className="flow-grid">
          {FLOW_STEPS.map((item) => (
            <article key={item.step} className="flow-card">
              <div className="flow-card-top">
                <span className="step-index">{item.step}</span>
                <span className={FLOW_STATUS[item.status].className}>
                  {FLOW_STATUS[item.status].label}
                </span>
              </div>
              <h3>{item.title}</h3>
              <p className="owner-line">{item.owner}</p>
              <p>{item.description}</p>
              <Link to={item.to} className="text-link">
                进入该阶段 →
              </Link>
            </article>
          ))}
        </div>
      </section>

      <section className="section">
        <div className="section-head">
          <h2>平台支撑入口</h2>
        </div>
        <div className="entry-grid">
          {PLATFORM_ENTRIES.map((entry) => (
            <Link key={entry.to} to={entry.to} className="entry-card">
              <h3>{entry.title}</h3>
              <p>{entry.description}</p>
            </Link>
          ))}
        </div>
      </section>

      <section className="section">
        <div className="section-head">
          <h2>骨架约定</h2>
        </div>
        <div className="panel prose">
          <ul>
            <li>
              前端路由采用哈希路径（如 <code>#/platform/tasks</code>），单制品静态托管无需额外回退配置。
            </li>
            <li>
              平台共享骨架位于 <code>frontend/src/features/platform/</code>；各域页面放在{' '}
              <code>frontend/src/features/&lt;域&gt;/</code>，只改自己的目录。
            </li>
            <li>
              所有写请求自动携带 <code>Idempotency-Key</code>；任务发布/归档等带版本门禁的命令同时携带{' '}
              <code>If-Match</code>。
            </li>
            <li>
              任务列表由服务端 <code>GET /api/v1/annotation/tasks</code> 返回当前操作人可见任务（v1.20）；页面另保留按任务 ID
              开放入口与本机最近记录（按操作人隔离，仅展示当前操作人经服务端授权可见的任务）。
            </li>
          </ul>
        </div>
      </section>
    </div>
  )
}
