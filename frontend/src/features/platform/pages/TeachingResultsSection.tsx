import { type ReactNode, useEffect, useState } from 'react'
import { ApiError, apiRequest, getActorId } from '../../../api/client'
import { TeachingLearningPanel, TeachingReportPanel } from '../../proposition/TeachingResults'
import type {
  TeachingClassSummary,
  TeachingComparisonReport,
  TeachingExplanation,
} from '../../proposition/TeachingResults'
import { ErrorNotice, LoadingLine } from '../ui'

type VisibleClass = {
  groupId: string
  name: string
  teacherId: string
  roleInClass: 'TEACHER' | 'STUDENT'
}

type ReleaseQuestion = {
  questionId: string
  title?: string
  prompt?: string
  reasoningText?: string
}

type ReleaseSummary = {
  releaseId: string
  classId: string
  title: string
  standardSetId?: string | null
  standardPublic?: boolean
  attemptPolicy?: string
  annotationScope?: string
  questions: ReleaseQuestion[]
}

type AttemptLite = {
  attemptId: string
  ordinal: number
  draft?: boolean
  locked?: boolean
  studentId?: string
  submittedAt?: string | null
}

type AssignmentLite = {
  assignmentId: string | null
  studentId: string
  claimed?: boolean
  active?: boolean
  submitted?: boolean
  attempts?: AttemptLite[]
}

type TeacherAssignmentsSummary = {
  releaseId: string
  classId: string
  assignedCount?: number
  submittedCount?: number
  assignments: AssignmentLite[]
}

type ReportOverview = TeachingComparisonReport['overview'] & {
  generatedAt?: string
  paramsDigest?: string
  answerId?: string
  attemptId?: string
  alignmentScoreThreshold?: number
  boundaryToleranceChars?: number
  countingGranularity?: string[]
}

type ReportEntry = Omit<TeachingComparisonReport, 'overview'> & {
  overview: ReportOverview
  paramsDigest: string
  current: boolean
  docId?: string
}

type ReportHistory = {
  attemptId: string
  questionId: string
  standardSetId: string
  sRev: string
  currentParamsDigest: string
  status: 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | string
  reports: ReportEntry[]
  total: number
}

type FeedbackResponse = {
  explanations: TeachingExplanation[]
  total: number
}

function isSubmittedAttempt(attempt: AttemptLite): boolean {
  return attempt.locked === true || attempt.draft === false
}

/**
 * 教学侧 F12/F13 平台装配：只读加载已提交锁定的比对报告、已发布差异讲解与班级学情。
 * 不修改输入域页面；按主体切换整块重挂载，门禁与对象可见性由后端只读路由裁决。
 */
export type KnowledgePointHrefFor = (
  reportGRev: string,
  allowed: ReadonlySet<string>,
) => ((knowledgePointId: string) => string | undefined) | undefined

export function TeachingResultsSection({
  standardPanel,
  selectedReleaseId,
  actorId,
  knowledgePointHrefFor,
  classes = [],
  releases = [],
  loading = false,
  onRefresh,
}: {
  actorId: string
  selectedReleaseId?: string
  standardPanel?: ReactNode
  knowledgePointHrefFor?: KnowledgePointHrefFor
  classes?: VisibleClass[]
  releases?: ReleaseSummary[]
  loading?: boolean
  onRefresh?: () => void
}) {
  useEffect(() => {
    if (!onRefresh) return
    window.addEventListener('focus', onRefresh)
    return () => window.removeEventListener('focus', onRefresh)
  }, [onRefresh])

  const selectedRelease = releases.find((r) => r.releaseId === selectedReleaseId) ?? null
  const classRow = selectedRelease
    ? classes.find((c) => c.groupId === selectedRelease.classId)
    : undefined
  const role = classRow?.roleInClass ?? null
  const standardPublic = selectedRelease?.standardPublic !== false

  return (
    <div data-teaching-section="f12-f13-results" style={{ marginTop: 14 }}>
      <section className="panel tp-strip">
        <div className="tp-strip-head">
          <h2 className="tp-strip-title">
            <i className="tp-slash" aria-hidden="true" />
            {role === 'STUDENT' ? '教学结果 · 我的比对报告' : '教学结果 · 比对报告与班级学情'}
          </h2>
          {actorId && selectedRelease && !standardPublic && !standardPanel && (
            <p className="tp-strip-note notice notice-readonly" data-teaching-gate="standard-unpublished">
              标准标注尚未公开。公开后可查看比对报告、差异讲解与班级学情。
            </p>
          )}
          {actorId && selectedRelease && standardPublic && role === 'TEACHER' && (
            <p className="tp-strip-note">
              查看班级学情，并可选择任一已提交作答查看比对报告与差异讲解。
            </p>
          )}
          {actorId && (
            <button
              type="button"
              className="btn btn-secondary tp-strip-btn"
              onClick={onRefresh} disabled={loading}
            >
              刷新教学结果
            </button>
          )}
        </div>
        <div className="tp-strip-body">
          {actorId && standardPanel}
          {role === 'STUDENT' && !standardPanel && (
            <p className="next-step-note">提交作答并等教师公开标准后，可查看个人比对报告。</p>
          )}
          {!actorId ? (
            <p className="notice action-required">
              请先登录，再查看已提交作答的比对报告、已发布差异讲解与班级学情。
            </p>
          ) : (
            <>
              {loading && <LoadingLine label="正在加载可见练习与教学结果…" />}
              {!loading && releases.length === 0 && (
                <p className="hint">当前可见范围内尚无已发布练习。</p>
              )}
              {!loading && selectedRelease && standardPublic && role === 'STUDENT' && (
                <StudentResults
                  key={`student:${actorId}:${selectedRelease.releaseId}`}
                  actorId={actorId}
                  release={selectedRelease}
                  knowledgePointHrefFor={knowledgePointHrefFor}
                />
              )}
              {!loading && selectedRelease && standardPublic && role === 'TEACHER' && (
                <TeacherResults
                  key={`teacher:${actorId}:${selectedRelease.releaseId}`}
                  actorId={actorId}
                  release={selectedRelease}
                  knowledgePointHrefFor={knowledgePointHrefFor}
                />
              )}
              {selectedRelease && !role && (
                <p className="notice notice-readonly">
                  当前主体不是该练习所在班级的任课教师或有效学生，不可查看教学结果。
                </p>
              )}
            </>
          )}
        </div>
      </section>
    </div>
  )
}

/** 学生：仅加载本人已提交锁定的作答，按题目展示现行/历史报告版本与已发布差异讲解。 */
function StudentResults({
  actorId,
  release,
  knowledgePointHrefFor,
}: {
  actorId: string
  release: ReleaseSummary
  knowledgePointHrefFor?: KnowledgePointHrefFor
}) {
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<unknown>(null)
  const [attempts, setAttempts] = useState<AttemptLite[]>([])
  const [selectedAttemptId, setSelectedAttemptId] = useState('')

  useEffect(() => {
    let active = true
    const reqActor = actorId
    setLoading(true)
    setError(null)
    apiRequest<{ claimed: boolean; assignment: AssignmentLite | null }>(
      `teaching/releases/${encodeURIComponent(release.releaseId)}/assignments/me`,
    )
      .then((res) => {
        if (!active || getActorId() !== reqActor) return
        const submitted = (res.assignment?.attempts ?? []).filter(isSubmittedAttempt).sort((a, b) => a.ordinal - b.ordinal)
        setAttempts(submitted)
        setSelectedAttemptId((prev) =>
          submitted.some((a) => a.attemptId === prev)
            ? prev
            : submitted[submitted.length - 1]?.attemptId ?? '',
        )
      })
      .catch((err) => {
        if (!active || getActorId() !== reqActor) return
        setError(err)
      })
      .finally(() => {
        if (active && getActorId() === reqActor) setLoading(false)
      })
    return () => {
      active = false
    }
  }, [actorId, release.releaseId])

  if (loading) {
    return <LoadingLine label="正在加载本人已提交作答…" />
  }
  if (error) {
    return (
      <>
        <ErrorNotice error={error} />
        {error instanceof ApiError && error.code === 'SCOPE_DENIED' && (
          <p className="next-step-note">
            提示：仅本班有效学生且属于本次发布受众名单时可查看本人教学结果。
          </p>
        )}
      </>
    )
  }
  if (attempts.length === 0) {
    return (
      <p className="next-step-note">提交本次作答后，这里会显示比对报告与已发布的差异讲解。</p>
    )
  }

  return (
    <div data-teaching-results="student">
      {attempts.length > 1 ? <div className="btn-row" style={{ alignItems: 'center', marginTop: 10 }}>
        <label>
          已提交作答
          <select
            aria-label="选择已提交作答"
            value={selectedAttemptId}
            onChange={(e) => setSelectedAttemptId(e.target.value)}
            style={{ marginLeft: 6 }}
          >
            {attempts.map((attempt) => (
              <option key={attempt.attemptId} value={attempt.attemptId}>
                第 {attempt.ordinal} 次{attempt.submittedAt && ' · ' + new Date(attempt.submittedAt).toLocaleString('zh-CN')}
              </option>
            ))}
          </select>
        </label>
      </div> : <p className="tp-hint">第 {attempts[0].ordinal} 次作答{attempts[0].submittedAt && ' · ' + new Date(attempts[0].submittedAt).toLocaleString('zh-CN')} 已提交</p>}
      {selectedAttemptId &&
        release.questions.map((question) => (
          <AttemptQuestionResult
            elementsOnly={release.annotationScope === 'ELEMENTS_ONLY'}
            key={`${selectedAttemptId}:${question.questionId}`}
            actorId={actorId}
            attemptId={selectedAttemptId}
            questionId={question.questionId}
            knowledgePointHrefFor={knowledgePointHrefFor}
          />
        ))}
    </div>
  )
}

/** 教师：按题目展示 F13 班级学情，并可选择任一已提交作答查看 F12 报告与已发布讲解。 */
function TeacherResults({
  actorId,
  release,
  knowledgePointHrefFor,
}: {
  actorId: string
  release: ReleaseSummary
  knowledgePointHrefFor?: KnowledgePointHrefFor
}) {
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<unknown>(null)
  const [submittedAttempts, setSubmittedAttempts] = useState<AttemptLite[]>([])
  const [selectedAttemptId, setSelectedAttemptId] = useState('')

  useEffect(() => {
    let active = true
    const reqActor = actorId
    setLoading(true)
    setError(null)
    apiRequest<TeacherAssignmentsSummary>(
      `teaching/releases/${encodeURIComponent(release.releaseId)}/assignments`,
    )
      .then((res) => {
        if (!active || getActorId() !== reqActor) return
        const rows: AttemptLite[] = []
        for (const assignment of res.assignments ?? []) {
          for (const attempt of assignment.attempts ?? []) {
            if (isSubmittedAttempt(attempt)) {
              rows.push({
                ...attempt,
                studentId: assignment.studentId ?? attempt.studentId,
              })
            }
          }
        }
        setSubmittedAttempts(rows)
      })
      .catch((err) => {
        if (!active || getActorId() !== reqActor) return
        setError(err)
      })
      .finally(() => {
        if (active && getActorId() === reqActor) setLoading(false)
      })
    return () => {
      active = false
    }
  }, [actorId, release.releaseId])

  if (loading) {
    return <LoadingLine label="正在加载班级提交汇总与教学结果…" />
  }
  if (error) {
    return <ErrorNotice error={error} />
  }

  return (
    <div data-teaching-results="teacher">
      {release.questions.map((question) => (
        <TeacherLearningQuestion
          key={question.questionId}
          actorId={actorId}
          releaseId={release.releaseId}
          questionId={question.questionId}
        />
      ))}
      <section className="panel" aria-label="学生比对报告查看">
        <h2>查看学生比对报告与差异讲解</h2>
        {submittedAttempts.length === 0 ? (
          <p className="notice notice-info">尚无已提交锁定的作答；学生提交后可按题目查看其报告。</p>
        ) : (
          <>
            <label>
              已提交作答
              <select
                aria-label="选择学生已提交作答"
                value={selectedAttemptId}
                onChange={(e) => setSelectedAttemptId(e.target.value)}
                style={{ marginLeft: 6 }}
              >
                <option value="">不查看学生报告</option>
                {submittedAttempts.map((attempt) => (
                  <option key={attempt.attemptId} value={attempt.attemptId}>
                    {attempt.studentId} · 第 {attempt.ordinal} 次
                  </option>
                ))}
              </select>
            </label>
            {selectedAttemptId &&
              release.questions.map((question) => (
                <AttemptQuestionResult teacher
                  elementsOnly={release.annotationScope === 'ELEMENTS_ONLY'}
                  key={`${selectedAttemptId}:${question.questionId}`}
                  actorId={actorId}
                  attemptId={selectedAttemptId}
                  questionId={question.questionId}
                  knowledgePointHrefFor={knowledgePointHrefFor}
                />
              ))}
          </>
        )}
      </section>
    </div>
  )
}

function TeacherLearningQuestion({
  actorId,
  releaseId,
  questionId,
}: {
  actorId: string
  releaseId: string
  questionId: string
}) {
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<unknown>(null)
  const [summary, setSummary] = useState<TeachingClassSummary | null>(null)

  useEffect(() => {
    let active = true
    const reqActor = actorId
    setLoading(true)
    setError(null)
    apiRequest<TeachingClassSummary>(
      `teaching/releases/${encodeURIComponent(releaseId)}/questions/${encodeURIComponent(questionId)}/learning-summary`,
    )
      .then((res) => {
        if (!active || getActorId() !== reqActor) return
        setSummary(res)
      })
      .catch((err) => {
        if (!active || getActorId() !== reqActor) return
        setError(err)
      })
      .finally(() => {
        if (active && getActorId() === reqActor) setLoading(false)
      })
    return () => {
      active = false
    }
  }, [actorId, releaseId, questionId])

  if (loading) {
    return <LoadingLine label={`正在加载题目 ${questionId} 的班级学情…`} />
  }
  if (error) {
    return <ErrorNotice error={error} />
  }
  if (!summary) {
    return null
  }
  return <TeachingLearningPanel summary={summary} />
}

function AttemptQuestionResult({
  teacher, elementsOnly, actorId,
  attemptId,
  questionId,
  knowledgePointHrefFor,
}: {
  teacher?: boolean
  elementsOnly?: boolean
  actorId: string
  attemptId: string
  questionId: string
  knowledgePointHrefFor?: KnowledgePointHrefFor
}) {
  const [loading, setLoading] = useState(true)
  const [blockMessage, setBlockMessage] = useState<string | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [history, setHistory] = useState<ReportHistory | null>(null)
  const [explanations, setExplanations] = useState<TeachingExplanation[]>([])
  const [feedbackNote, setFeedbackNote] = useState<string | null>(null)
  const [selectedReportId, setSelectedReportId] = useState('')

  useEffect(() => {
    let active = true
    const reqActor = actorId
    setLoading(true)
    setBlockMessage(null)
    setError(null)
    setHistory(null)
    setExplanations([])
    setFeedbackNote(null)
    setSelectedReportId('')
    const reportPath = `teaching/attempts/${encodeURIComponent(
      attemptId,
    )}/answers/${encodeURIComponent(questionId)}/comparison-reports`
    const feedbackPath = `teaching/attempts/${encodeURIComponent(
      attemptId,
    )}/answers/${encodeURIComponent(questionId)}/feedback`

    void (async () => {
      try {
        const historyRes = await apiRequest<ReportHistory>(reportPath)
        if (!active || getActorId() !== reqActor) return
        setHistory(historyRes)
        const preferred =
          historyRes.reports.find((report) => report.current) ?? historyRes.reports[0]
        setSelectedReportId(preferred?.overview.reportId ?? '')
        try {
          const feedbackRes = await apiRequest<FeedbackResponse>(feedbackPath)
          if (!active || getActorId() !== reqActor) return
          setExplanations(feedbackRes.explanations ?? [])
        } catch (feedbackError) {
          if (!active || getActorId() !== reqActor) return
          if (feedbackError instanceof ApiError && feedbackError.code === 'SCOPE_DENIED') {
            setFeedbackNote('差异讲解尚未发布。')
          } else if (feedbackError instanceof ApiError && feedbackError.code === 'NOT_VISIBLE') {
            setFeedbackNote(null)
          } else if (feedbackError instanceof ApiError && feedbackError.status === 401) {
            setFeedbackNote('请先选择操作主体。')
          } else {
            setFeedbackNote('差异讲解暂时无法加载。')
          }
        }
      } catch (err) {
        if (!active || getActorId() !== reqActor) return
        if (
          err instanceof ApiError &&
          (err.code === 'SCOPE_DENIED' || err.code === 'NOT_VISIBLE')
        ) {
          setBlockMessage(
            err.message ||
              (err.code === 'SCOPE_DENIED'
                ? '暂不可查看比对结果。'
                : '当前主体无权查看该作答的比对结果。'),
          )
        } else {
          setError(err)
        }
      } finally {
        if (active && getActorId() === reqActor) setLoading(false)
      }
    })()

    return () => {
      active = false
    }
  }, [actorId, attemptId, questionId])

  if (loading) {
    return <LoadingLine label={`正在加载题目 ${questionId} 的比对报告…`} />
  }
  if (error) {
    return (
      <div data-teaching-question={questionId}>
        <h3>作答比对结果</h3>
        <ErrorNotice error={error} />
      </div>
    )
  }
  if (blockMessage) {
    return (
      <div data-teaching-question={questionId}>
        <h3>作答比对结果</h3>
        <p className="notice notice-readonly" data-teaching-gate="comparison-blocked">
          {blockMessage}
        </p>
      </div>
    )
  }
  if (!history) {
    return null
  }
  if (history.reports.length === 0) {
    return (
      <div data-teaching-question={questionId}>
        <h3>作答比对结果</h3>
        <p className={history.status === 'FAILED' ? 'notice notice-error' : 'notice notice-info'} data-teaching-gate="comparison-pending">
          {history.status === 'FAILED'
            ? '比对处理失败，请稍后点击刷新重试。'
            : '比对结果尚未生成，请稍后点击刷新。'}
        </p>
      </div>
    )
  }

  const selectedReport =
    history.reports.find((report) => report.overview.reportId === selectedReportId) ??
    history.reports.find((report) => report.current) ??
    history.reports[0]
  const selectedIsCurrent = Boolean(selectedReport.current)
  const reportKnowledgePointHref = selectedIsCurrent
    ? knowledgePointHrefFor?.(
        selectedReport.gRev,
        new Set(explanations.map((row) => row.knowledgePointId)),
      )
    : undefined

  return (
    <div data-teaching-question={questionId} style={{ marginTop: 12 }}>
      {history.reports.length > 1 && <div className="btn-row" style={{ alignItems: 'center', marginBottom: 8 }}>
        <label>
          报告版本
          <select
            aria-label={`题目 ${questionId} 报告版本`}
            value={selectedReport.overview.reportId}
            onChange={(e) => setSelectedReportId(e.target.value)}
            style={{ marginLeft: 6 }}
          >
            {history.reports.map((report) => (
              <option key={report.overview.reportId} value={report.overview.reportId}>
                {report.current ? '现行参数版本' : '历史参数版本'} ·{' '}
                {report.overview.generatedAt ? new Date(report.overview.generatedAt).toLocaleString('zh-CN') : report.overview.reportId}
              </option>
            ))}
          </select>
        </label>
      </div>}
      {!selectedIsCurrent && (
        <p className="notice notice-warn">该版本不是现行计量参数生成的报告，不展示已发布差异讲解。</p>
      )}
      <TeachingReportPanel
        teacher={teacher}
        elementsOnly={elementsOnly}
        attemptId={attemptId}
        paramsDigest={selectedReport.paramsDigest ?? selectedReport.overview.paramsDigest}
        report={selectedReport}
        explanations={selectedIsCurrent ? explanations : []}
        knowledgePointHref={reportKnowledgePointHref}
      />
      {selectedIsCurrent && feedbackNote && <p className="next-step-note">{feedbackNote}</p>}
    </div>
  )
}
