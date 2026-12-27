import { type ReactNode, useCallback, useEffect, useMemo, useState } from 'react'
import { ApiError, apiRequest, getActorId } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link } from '../../router'
import { ErrorNotice, LoadingLine, PageHeader } from '../platform/ui'
import { LABEL_DICTIONARY } from './inputLogic'
import { choices, keyOf, type Endpoint } from '../relation-render/editor/model'
import './input.css'

type VisibleClass = {
  groupId: string
  name: string
  teacherId: string
  roleInClass: 'TEACHER' | 'STUDENT'
}

type PracticeElement = {
  elementId: string
  displayNo: number
  start16: number
  end16: number
  typeCode: string
  quoteHash?: string
  quote?: string
  reason?: string | null
}

type PracticeOperand = {
  role: 'SOURCE' | 'TARGET' | 'MEMBER'
  kind: 'PROPOSITION' | 'RELATION'
  id: string
  ordinal: number
}

type PracticeRelation = {
  relationId: string
  kind: 'S' | 'A' | 'J' | 'M' | 'I'
  seq: number
  expression?: string
  operands: PracticeOperand[]
}

type PracticeQuestion = {
  questionId: string
  title: string
  docId: string
  dRev: string
  gRev: string
  prompt: string
  reasoningRange: { start16: number; end16: number }
  reasoningText: string
  contentHash: string
}

type StandardEntry = {
  sRev: string
  questionId: string
  contentHash: string
  elements: PracticeElement[]
  relations: PracticeRelation[]
}

type StandardSetView = {
  standardSetId: string
  classId: string
  title: string
  gRev: string
  coordinateBasis: string
  published: boolean
  publishedAt: string | null
  etag: string
  standards: StandardEntry[]
}

type ReleaseView = {
  releaseId: string
  classId: string
  title: string
  tRev?: string
  gRev?: string
  standardSetId?: string | null
  sRevs?: string[]
  standardPublic: boolean
  studentSubmitted?: boolean
  standardReadable?: boolean
  assignedCount?: number
  attemptPolicy?: 'SINGLE' | 'MULTI_BEST' | 'MULTI_LATEST'
  maxAttempts?: number
  annotationScope?: 'ELEMENTS_ONLY' | 'ELEMENTS_AND_RELATIONS'
  deadlineAt?: string | null
  coordinateBasis?: string
  questions: PracticeQuestion[]
}

type AnswerView = {
  questionId: string
  answerHash: string
  updatedAt: string
  elements: PracticeElement[]
  relations: PracticeRelation[]
}

type AttemptView = {
  attemptId: string
  assignmentId: string
  releaseId: string
  classId: string
  studentId: string
  ordinal: number
  draft: boolean
  locked: boolean
  createdAt: string
  submittedAt: string | null
  revision: number
  etag: string
  answers: Record<string, AnswerView>
}

type AssignmentView = {
  assignmentId: string | null
  releaseId: string
  classId: string
  studentId: string
  claimed?: boolean
  active: boolean
  assignedAt: string | null
  submitted?: boolean
  submittedAttemptCount?: number
  latestSubmittedAt?: string | null
  attempts: AttemptView[]
}

type TeacherAssignmentsSummary = {
  assignedCount: number
  claimedCount: number
  submittedCount: number
  unsubmittedCount: number
  assignments: AssignmentView[]
}

const DEMO_REASONING_TEXT =
  '本案争议焦点为被告是否应支付剩余劳务报酬。原告提交欠条和转账记录，被告尚欠原告劳务报酬11000元，被告应向原告支付该11000元。'

const DEMO_DEFAULT_ELEMENTS: PracticeElement[] = [
  { elementId: 'p_1', displayNo: 1, start16: 0, end16: 20, typeCode: 'IS' },
  { elementId: 'p_2', displayNo: 2, start16: 20, end16: 33, typeCode: 'SF' },
  { elementId: 'p_3', displayNo: 3, start16: 33, end16: 48, typeCode: 'SF' },
  { elementId: 'p_4', displayNo: 4, start16: 48, end16: 64, typeCode: 'SM' },
]

const DEMO_DEFAULT_RELATIONS: PracticeRelation[] = [
  {
    relationId: 'r_1',
    kind: 'S',
    seq: 1,
    expression: 'S(p2, p3)',
    operands: [
      { role: 'SOURCE', kind: 'PROPOSITION', id: 'p_2', ordinal: 1 },
      { role: 'TARGET', kind: 'PROPOSITION', id: 'p_3', ordinal: 2 },
    ],
  },
  {
    relationId: 'r_2',
    kind: 'S',
    seq: 2,
    expression: 'S(p3, p4)',
    operands: [
      { role: 'SOURCE', kind: 'PROPOSITION', id: 'p_3', ordinal: 1 },
      { role: 'TARGET', kind: 'PROPOSITION', id: 'p_4', ordinal: 2 },
    ],
  },
]

const NON_PROP_CODES = new Set(
  LABEL_DICTIONARY.labels.filter((l) => l.kind === 'NON_PROPOSITION').map((l) => l.code),
)

type PracticeProps = {
  renderResults: (selection: {
    selectedReleaseId: string
    onSelectRelease: (id: string) => void
    switchingDisabled: boolean
    resultsRevision: number
  }) => ReactNode
}

export function TeachingPracticePage({ renderResults }: PracticeProps) {
  const actorId = useActorId()
  // 切主体立即整页重挂载：杜绝旧班级的练习、标准或他人作答残留
  return <ScopedTeachingPracticePage key={actorId || '__anon__'} actorId={actorId} renderResults={renderResults} />
}

function ScopedTeachingPracticePage({ actorId, renderResults }: PracticeProps & { actorId: string }) {
  const [resultsRevision, setResultsRevision] = useState(0)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [classes, setClasses] = useState<VisibleClass[]>([])
  const [releases, setReleases] = useState<ReleaseView[]>([])
  const [standardSets, setStandardSets] = useState<StandardSetView[]>([])
  const [selectedReleaseId, setSelectedReleaseId] = useState<string>('')

  // F10 教师表单状态
  const [formClassId, setFormClassId] = useState<string>('CLASS_A')
  const [formReleaseTitle, setFormReleaseTitle] = useState<string>('劳务合同论证课堂练习')
  const [formStdTitle, setFormStdTitle] = useState<string>('劳务合同权威标准标注')
  const [formReasoning, setFormReasoning] = useState<string>(DEMO_REASONING_TEXT)
  const [formPrompt, setFormPrompt] = useState<string>(
    '请依据指南 v1.2 15 码字典标出争议焦点、事实、规范与支持关系并提交。',
  )
  const [formPublishStdNow, setFormPublishStdNow] = useState<boolean>(false)
  const [formAnnotationScope, setFormAnnotationScope] = useState<
    'ELEMENTS_ONLY' | 'ELEMENTS_AND_RELATIONS'
  >('ELEMENTS_AND_RELATIONS')
  const [formAttemptPolicy, setFormAttemptPolicy] = useState<
    'SINGLE' | 'MULTI_BEST' | 'MULTI_LATEST'
  >('SINGLE')
  const [formMaxAttempts, setFormMaxAttempts] = useState<string>('1')
  const [formDeadlineAt, setFormDeadlineAt] = useState<string>('')
  const [multiLatestConfirmed, setMultiLatestConfirmed] = useState<boolean>(false)
  const [submitChanceConfirmed, setSubmitChanceConfirmed] = useState<boolean>(false)
  const [submitting, setSubmitting] = useState(false)
  const [teacherSummary, setTeacherSummary] = useState<TeacherAssignmentsSummary | null>(null)

  // F11 学生工作区状态
  const [myAssignment, setMyAssignment] = useState<AssignmentView | null>(null)
  const [studentNotInAudience, setStudentNotInAudience] = useState<boolean>(false)
  const [activeAttempt, setActiveAttempt] = useState<AttemptView | null>(null)
  const [draftElements, setDraftElements] = useState<PracticeElement[]>([])
  const [draftDirty, setDraftDirty] = useState(false)
  const [draftRelations, setDraftRelations] = useState<PracticeRelation[]>([])
  const [newStart16, setNewStart16] = useState<string>('0')
  const [newEnd16, setNewEnd16] = useState<string>('20')
  const [newTypeCode, setNewTypeCode] = useState<string>('IS')
  const [newRelKind, setNewRelKind] = useState<'S' | 'A' | 'J' | 'M' | 'I'>('S')
  const [newRelSrc, setNewRelSrc] = useState<string>('')
  const [newRelDst, setNewRelDst] = useState<string>('')
  const [viewedStandard, setViewedStandard] = useState<StandardSetView | null>(null)

  const teacherClasses = useMemo(
    () => classes.filter((c) => c.roleInClass === 'TEACHER'),
    [classes],
  )
  const studentClasses = useMemo(
    () => classes.filter((c) => c.roleInClass === 'STUDENT'),
    [classes],
  )
  const selectedRelease = useMemo(
    () => releases.find((r) => r.releaseId === selectedReleaseId) ?? null,
    [releases, selectedReleaseId],
  )
  const isTeacherForSelected = useMemo(
    () =>
      Boolean(
        selectedRelease &&
          teacherClasses.some((c) => c.groupId === selectedRelease.classId),
      ),
    [selectedRelease, teacherClasses],
  )
  const isStudentForSelected = useMemo(
    () =>
      Boolean(
        selectedRelease &&
          studentClasses.some((c) => c.groupId === selectedRelease.classId),
      ),
    [selectedRelease, studentClasses],
  )

  const loadAll = useCallback(async () => {
    if (!actorId) return
    const reqActor = actorId
    setLoading(true)
    setError(null)
    try {
      const [clsRes, relRes, stdRes] = await Promise.all([
        apiRequest<{ classes: VisibleClass[] }>('teaching/classes'),
        apiRequest<{ releases: ReleaseView[] }>('teaching/releases'),
        apiRequest<{ standardSets: StandardSetView[] }>('teaching/standard-sets'),
      ])
      if (getActorId() !== reqActor) return
      const nextClasses = clsRes.classes ?? []
      const nextReleases = relRes.releases ?? []
      setClasses(nextClasses)
      setReleases(nextReleases)
      setStandardSets(stdRes.standardSets ?? [])
      const firstTeacherClass = nextClasses.find((c) => c.roleInClass === 'TEACHER')
      if (firstTeacherClass) {
        setFormClassId((prev) =>
          nextClasses.some((c) => c.groupId === prev && c.roleInClass === 'TEACHER')
            ? prev
            : firstTeacherClass.groupId,
        )
      }
      setSelectedReleaseId((prev) =>
        nextReleases.some((r) => r.releaseId === prev)
          ? prev
          : nextReleases[0]?.releaseId ?? '',
      )
    } catch (err) {
      if (getActorId() !== reqActor) return
      setError(err)
    } finally {
      if (getActorId() === reqActor) {
        setLoading(false)
      }
    }
  }, [actorId])

  useEffect(() => {
    void loadAll()
  }, [loadAll])

  // 加载选中练习的本人布置（学生）或全班布置汇总（教师）
  useEffect(() => {
    setSubmitChanceConfirmed(false)
    setNewRelSrc('')
    setNewRelDst('')
    setDraftDirty(false)
    setMyAssignment(null)
    setActiveAttempt(null)
    setDraftElements([])
    setDraftRelations([])
    if (!actorId || !selectedRelease) {
      setStudentNotInAudience(false)
      setTeacherSummary(null)
      setViewedStandard(null)
      return
    }
    const reqActor = actorId
    let active = true
    setViewedStandard(null)
    setStudentNotInAudience(false)
    if (isTeacherForSelected) {
      apiRequest<TeacherAssignmentsSummary>(
        `teaching/releases/${encodeURIComponent(selectedRelease.releaseId)}/assignments`,
      )
        .then((res) => {
          if (!active || getActorId() !== reqActor) return
          setTeacherSummary(res)
        })
        .catch((err) => {
          if (active && getActorId() === reqActor) setError(err)
        })
    } else if (isStudentForSelected) {
      apiRequest<{ claimed: boolean; assignment: AssignmentView | null }>(
        `teaching/releases/${encodeURIComponent(selectedRelease.releaseId)}/assignments/me`,
      )
        .then((res) => {
          if (!active || getActorId() !== reqActor) return
          setStudentNotInAudience(false)
          const asgn = res.assignment
          setMyAssignment(asgn)
          const latest = asgn?.attempts?.[asgn.attempts.length - 1] ?? null
          setActiveAttempt(latest)
          const qId = selectedRelease.questions[0]?.questionId ?? 'q_1'
          const savedAns = latest?.answers?.[qId]
          if (savedAns) {
            setDraftElements(savedAns.elements)
            setDraftRelations(savedAns.relations)
          } else {
            setDraftElements([])
            setDraftRelations([])
          }
        })
        .catch((err) => {
          if (!active || getActorId() !== reqActor) return
          setMyAssignment(null)
          setActiveAttempt(null)
          setDraftElements([])
          setDraftRelations([])
          if (err instanceof ApiError && err.code === 'SCOPE_DENIED') {
            setStudentNotInAudience(true)
          }
          setError(err)
        })
    }
    return () => {
      active = false
    }
  }, [actorId, selectedRelease, isTeacherForSelected, isStudentForSelected])

  async function handlePublishPracticeAndStandard() {
    if (!formClassId) return
    if (formAttemptPolicy === 'MULTI_LATEST' && !multiLatestConfirmed) {
      setError(
        new Error('选择「多次取最后一次」可能覆盖学生更好的版本，请先勾选二次确认。'),
      )
      return
    }
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      const text = formReasoning.trim()
      const validElems =
        text === DEMO_REASONING_TEXT
          ? DEMO_DEFAULT_ELEMENTS
          : [{ elementId: 'p_1', displayNo: 1, start16: 0, end16: text.length, typeCode: 'SF' }]
      const validRels =
        formAnnotationScope === 'ELEMENTS_ONLY'
          ? []
          : text === DEMO_REASONING_TEXT
            ? DEMO_DEFAULT_RELATIONS
            : []
      const parsedMaxAttempts = Math.max(
        1,
        Math.min(10, Number.parseInt(formMaxAttempts, 10) || 1),
      )
      const suffix = String(Date.now()).slice(-6)
      const standardSetId = `set_${formClassId.toLowerCase()}_${suffix}`
      const sRev = `sRev_${suffix}`
      const releaseId = `rel_${formClassId.toLowerCase()}_${suffix}`

      await apiRequest<StandardSetView>('teaching/standard-sets', {
        method: 'POST',
        autoIdempotency: true,
        body: {
          standardSetId,
          classId: formClassId,
          title: formStdTitle.trim() || '课堂标准标注',
          gRev: 'gRev-v1.2',
          publishImmediately: formPublishStdNow,
          standards: [
            {
              sRev,
              questionId: 'q_1',
              reasoningText: text,
              elements: validElems,
              relations: validRels,
            },
          ],
        },
      })

      await apiRequest<ReleaseView>('teaching/releases', {
        method: 'POST',
        autoIdempotency: true,
        body: {
          releaseId,
          classId: formClassId,
          title: formReleaseTitle.trim() || '课堂论证练习',
          gRev: 'gRev-v1.2',
          standardSetId,
          attemptPolicy: formAttemptPolicy,
          maxAttempts: formAttemptPolicy === 'SINGLE' ? 1 : parsedMaxAttempts,
          annotationScope: formAnnotationScope,
          deadlineAt: formDeadlineAt.trim() || null,
          questions: [
            {
              questionId: 'q_1',
              title: formReleaseTitle.trim() || '案例题目',
              docId: `doc_${suffix}`,
              dRev: 'dRev-1',
              prompt: formPrompt.trim(),
              reasoningRange: { start16: 0, end16: text.length },
              reasoningText: text,
            },
          ],
        },
      })

      setNotice(
        `已发布练习 ${releaseId}（绑定标准集 ${standardSetId} / ${sRev}，公开状态：${
          formPublishStdNow ? '已公开' : '未公开'
        }）。`,
      )
      await loadAll()
      setSelectedReleaseId(releaseId)
      setResultsRevision(v => v + 1)
    } catch (err) {
      setError(err)
    } finally {
      setSubmitting(false)
    }
  }

  async function handlePublishStandard(std: StandardSetView) {
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      await apiRequest<StandardSetView>(
        `teaching/standard-sets/${encodeURIComponent(std.standardSetId)}/publish`,
        {
          method: 'POST',
          ifMatch: std.etag,
          autoIdempotency: true,
          body: {},
        },
      )
      setNotice(`已公开标准集 ${std.standardSetId}，本班有效学生现可只读对照。`)
      await loadAll()
      setResultsRevision(v => v + 1)
    } catch (err) {
      setError(err)
    } finally {
      setSubmitting(false)
    }
  }

  async function handleClaimAndOpen() {
    if (!selectedRelease) return
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      const claimRes = await apiRequest<AssignmentView>(
        `teaching/releases/${encodeURIComponent(selectedRelease.releaseId)}/assignments/claim`,
        { method: 'POST', autoIdempotency: true, body: {} },
      )
      setMyAssignment(claimRes)
      const attRes = await apiRequest<AttemptView>(
        `teaching/assignments/${encodeURIComponent(claimRes.assignmentId ?? '')}/attempts`,
        { method: 'POST', autoIdempotency: true, body: {} },
      )
      setActiveAttempt(attRes)
      setNotice(`练习已领取，可以开始作答。`)
    } catch (err) {
      setError(err)
    } finally {
      setSubmitting(false)
    }
  }

  function handleAddDraftElement() {
    const q = selectedRelease?.questions[0]
    if (!q) return
    const s = Number.parseInt(newStart16, 10)
    const e = Number.parseInt(newEnd16, 10)
    if (Number.isNaN(s) || Number.isNaN(e) || s < 0 || e <= s || e > q.reasoningText.length) {
      setError(new Error(`区间必须在 [0, ${q.reasoningText.length}] 内且 start16 < end16`))
      return
    }
    const nextNo = draftElements.length + 1
    setDraftDirty(true)
    setDraftElements((prev) => [
      ...prev,
      {
        elementId: `p_${nextNo}`,
        displayNo: nextNo,
        start16: s,
        end16: e,
        typeCode: newTypeCode,
        quote: q.reasoningText.slice(s, e),
      },
    ])
    setError(null)
  }

  const points = draftElements.map(e => ({ id: e.elementId, seq: e.displayNo, type: e.typeCode, text: '' }))
  const rows = draftRelations.map(r => ({ ...r, expression: r.expression || '#' + r.seq }))
  const sources = choices(points, rows, newRelKind, false)
  const targets = choices(points, rows, newRelKind, true)

  function notation(endpoint: Endpoint) {
    return endpoint.kind === 'RELATION'
      ? rows.find(r => r.relationId === endpoint.id)?.expression
      : 'p' + points.find(p => p.id === endpoint.id)?.seq
  }

  function handleAddDraftRelation() {
    const src = sources.find(o => keyOf(o) === newRelSrc)
    const dst = targets.find(o => keyOf(o) === newRelDst)
    if (!src || !dst || newRelSrc === newRelDst) {
      setError(new Error('请选择两个不同的有效端点'))
      return
    }
    const nextSeq = draftRelations.length + 1
    setDraftDirty(true)
    setNewRelSrc('')
    setNewRelDst('')
    const roles: ['SOURCE' | 'MEMBER', 'TARGET' | 'MEMBER'] =
      newRelKind === 'J' || newRelKind === 'I' ? ['MEMBER', 'MEMBER'] : ['SOURCE', 'TARGET']
    setDraftRelations((prev) => [
      ...prev,
      {
        relationId: `r_${nextSeq}`,
        kind: newRelKind,
        seq: nextSeq,
        expression: `${newRelKind}(${notation(src)}, ${notation(dst)})`,
        operands: [
          { role: roles[0], kind: src.kind, id: src.id, ordinal: 1 },
          { role: roles[1], kind: dst.kind, id: dst.id, ordinal: 2 },
        ],
      },
    ])
    setError(null)
  }

  async function persistDraft(attempt: AttemptView, release: ReleaseView) {
    const qId = release.questions[0]?.questionId ?? 'q_1'
    const saved = await apiRequest<AttemptView>(
      `teaching/attempts/${encodeURIComponent(attempt.attemptId)}/answers/${encodeURIComponent(qId)}`,
      {
        method: 'PUT',
        ifMatch: attempt.etag,
        autoIdempotency: true,
        body: { elements: draftElements, relations: draftRelations },
      },
    )
    setActiveAttempt(saved)
    setDraftDirty(false)
    return saved
  }

  async function handleSaveDraft() {
    if (!selectedRelease || !activeAttempt || activeAttempt.releaseId !== selectedRelease.releaseId) return
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      await persistDraft(activeAttempt, selectedRelease)
      setNotice(`作答草稿已保存。`)
    } catch (err) {
      setError(err)
    } finally {
      setSubmitting(false)
    }
  }

  async function handleSubmitAttempt() {
    if (!selectedRelease || !activeAttempt || activeAttempt.locked || !submitChanceConfirmed ||
        activeAttempt.releaseId !== selectedRelease.releaseId) return
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      const saved = draftDirty ? await persistDraft(activeAttempt, selectedRelease) : activeAttempt
      if (getActorId() !== actorId) return
      const res = await apiRequest<AttemptView>(
        `teaching/attempts/${encodeURIComponent(activeAttempt.attemptId)}/submit`,
        {
          method: 'POST',
          ifMatch: saved.etag,
          autoIdempotency: true,
          body: {},
        },
      )
      if (getActorId() !== actorId) return
      if (!res.locked || res.draft || res.studentId !== actorId ||
          res.releaseId !== selectedRelease.releaseId || res.attemptId !== activeAttempt.attemptId) {
        throw new Error('未能确认作答锁定状态，请刷新核对。')
      }
      setActiveAttempt(res)
      setSubmitChanceConfirmed(false)
      setResultsRevision(v => v + 1)
      setNotice(`作答已提交并永久锁定。`)
      await loadAll()
    } catch (err) {
      setError(err)
    } finally {
      setSubmitting(false)
    }
  }

  async function handleLoadStandard(standardSetId: string) {
    setError(null)
    try {
      const res = await apiRequest<StandardSetView>(
        `teaching/standard-sets/${encodeURIComponent(standardSetId)}`,
      )
      setViewedStandard(res)
    } catch (err) {
      setViewedStandard(null)
      setError(err)
    }
  }

  function selectRelease(id: string) {
    if (submitting || loading || id === selectedReleaseId) return
    if (draftDirty && !window.confirm('切换练习会丢失未保存的作答。确定切换吗？')) return
    setError(null)
    setNotice(null)
    setViewedStandard(null)
    setActiveAttempt(null)
    setMyAssignment(null)
    setSelectedReleaseId(id)
  }

  const propositionDraftElements = draftElements.filter((e) => !NON_PROP_CODES.has(e.typeCode))

  return (
    <>
    <div className="page" data-teaching-page="f10-f11">
      <PageHeader
        title="教学支持 · 练习与作答"
        subtitle="学生只能查看自己的作答，提交后将永久锁定。"
        actions={
          <Link to="/platform" className="btn btn-secondary">
            返回标注模式
          </Link>
        }
      />

      {!actorId ? (
        <section className="panel">
          <p className="lead">
            请先登录以查看班级和练习。
          </p>
        </section>
      ) : (
        <>
          {loading && <LoadingLine label="正在加载班级和练习…" />}
          {Boolean(error) && (
            <>
              <ErrorNotice error={error} />
              {error instanceof ApiError && error.code === 'SCOPE_DENIED' && (
                <p className="hint">
                  提示：未公开标准暂不可查看、你不在本次发布受众名单内，或当前角色不具备该教学操作权限。
                </p>
              )}
            </>
          )}
          {notice && (
            <section className="notice notice-ok" role="status">
              <p>{notice}</p>
            </section>
          )}

          {/* 1. 可见班级与练习目录 */}
          <section className="panel" data-teaching-section="catalog">
            <h2>我的班级与练习</h2>
            <p className="hint">
              可见班级：{classes.length === 0 ? '暂无，请联系任课教师确认班级分配' : classes.map((c) => `${c.name}(${c.groupId}·${c.roleInClass === 'TEACHER' ? '教师' : '学生'})`).join('、')}
            </p>
            {releases.length === 0 ? (
              <p className="hint">当前可见范围内尚无已发布练习。</p>
            ) : (
              <div className="btn-row">
                {releases.map((rel) => (
                  <button
                    key={rel.releaseId}
                    type="button"
                    className={
                      rel.releaseId === selectedReleaseId ? 'btn btn-primary' : 'btn btn-secondary'
                    }
                    disabled={submitting || loading}
                    aria-pressed={rel.releaseId === selectedReleaseId}
                    onClick={() => selectRelease(rel.releaseId)}
                  >
                    {rel.title}（{rel.classId} · {rel.standardPublic ? '标准已公开' : '标准未公开'}）
                  </button>
                ))}
              </div>
            )}
          </section>

          {/* 2. F10 教师工作区 */}
          {teacherClasses.length > 0 && (
            <section className="panel" data-teaching-section="f10-teacher">
              <h2>教师端 · 发布练习与标准标注</h2>
              <div className="form-grid">
                <label>
                  目标班级
                  <select value={formClassId} onChange={(e) => setFormClassId(e.target.value)}>
                    {teacherClasses.map((c) => (
                      <option key={c.groupId} value={c.groupId}>
                        {c.name}（{c.groupId}）
                      </option>
                    ))}
                  </select>
                </label>
                <label>
                  练习标题
                  <input
                    value={formReleaseTitle}
                    onChange={(e) => setFormReleaseTitle(e.target.value)}
                  />
                </label>
                <label>
                  标准集标题（standardSetId / sRev）
                  <input value={formStdTitle} onChange={(e) => setFormStdTitle(e.target.value)} />
                </label>
                <label>
                  题目要求提示
                  <input value={formPrompt} onChange={(e) => setFormPrompt(e.target.value)} />
                </label>
                <label>
                  标注范围
                  <select
                    value={formAnnotationScope}
                    onChange={(e) =>
                      setFormAnnotationScope(
                        e.target.value as 'ELEMENTS_ONLY' | 'ELEMENTS_AND_RELATIONS',
                      )
                    }
                  >
                    <option value="ELEMENTS_AND_RELATIONS">要素 + 关系</option>
                    <option value="ELEMENTS_ONLY">仅标要素</option>
                  </select>
                </label>
                <label>
                  提交次数策略
                  <select
                    value={formAttemptPolicy}
                    onChange={(e) => {
                      const next = e.target.value as 'SINGLE' | 'MULTI_BEST' | 'MULTI_LATEST'
                      setFormAttemptPolicy(next)
                      setMultiLatestConfirmed(false)
                      if (next === 'SINGLE') setFormMaxAttempts('1')
                      else if (formMaxAttempts === '1') setFormMaxAttempts('3')
                    }}
                  >
                    <option value="SINGLE">仅一次</option>
                    <option value="MULTI_BEST">多次取最高</option>
                    <option value="MULTI_LATEST">多次取最后一次</option>
                  </select>
                </label>
                <label>
                  最大提交次数
                  <input
                    type="number"
                    min={1}
                    max={10}
                    disabled={formAttemptPolicy === 'SINGLE'}
                    value={formMaxAttempts}
                    onChange={(e) => setFormMaxAttempts(e.target.value)}
                  />
                </label>
                <label>
                  截止时间（可选，UTC ISO-8601 Z）
                  <input
                    placeholder="2026-12-31T23:59:59Z"
                    value={formDeadlineAt}
                    onChange={(e) => setFormDeadlineAt(e.target.value)}
                  />
                </label>
              </div>
              {formAttemptPolicy === 'MULTI_LATEST' && (
                <label
                  style={{ display: 'flex', alignItems: 'center', gap: 6, marginTop: 8, color: '#9a3412' }}
                >
                  <input
                    type="checkbox"
                    checked={multiLatestConfirmed}
                    onChange={(e) => setMultiLatestConfirmed(e.target.checked)}
                  />
                  学生后续提交可能覆盖掉更好的版本，我已知晓并确认采用「多次取最后一次」
                </label>
              )}
              <label style={{ display: 'block', marginTop: 10 }}>
                裁判理由文本
                <textarea
                  rows={3}
                  style={{ width: '100%' }}
                  value={formReasoning}
                  onChange={(e) => setFormReasoning(e.target.value)}
                />
              </label>
              <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, marginTop: 8 }}>
                <input
                  type="checkbox"
                  checked={formPublishStdNow}
                  onChange={(e) => setFormPublishStdNow(e.target.checked)}
                />
                发布练习时立即公开标准标注（不勾选则仅教师可见，可稍后一键公开）
              </label>
              <div className="btn-row" style={{ marginTop: 10 }}>
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={submitting}
                  onClick={() => void handlePublishPracticeAndStandard()}
                >
                  {submitting ? '提交中…' : '创建标准集并发布本班练习'}
                </button>
              </div>

              {standardSets.length > 0 && (
                <div style={{ marginTop: 16 }}>
                  <h3>本班标准集管理</h3>
                  <ul>
                    {standardSets.map((s) => (
                      <li key={s.standardSetId} style={{ marginBottom: 6 }}>
                        <strong>{s.title}</strong>（<code>{s.standardSetId}</code> /{' '}
                        {s.standards.map((x) => x.sRev).join(', ')}） ·{' '}
                        {s.published ? '已公开' : '未公开'}{' '}
                        {!s.published && (
                          <button
                            type="button"
                            className="btn btn-secondary"
                            disabled={submitting}
                            onClick={() => void handlePublishStandard(s)}
                          >
                            公开标准标注
                          </button>
                        )}
                      </li>
                    ))}
                  </ul>
                </div>
              )}

              {selectedRelease && isTeacherForSelected && (
                <div style={{ marginTop: 16 }}>
                  <h3>当前练习固定受众与已提交汇总（{selectedRelease.releaseId}）</h3>
                  {teacherSummary && (
                    <p className="hint">
                      应交分母 {teacherSummary.assignedCount} 人 · 已领取 {teacherSummary.claimedCount} 人 ·
                      已提交 {teacherSummary.submittedCount} 人 · 未提交 {teacherSummary.unsubmittedCount} 人（未提交草稿仅学生本人可见）
                    </p>
                  )}
                  {!teacherSummary || teacherSummary.assignments.length === 0 ? (
                    <p className="hint">当前班级发布快照无有效受众学生。</p>
                  ) : (
                    <ul>
                      {teacherSummary.assignments.map((a) => (
                        <li key={a.studentId}>
                          学生 <code>{a.studentId}</code> ·{' '}
                          {a.submitted
                            ? `已提交锁定（共 ${a.submittedAttemptCount ?? a.attempts.length} 次，最近提交 ${a.latestSubmittedAt}）`
                            : a.claimed
                              ? '已领取未提交（草稿私有）'
                              : '未领取（未提交）'}
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
              )}
            </section>
          )}

          {/* 3. F11 学生工作区 */}
          {selectedRelease && isStudentForSelected && (
            <section className="panel" data-teaching-section="f11-student">
              <h2>学生端 · 领取与作答（{selectedRelease.title}）</h2>
              {selectedRelease.questions[0] && (
                <div style={{ marginBottom: 12 }}>
                  <p className="hint">
                    题目要求：{selectedRelease.questions[0].prompt || '按指南 15 码字典完成要素与关系标注'}
                  </p>
                  <pre className="reasoning-box" style={{ whiteSpace: 'pre-wrap' }}>
                    {selectedRelease.questions[0].reasoningText}
                  </pre>
                  <details className="json-details"><summary>文本坐标详情</summary>
                    长度：{selectedRelease.questions[0].reasoningText.length} UTF-16 代码单元（坐标基准：
                    <code>REASONING_LOCAL</code>）
                  </details>
                </div>
              )}

              {studentNotInAudience ? (
                <p className="hint" data-teaching-notice="not-in-audience">
                  你不在本次练习的发布受众名单内，不可领取或作答。
                </p>
              ) : !activeAttempt ? (
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={submitting}
                  onClick={() => void handleClaimAndOpen()}
                >
                  {myAssignment ? '开通本人作答草稿' : '领取练习并开始作答'}
                </button>
              ) : (
                <div>
                  <p>
                    第 {activeAttempt.ordinal} 次作答 · <strong>{activeAttempt.locked ? '已提交锁定（只读）' : '草稿可编辑'}</strong>
                  </p>
                  <details className="json-details"><summary>技术详情</summary>
                    作答编号 {activeAttempt.attemptId} · ETag {activeAttempt.etag}
                  </details>

                  {!activeAttempt.locked && (
                    <div style={{ marginTop: 10 }}>
                      <div className="btn-row">
                        <label>
                          start16
                          <input
                            style={{ width: 64, marginLeft: 4 }}
                            value={newStart16}
                            onChange={(e) => setNewStart16(e.target.value)}
                          />
                        </label>
                        <label>
                          end16
                          <input
                            style={{ width: 64, marginLeft: 4 }}
                            value={newEnd16}
                            onChange={(e) => setNewEnd16(e.target.value)}
                          />
                        </label>
                        <label>
                          类型（15 码）
                          <select
                            style={{ marginLeft: 4 }}
                            value={newTypeCode}
                            onChange={(e) => setNewTypeCode(e.target.value)}
                          >
                            {LABEL_DICTIONARY.labels.map((l) => (
                              <option key={l.code} value={l.code}>
                                {l.code} · {l.nameZh}
                              </option>
                            ))}
                          </select>
                        </label>
                        <button
                          type="button"
                          className="btn btn-secondary"
                          disabled={submitting}
                          onClick={handleAddDraftElement}
                        >
                          添加要素
                        </button>
                      </div>

                      {selectedRelease.annotationScope === 'ELEMENTS_ONLY' ? (
                        <p className="hint" style={{ marginTop: 8 }}>
                          本练习仅要求标注要素。
                        </p>
                      ) : (
                        propositionDraftElements.length >= 2 && (
                          <div className="btn-row" style={{ marginTop: 8 }}>
                            <select
                              aria-label="关系类型"
                              value={newRelKind}
                              onChange={(e) => {
                                setNewRelKind(e.target.value as PracticeRelation['kind'])
                                setNewRelSrc('')
                                setNewRelDst('')
                              }}
                            >
                              <option value="S">S（支持）</option>
                              <option value="A">A（反对）</option>
                              <option value="J">J（组合）</option>
                              <option value="M">M（匹配）</option>
                              <option value="I">I（同一）</option>
                            </select>
                            <select aria-label="关系起点" value={newRelSrc} onChange={(e) => setNewRelSrc(e.target.value)}>
                              <option value="">选择起点</option>
                              {sources.map(o => <option key={keyOf(o)} value={keyOf(o)}>{o.label}</option>)}
                            </select>
                            <select aria-label="关系终点" value={newRelDst} onChange={(e) => setNewRelDst(e.target.value)}>
                              <option value="">选择终点</option>
                              {targets.map(o => <option key={keyOf(o)} value={keyOf(o)}>{o.label}</option>)}
                            </select>
                            <button
                              type="button"
                              className="btn btn-secondary"
                              disabled={submitting}
                              onClick={handleAddDraftRelation}
                            >
                              添加关系
                            </button>
                            <small className="hint">嵌套关系请先添加内层关系，再在允许的起点或终点选择带 # 的关系。</small>
                          </div>
                        )
                      )}
                    </div>
                  )}

                  <div style={{ marginTop: 10 }}>
                    <h4>本人作答要素（{draftElements.length}）</h4>
                    <ul>
                      {draftElements.map((el) => (
                        <li key={el.elementId}>
                          <code>p{el.displayNo}</code> [{el.start16}, {el.end16}) <strong>{el.typeCode}</strong>：
                          {el.quote ?? selectedRelease.questions[0]?.reasoningText.slice(el.start16, el.end16)}
                        </li>
                      ))}
                    </ul>
                    {draftRelations.length > 0 && (
                      <>
                        <h4>本人作答关系（{draftRelations.length}）</h4>
                        <ul>
                          {draftRelations.map((r) => (
                            <li key={r.relationId}>
                              <code>{r.relationId}</code>：{r.expression}
                            </li>
                          ))}
                        </ul>
                      </>
                    )}
                  </div>

                  {!activeAttempt.locked && (
                    <div style={{ marginTop: 12 }}>
                      {draftDirty && <p className="hint">提交时会先保存当前作答。</p>}
                      <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, marginBottom: 8 }}>
                        <input
                          type="checkbox"
                          disabled={submitting}
                          checked={submitChanceConfirmed}
                          onChange={(e) => setSubmitChanceConfirmed(e.target.checked)}
                        />
                        提交后将消耗一次机会且本次作答将被锁定，不可再修改
                      </label>
                      <div className="btn-row">
                        <button
                          type="button"
                          className="btn btn-secondary"
                          disabled={submitting || draftElements.length === 0}
                          onClick={() => void handleSaveDraft()}
                        >
                          保存作答草稿
                        </button>
                        <button
                          type="button"
                          className="btn btn-primary"
                          disabled={submitting || draftElements.length === 0 || !submitChanceConfirmed}
                          onClick={() => void handleSubmitAttempt()}
                        >
                          提交并锁定作答
                        </button>
                      </div>
                    </div>
                  )}
                </div>
              )}

              {selectedRelease.standardSetId && (
                <div style={{ marginTop: 16 }}>
                  <button
                    type="button"
                    className="btn btn-secondary"
                    onClick={() => void handleLoadStandard(selectedRelease.standardSetId!)}
                  >
                    查看标准标注（
                    {selectedRelease.standardReadable
                      ? '已公开且本人已提交，可只读对照'
                      : !selectedRelease.standardPublic
                        ? '未公开将拒绝'
                        : '须先提交本人作答后方可查看'}
                    ）
                  </button>
                  {viewedStandard && viewedStandard.standardSetId === selectedRelease.standardSetId && (
                    <div style={{ marginTop: 8 }} data-teaching-section="published-standard">
                      <h4>
                        已公开标准：{viewedStandard.title}（<code>{viewedStandard.standardSetId}</code>）
                      </h4>
                      {viewedStandard.standards.map((s) => (
                        <div key={s.sRev}>
                          <p className="hint">
                            标准版本 <code>{s.sRev}</code> · 要素 {s.elements.length} 条 · 关系 {s.relations.length} 条
                          </p>
                          <ul>
                            {s.elements.map((e) => (
                              <li key={e.elementId}>
                                <code>p{e.displayNo}</code> [{e.start16}, {e.end16}) <strong>{e.typeCode}</strong>：{e.quote}
                              </li>
                            ))}
                          </ul>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              )}
            </section>
          )}
        </>
      )}
    </div>
    {renderResults({
      selectedReleaseId,
      onSelectRelease: selectRelease,
      switchingDisabled: submitting || loading,
      resultsRevision,
    })}
    </>
  )
}
