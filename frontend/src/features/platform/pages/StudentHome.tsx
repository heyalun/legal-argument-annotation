import { type ReactNode, useEffect, useState } from 'react'
import { apiRequest } from '../../../api/client'
import { Link } from '../../../router'
import { NOTIFICATION_READ_EVENT, readNotificationIds } from '../notificationRead'
import { notificationKindLabel } from '../labels'
import { toLocalDateTimeValue } from '../time'
import { ErrorNotice } from '../ui'

type NotificationItem = {
  notificationId: string
  kind?: string
  message?: string
  createdAt?: string
}

type StudentClass = {
  groupId?: string
  name?: string
  roleInClass?: string
}

type ReleaseQuestion = {
  questionId: string
  title?: string
}

type StudentRelease = {
  releaseId: string
  standardPublic?: boolean
  classId: string
  title?: string
  deadlineAt?: string | null
  questions?: ReleaseQuestion[]
}

type PracticeAttempt = {
  attemptId: string
  draft?: boolean
  locked?: boolean
  submittedAt?: string | null
}

type PracticeAssignment = {
  assignmentId?: string | null
  active?: boolean
  submitted?: boolean
  latestSubmittedAt?: string | null
  attempts?: PracticeAttempt[]
}

type AssignmentMe = { claimed?: boolean; assignment?: PracticeAssignment | null }

type ReportDimension = { dimension?: string; score?: number | null }

type ReportEntry = {
  current?: boolean
  overview?: {
    overallRate?: number | null
    generatedAt?: string
    dimensions?: ReportDimension[]
  }
}

type ReportHistory = { reports?: ReportEntry[]; status?: string }

type PracticeState = {
  release: StudentRelease
  assignment: PracticeAssignment | null
}

type StudentFeedback = {
  releaseTitle: string
  elementRate: number | null
  relationRate: number | null
  overallRate: number | null
  at: string | null
  pending: boolean
}

const percentFormat = new Intl.NumberFormat('zh-CN', { style: 'percent', maximumFractionDigits: 0 })

function rateLabel(rate: number | null): string {
  return rate === null ? '—' : percentFormat.format(rate)
}

function timeValue(value?: string | null): number {
  if (!value) return 0
  const time = new Date(value).getTime()
  return Number.isNaN(time) ? 0 : time
}

function deadlineValue(value?: string | null): number {
  const time = timeValue(value)
  return time || Number.POSITIVE_INFINITY
}

function formatDeadline(value?: string | null): string {
  return value ? toLocalDateTimeValue(value).replace('T', ' ') : ''
}

function relativeDayLabel(value?: string | null): string {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const now = new Date()
  const startToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const startDate = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  const days = Math.round((startToday - startDate) / 86400000)
  if (days <= 0) return '今天'
  if (days === 1) return '昨天'
  return `${date.getMonth() + 1} 月 ${date.getDate()} 日`
}

function relativeTimeLabel(value?: string | null): string {
  if (!value) return ''
  const time = new Date(value).getTime()
  if (Number.isNaN(time)) return value
  const diff = Date.now() - time
  if (diff < 60000) return '刚刚'
  const minutes = Math.floor(diff / 60000)
  if (minutes < 60) return `${minutes} 分钟前`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours} 小时前`
  return relativeDayLabel(value)
}

function greeting(now: Date): string {
  const hour = now.getHours()
  if (hour < 5 || hour >= 23) return '夜深了'
  if (hour < 12) return '上午好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
}

function isSubmitted(assignment: PracticeAssignment | null): boolean {
  if (!assignment) return false
  if (assignment.submitted === true) return true
  return (assignment.attempts ?? []).some((item) => Boolean(item.submittedAt) || item.locked === true)
}

function mean(values: number[]): number | null {
  return values.length ? values.reduce((sum, value) => sum + value, 0) / values.length : null
}

function practiceMeta(state: PracticeState): string {
  const { release, assignment } = state
  const parts = [formatDeadline(release.deadlineAt) ? `截止 ${formatDeadline(release.deadlineAt)}` : '未设置截止时间']
  if ((assignment?.attempts ?? []).some((item) => item.draft === true && item.locked !== true)) {
    parts.push('草稿可继续作答')
  }
  const count = release.questions?.length ?? 0
  if (count > 0) parts.push(`共 ${count} 道练习`)
  return parts.join(' · ')
}

async function loadLatestFeedback(states: PracticeState[]): Promise<StudentFeedback | null> {
  const submitted = states
    .filter((state) => isSubmitted(state.assignment))
    .sort((a, b) => timeValue(b.assignment?.latestSubmittedAt) - timeValue(a.assignment?.latestSubmittedAt))
  const latest = submitted[0]
  if (!latest?.assignment) return null
  const title = latest.release.title || '课堂练习'
  const attempts = (latest.assignment.attempts ?? [])
    .filter((item) => Boolean(item.submittedAt) || item.locked === true)
    .sort((a, b) => timeValue(b.submittedAt) - timeValue(a.submittedAt))
  const attempt = attempts[0]
  if (!attempt) {
    return {
      releaseTitle: title,
      elementRate: null,
      relationRate: null,
      overallRate: null,
      at: latest.assignment.latestSubmittedAt ?? null,
      pending: true,
    }
  }
  const questions = latest.release.questions ?? []
  const results = await Promise.allSettled(
    questions.map((question) =>
      apiRequest<ReportHistory>(
        `teaching/attempts/${encodeURIComponent(attempt.attemptId)}/answers/${encodeURIComponent(
          question.questionId,
        )}/comparison-reports`,
      ),
    ),
  )
  const elements: number[] = []
  const relations: number[] = []
  const overalls: number[] = []
  let latestAt: string | null = null
  let reportCount = 0
  for (const result of results) {
    if (result.status !== 'fulfilled') continue
    const list = result.value.reports ?? []
    const report = list.find((item) => item.current) ?? list[0]
    if (!report?.overview) continue
    reportCount += 1
    const generatedAt = report.overview.generatedAt
    if (generatedAt && timeValue(generatedAt) > timeValue(latestAt)) latestAt = generatedAt
    for (const dimension of report.overview.dimensions ?? []) {
      if (typeof dimension.score !== 'number') continue
      if (dimension.dimension === 'element') elements.push(dimension.score)
      else if (dimension.dimension === 'relation') relations.push(dimension.score)
    }
    if (typeof report.overview.overallRate === 'number') overalls.push(report.overview.overallRate)
  }
  return {
    releaseTitle: title,
    elementRate: mean(elements),
    relationRate: mean(relations),
    overallRate: mean(overalls),
    at: latestAt ?? latest.assignment.latestSubmittedAt ?? attempt.submittedAt ?? null,
    pending: reportCount === 0,
  }
}

function StatArt({ kind }: { kind: 'bell' | 'book' | 'scales' }) {
  return <span aria-hidden="true" className={'gem ' + kind} />
}

type Metric = [label: string, value: number | string | null, unit: string, note: string, to: string]
type HomeProps = {
  actorId: string
  student: boolean
  teacher: boolean
  entries: { title: string; to: string; description: string }[]
  work: {creator: boolean; label: string; count: number | null; status: string; total: number | null; submitted: number | null; panel: ReactNode} | null
  children: ReactNode
}

function Welcome({ actorId, summary }: { actorId: string; summary: string }) {
  const [now, setNow] = useState(() => new Date())
  useEffect(() => {
    const update = () => setNow(new Date())
    const timer = window.setInterval(update, 60000)
    window.addEventListener('focus', update)
    return () => {
      window.clearInterval(timer)
      window.removeEventListener('focus', update)
    }
  }, [])
  return (
    <section className="home-hero" aria-label="系统首页">
      <div>
        <p className="glass-date">{now.toLocaleDateString('zh-CN', {dateStyle:'full'})}</p>
        <h1>{greeting(now)}，{actorId}</h1>
        <p className="home-hero-sub">{summary}</p>
      </div>
    </section>
  )
}

export function RoleHome({ actorId, student, teacher, work, entries, children }: HomeProps) {
  const [courses, setCourses] = useState<{classes: StudentClass[]; releases: StudentRelease[]} | null>(null)
  const [accounts, setAccounts] = useState<{total:number; active:number | null} | null>(null)
  const [accountError, setAccountError] = useState(false)
  const manageAccounts = entries.some(item => item.to === '/platform/accounts') && !work && !teacher && !student
  const [tick, setTick] = useState(0)
  const [notifications, setNotifications] = useState<NotificationItem[] | null>(null)
  const [notificationsFailed, setNotificationsFailed] = useState(false)
  const [practices, setPractices] = useState<PracticeState[] | null>(null)
  const [feedback, setFeedback] = useState<StudentFeedback | null>(null)
  const [partial, setPartial] = useState(false)
  const [error, setError] = useState<unknown>(null)

  useEffect(() => {
    const bump = () => setTick((value) => value + 1)
    window.addEventListener('focus', bump)
    window.addEventListener(NOTIFICATION_READ_EVENT, bump)
    return () => {
      window.removeEventListener('focus', bump)
      window.removeEventListener(NOTIFICATION_READ_EVENT, bump)
    }
  }, [])

  useEffect(() => {
    if (!actorId) {
      setNotifications([])
      setNotificationsFailed(false)
      return
    }
    let active = true
    let sequence = 0
    const current = ++sequence
    apiRequest<{ notifications?: NotificationItem[] }>('annotation/notifications')
      .then((data) => {
        if (active && sequence === current) {
          setNotifications(data.notifications ?? [])
          setNotificationsFailed(false)
        }
      })
      .catch(() => {
        if (active && sequence === current) setNotificationsFailed(true)
      })
    return () => {
      active = false
    }
  }, [actorId, tick])

  useEffect(() => {
    if (!manageAccounts) return
    let active = true
    apiRequest<{accounts?: {active: boolean}[]; total?: number}>('annotation/system/accounts')
      .then(data => {
        if (!active) return
        const rows = data.accounts ?? []
        const total = data.total ?? rows.length
        setAccounts({total, active: rows.length === total ? rows.filter(row => row.active).length : null})
        setAccountError(false)
      })
      .catch(() => { if (active) { setAccounts(null); setAccountError(true) } })
    return () => { active = false }
  }, [actorId, manageAccounts, tick])

  useEffect(() => {
    if (!actorId || (!student && !teacher)) {
      setPractices([])
      setFeedback(null)
      setPartial(false)
      setError(null)
      return
    }
    let active = true
    const load = async () => {
      try {
        const [classRes, releaseRes] = await Promise.all([
          apiRequest<{ classes?: StudentClass[] }>('teaching/classes'),
          apiRequest<{ releases?: StudentRelease[] }>('teaching/releases'),
        ])
        if (!active) return
        if (teacher) {
          const classes = (classRes.classes ?? []).filter(c => c.roleInClass === 'TEACHER' && c.groupId)
          const ids = new Set(classes.map(c => c.groupId))
          setCourses({classes, releases: (releaseRes.releases ?? []).filter(r => ids.has(r.classId))})
        }
        if (!student) {
          setError(null)
          return
        }
        const studentClasses = new Set(
          (classRes.classes ?? [])
            .filter((item) => item.roleInClass === 'STUDENT' && item.groupId)
            .map((item) => item.groupId as string),
        )
        const releases = (releaseRes.releases ?? []).filter((release) =>
          studentClasses.has(release.classId),
        )
        const settled = await Promise.allSettled(
          releases.map(async (release) => {
            const meRes = await apiRequest<AssignmentMe>(
              `teaching/releases/${encodeURIComponent(release.releaseId)}/assignments/me`,
            )
            return { release, assignment: meRes.assignment ?? null } as PracticeState
          }),
        )
        if (!active) return
        const states = settled.flatMap((result) =>
          result.status === 'fulfilled' ? [result.value] : [],
        )
        setPartial(states.length !== releases.length)
        setPractices(states)
        setError(null)
        const latestFeedback = await loadLatestFeedback(states)
        if (active) setFeedback(latestFeedback)
      } catch (err) {
        if (active) setError(err)
      }
    }
    void load()
    return () => {
      active = false
    }
  }, [actorId, tick, student, teacher])

  const loadingTeach = practices === null && error === null
  const teachFailed = practices === null && error !== null
  const loadingNotif = notifications === null && !notificationsFailed
  const read = readNotificationIds(actorId)
  const unread = (notifications ?? [])
    .filter((item) => !read.has(item.notificationId))
    .sort((a, b) => timeValue(b.createdAt) - timeValue(a.createdAt))
  const pending = (practices ?? [])
    .filter((state) => !isSubmitted(state.assignment) && state.assignment?.active !== false)
    .sort((a, b) => deadlineValue(a.release.deadlineAt) - deadlineValue(b.release.deadlineAt))
  const feedbackComplete =
    feedback !== null &&
    (feedback.elementRate !== null || feedback.relationRate !== null || feedback.overallRate !== null)

  let unreadValue = '—'
  let unreadSub = '正在加载…'
  if (notifications !== null) {
    unreadValue = String(unread.length)
    unreadSub = unread.length > 0
      ? `最新一条来自 ${relativeTimeLabel(unread[0].createdAt) || '最近'}`
      : '暂无未读通知'
  } else if (!loadingNotif) {
    unreadSub = '通知暂时无法加载'
  }

  let pendingValue = '—'
  let pendingSub = '正在加载…'
  if (practices !== null) {
    pendingValue = String(pending.length)
    if (pending.length === 0) {
      pendingSub = '暂无待完成练习'
    } else {
      const nextDeadline = pending
        .map((state) => state.release.deadlineAt)
        .filter((value): value is string => Boolean(value))
        .sort((a, b) => deadlineValue(a) - deadlineValue(b))[0]
      pendingSub = nextDeadline ? `最近截止 ${formatDeadline(nextDeadline)}` : '未设置截止时间'
    }
  } else if (!loadingTeach) {
    pendingSub = '练习暂时无法加载'
  }

  let feedbackValue = '—'
  let feedbackUnit = ''
  let feedbackSub = '暂无已发布的比对反馈'
  if (loadingTeach) {
    feedbackSub = '正在加载…'
  } else if (teachFailed) {
    feedbackSub = '暂时无法加载'
  } else if (feedback) {
    if (feedbackComplete) {
      if (feedback.elementRate !== null) {
        feedbackValue = rateLabel(feedback.elementRate)
        feedbackUnit = '要素一致率'
      } else if (feedback.overallRate !== null) {
        feedbackValue = rateLabel(feedback.overallRate)
        feedbackUnit = '总一致率'
      } else {
        feedbackValue = rateLabel(feedback.relationRate)
        feedbackUnit = '关系一致率'
      }
      const subParts: string[] = []
      if (feedbackUnit === '要素一致率' && feedback.relationRate !== null) {
        subParts.push(`关系一致率 ${rateLabel(feedback.relationRate)}`)
      }
      if (feedback.at) subParts.push(`${relativeDayLabel(feedback.at)}发布`)
      feedbackSub = subParts.length ? subParts.join(' · ') : '比对结果已生成'
    } else {
      feedbackSub = feedback.pending ? '比对结果尚未生成' : '暂无可比的一致率数据'
    }
  }

  const feedbackMeta = () => {
    if (!feedback) return ''
    const parts: string[] = []
    if (feedback.elementRate !== null) parts.push(`要素一致率 ${rateLabel(feedback.elementRate)}`)
    if (feedback.relationRate !== null) parts.push(`关系一致率 ${rateLabel(feedback.relationRate)}`)
    if (parts.length === 0 && feedback.overallRate !== null) {
      parts.push(`总一致率 ${rateLabel(feedback.overallRate)}`)
    }
    if (feedback.at) parts.push(`${relativeDayLabel(feedback.at)}发布`)
    return parts.join(' · ')
  }

  const loadingRows = loadingTeach || loadingNotif
  const rowCount = pending.length + (feedbackComplete ? 1 : 0)
  const learning = student && (
        <section className="panel home-panel" aria-label="待办与动态">
          <div className="section-head">
            <h2>我的待办</h2>
          </div>
          {rowCount > 0 && (
            <ul className="home-todo-list">
              {pending.map((state) => (
                <li key={`p-${state.release.releaseId}`} className="home-todo-item">
                  <StatArt kind="book" />
                  <div className="home-todo-body">
                    <strong>{state.release.title || '课堂练习'}</strong>
                    <span>{practiceMeta(state)}</span>
                  </div>
                  <Link className="home-mini-btn" to="/teaching">{state.assignment?.attempts?.some(a => a.draft && !a.locked) ? '继续作答' : '去完成'} →</Link>
                </li>
              ))}
              {feedback && feedbackComplete && (
                <li key="f" className="home-todo-item">
                  <span className="home-tag home-tag-feedback">新反馈</span>
                  <div className="home-todo-body">
                    <strong>《{feedback.releaseTitle}》反馈已发布</strong>
                    <span>{feedbackMeta()}</span>
                  </div>
                  <Link className="text-link" to="/teaching">查看反馈 →</Link>
                </li>
              )}
            </ul>
          )}
          {rowCount === 0 && loadingRows && (
            <p className="home-todo-empty muted" role="status">正在加载待办与动态…</p>
          )}
          {rowCount === 0 && !loadingRows && teachFailed && (
            <div className="home-retry">
              <ErrorNotice error={error} />
              <button type="button" className="btn btn-secondary" onClick={() => setTick((value) => value + 1)}>
                重新加载
              </button>
            </div>
          )}
          {rowCount === 0 && !loadingRows && !teachFailed && notificationsFailed && notifications === null && (
            <div className="home-retry">
              <span className="notice notice-warn" role="status">通知暂时无法加载。</span>
              <button type="button" className="btn btn-secondary" onClick={() => setTick((value) => value + 1)}>
                重试
              </button>
            </div>
          )}
          {rowCount === 0 && !loadingRows && !teachFailed && !(notificationsFailed && notifications === null) && (
            <p className="home-todo-empty muted">暂无待办，新的练习与反馈会在这里显示。</p>
          )}
          {rowCount > 0 && (partial || (notificationsFailed && notifications !== null)) && (
            <div className="home-retry">
              <span className="notice notice-warn" role="status">部分数据暂时无法加载。</span>
              <button type="button" className="btn btn-secondary" onClick={() => setTick((value) => value + 1)}>
                重试
              </button>
            </div>
          )}
        </section>
  )

  const teaching = teacher && (
    <section className="panel home-panel">
      <div className="section-head">
        <h2>我的教学</h2>
        <Link className="text-link" to="/teaching">管理练习与标准 →</Link>
      </div>
      {!!error && <button type="button" className="btn btn-secondary" onClick={() => setTick(n => n + 1)}>重新加载班级与练习</button>}
      {!error && !courses && <p className="muted">正在读取授课班级…</p>}
      {courses?.classes.length === 0 && <p className="home-todo-empty muted">暂无授课班级</p>}
      {courses?.classes.map(c => {
        const releases = courses.releases.filter(r => r.classId === c.groupId)
        return <div key={c.groupId} className="course-summary">
          <h3>{c.name || c.groupId}</h3>
          {!releases.length && <p className="muted">本班暂无已发布练习</p>}
          {releases.map(r => <div key={r.releaseId} className="role-job">
            <div className="home-todo-body">
              <strong>{r.title || '课堂练习'}</strong>
              <span>{r.deadlineAt ? '截止 ' + formatDeadline(r.deadlineAt) : '未设置截止时间'}</span>
            </div>
            <span className="home-tag home-tag-feedback">{r.standardPublic ? '标准已公开' : '标准未公开'}</span>
          </div>)}
        </div>
      })}
    </section>
  )

  const tools = entries.length > 0 && (
    <section className="panel home-panel">
      <div className="section-head"><h2>管理工具</h2></div>
      {entries.map(entry => <Link key={entry.to} to={entry.to} className="role-job">
        <div className="home-todo-body"><strong>{entry.title}</strong><span>{entry.description}</span></div>
        <span className="text-link">进入 →</span>
      </Link>)}
    </section>
  )

  const summary = []
  let first: Metric
  let last: Metric
  if (work) {
    summary.push(work.label, work.count === null ? work.status : work.count + ' 项待办')
    first = ['待我处理', work.count, '项', work.status, '/platform/tasks']
    last = work.creator
      ? ['可见任务', work.total, '个', '任务列表中的全部任务', '/platform/tasks']
      : ['提交回执', work.submitted, '项', work.submitted === null ? '回执待核实' : work.submitted ? '已提交，等待本轮推进' : '暂无等待推进的提交', '/platform/tasks']
  } else if (teacher) {
    const status = error ? '暂时无法加载' : '正在加载…'
    summary.push('教师', courses ? courses.classes.length + ' 个授课班级' : status)
    first = ['授课班级', courses?.classes.length ?? null, '个', courses ? courses.classes.map(c => c.name || c.groupId).join('、') || '暂无班级' : status, '/teaching']
    last = ['已发布练习', courses?.releases.length ?? null, '项', courses ? courses.releases.filter(r => r.standardPublic).length + ' 项已公开标准' : status, '/teaching']
  } else if (student) {
    summary.push('学生', practices ? pending.length + ' 项练习待完成' : pendingSub)
    first = ['待完成练习', pendingValue, '项', pendingSub, '/teaching']
    last = ['最近反馈', feedbackValue, feedbackUnit, feedbackSub, '/teaching']
  } else {
    summary.push(entries.length ? '系统管理' : '个人首页')
    first = ['管理工具', entries.length, '项', entries.map(e => e.title).join('、') || '当前无管理权限', entries[0]?.to ?? '/platform/notifications']
    last = manageAccounts
      ? ['系统账号', accounts?.total ?? null, '个', accounts ? accounts.active === null ? '全部账号' : accounts.active + ' 个已启用' : accountError ? '账号暂时无法加载' : '正在加载…', '/platform/accounts']
      : ['全部通知', notifications?.length ?? null, '条', '当前账号收到的通知', '/platform/notifications']
  }
  if (work && teacher) summary.push('教师')
  if ((work || teacher) && student) summary.push('学生')
  summary.push(notifications ? unread.length + ' 条未读通知' : unreadSub)
  const metrics: Metric[] = [first, ['未读通知', unreadValue, '条', unreadSub, '/platform/notifications'], last]
  const primary = work?.panel || teaching || learning || tools
  return (
    <div className="page inbox student-home">
      <Welcome actorId={actorId} summary={summary.join(' · ')} />
      <section className="home-stats" aria-label="首页摘要">
        {metrics.map(([label, value, unit, note, to], i) => (
          <Link className="home-stat" key={label} to={to}>
            <span className="home-stat-label">{label}</span>
            <div className="home-stat-value">{value ?? '—'}
              {value !== null && value !== '—' && <span className="home-stat-unit">{unit}</span>}
            </div>
            <p className="home-stat-sub" title={note}>{note}</p>
            <StatArt kind={i === 0 ? 'book' : i === 1 ? 'bell' : 'scales'} />
          </Link>
        ))}
      </section>
      <div className="home-columns">
        {primary || <section className="panel home-panel"><h2>我的工作</h2><p>当前账号尚未分配工作角色。</p></section>}
        <section className="panel home-panel recent-inbox" aria-label="最近通知">
          <div className="section-head">
            <h2>最近通知</h2>
            <Link className="text-link" to="/platform/notifications">查看全部 →</Link>
          </div>
          <div className="inbox-scroll" tabIndex={work ? 0 : undefined}>
            {notifications?.slice().sort((a, b) => timeValue(b.createdAt) - timeValue(a.createdAt)).slice(0, work ? 10 : 3).map(item => (
              <Link key={item.notificationId} className="recent-row" to="/platform/notifications">
                <span>{unread.includes(item) && <i className="unread-dot" aria-label="未读" />}{item.message || notificationKindLabel(item.kind)}</span>
                <small>{relativeTimeLabel(item.createdAt)}</small>
              </Link>
            ))}
            {!notifications?.length && <p className={notificationsFailed ? 'notice notice-warn' : 'muted inbox-empty'}>{notificationsFailed ? '通知暂时无法加载' : loadingNotif ? '正在加载…' : '暂无新通知'}</p>}
          </div>
        </section>
      </div>
      {work && teaching}
      {(work || teacher) && learning}
      {(work || teacher || student) && tools}
      {children}
    </div>
  )
}
