import { SuccessNotice, ActionFeedback, useActionTarget } from '../platform/ActionFeedback'
import { ActionHint, DraftActions } from '../platform/ActionHint'
import { elementGroup } from '../../elementGroup'
import { PracticeGraph } from './PracticeGraph'
import { type ReactNode, useCallback, useEffect, useId, useMemo, useRef, useState } from 'react'
import { ApiError, apiRequest, getActorId } from '../../api/client'
import { useUnsavedChanges } from '../../router'
import { useActorId } from '../../api/useActor'

import { ErrorNotice, LoadingLine, PageHeader } from '../platform/ui'
import { confirmAction } from '../platform/confirm'
import { LABEL_DICTIONARY } from './inputLogic'
import { PracticeAnnotationEditor, overlappingElements, type PracticeElement, type PracticeRelation } from './PracticeAnnotationEditor'
import { formatLocalDateTimeLabel, fromLocalDateTimeValue } from '../platform/time'
import {
  elementQuote,
  nextAttemptPolicy,
  relationReadable,
  resolveMaxAttempts,
  typeLabel,
  type AttemptPolicy,
} from './teachingPracticeLogic'
import './input.css'

type VisibleClass = {
  groupId: string
  name: string
  teacherId: string
  roleInClass: 'TEACHER' | 'STUDENT'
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
  { elementId: 'p_1', displayNo: 1, start16: 0, end16: 21, typeCode: 'IS' },
  { elementId: 'p_2', displayNo: 2, start16: 21, end16: 33, typeCode: 'SF' },
  { elementId: 'p_3', displayNo: 3, start16: 33, end16: 50, typeCode: 'SF' },
  { elementId: 'p_4', displayNo: 4, start16: 50, end16: 66, typeCode: 'SM' },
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


type PracticeProps = {
  renderResults: (selection: {
    selectedReleaseId: string
    classes: VisibleClass[]
    releases: ReleaseView[]
    onRefresh: () => void
    loading: boolean
    standardPanel?: ReactNode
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
  const actionTarget = useActionTarget()
  const [error, setError] = useState<unknown>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [classes, setClasses] = useState<VisibleClass[]>([])
  const [releases, setReleases] = useState<ReleaseView[]>([])
  const [standardSets, setStandardSets] = useState<StandardSetView[]>([])
  const releaseKey = 'teaching.selected.' + actorId
  const [selectedReleaseId, setSelectedReleaseId] = useState(() => {
    try { return sessionStorage.getItem(releaseKey) ?? '' } catch { return '' }
  })
  useEffect(() => {
    if (!selectedReleaseId) return
    try { sessionStorage.setItem(releaseKey, selectedReleaseId) } catch { /* Private browsing may block storage. */ }
  }, [selectedReleaseId, releaseKey])
  const catalogRequest = useRef(0)
  const catalog = useRef<HTMLElement>(null)
  const workbench = useRef<HTMLElement>(null)
  const [catalogError, setCatalogError] = useState<unknown>(null)
  const [composing, setComposing] = useState(false)
  const [formChanged, setFormChanged] = useState(false)
  const [standardText, setStandardText] = useState(DEMO_REASONING_TEXT)
  const [standardElements, setStandardElements] = useState(DEMO_DEFAULT_ELEMENTS)
  const [standardRelations, setStandardRelations] = useState(DEMO_DEFAULT_RELATIONS)

  // F10 教师表单状态
  const [formClassId, setFormClassId] = useState<string>('CLASS_A')
  const [formReleaseTitle, setFormReleaseTitle] = useState<string>('劳务合同论证课堂练习')
  const [formStdTitle, setFormStdTitle] = useState<string>('劳务合同权威标准标注')
  const [formReasoning, setFormReasoning] = useState<string>(DEMO_REASONING_TEXT)
  const [formPrompt, setFormPrompt] = useState<string>('')
  const [formPublishStdNow, setFormPublishStdNow] = useState<boolean>(false)
  const [formAnnotationScope, setFormAnnotationScope] = useState<
    'ELEMENTS_ONLY' | 'ELEMENTS_AND_RELATIONS'
  >('ELEMENTS_AND_RELATIONS')
  const [formAttemptPolicy, setFormAttemptPolicy] = useState<AttemptPolicy>('SINGLE')
  const [formMaxAttempts, setFormMaxAttempts] = useState<string>('1')
  const [formDeadlineAt, setFormDeadlineAt] = useState<string>('')
  const [multiLatestConfirmed, setMultiLatestConfirmed] = useState<boolean>(false)
  const latestConfirmRef = useRef<HTMLInputElement>(null)
  const publishHintId = useId()
  const [submitChanceConfirmed, setSubmitChanceConfirmed] = useState<boolean>(false)
  const submitHintId = useId()
  const [answerAction, setAnswerAction] = useState<'save' | 'submit' | ''>('')
  const [openingAssignment, setOpeningAssignment] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const [teacherSummary, setTeacherSummary] = useState<TeacherAssignmentsSummary | null>(null)

  // F11 学生工作区状态
  const [myAssignment, setMyAssignment] = useState<AssignmentView | null>(null)
  const [studentNotInAudience, setStudentNotInAudience] = useState<boolean>(false)
  const [activeAttempt, setActiveAttempt] = useState<AttemptView | null>(null)
  const [draftElements, setDraftElements] = useState<PracticeElement[]>([])
  const [draftDirty, setDraftDirty] = useState(false)
  const [draftRelations, setDraftRelations] = useState<PracticeRelation[]>([])

  const [viewedStandard, setViewedStandard] = useState<StandardSetView | null>(null)

  useUnsavedChanges(
    formChanged || (draftDirty && !!activeAttempt && !activeAttempt.locked),
    formChanged ? '本次练习尚未发布，离开将丢失题目与标准标注。' : '当前作答还没有保存。离开后会丢失本次修改，你可以继续编辑并保存草稿。',
    useCallback(() => getActorId() === actorId, [actorId]),
  )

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
  const currentQuestion = selectedRelease?.questions[0] ?? null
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
    const request = ++catalogRequest.current
    setCatalogError(null)
    setLoading(true)
    try {
      const [clsRes, relRes, stdRes] = await Promise.all([
        apiRequest<{ classes: VisibleClass[] }>('teaching/classes'),
        apiRequest<{ releases: ReleaseView[] }>('teaching/releases'),
        apiRequest<{ standardSets: StandardSetView[] }>('teaching/standard-sets'),
      ])
      if (request !== catalogRequest.current || getActorId() !== reqActor) return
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
      if (request !== catalogRequest.current || getActorId() !== reqActor) return
      setCatalogError(err)
    } finally {
      if (request === catalogRequest.current && getActorId() === reqActor) {
        setLoading(false)
      }
    }
  }, [actorId])

  useEffect(() => {
    void loadAll()
  }, [loadAll])

  // Results and the editor share one release catalog. A metadata refresh must
  // not replace a student's in-progress answer or clear their confirmation.
  const refreshResults = useCallback(() => {
    if (submitting) return
    void loadAll()
    setResultsRevision(v => v + 1)
  }, [loadAll, submitting])
  const summaryRevision = isTeacherForSelected ? resultsRevision : 0
  const releaseId = selectedRelease?.releaseId
  const questionId = currentQuestion?.questionId

  // 加载选中练习的本人布置（学生）或全班布置汇总（教师）
  useEffect(() => {
    setOpeningAssignment(isStudentForSelected)
    setTeacherSummary(null)
    setSubmitChanceConfirmed(false)
    setDraftDirty(false)
    setMyAssignment(null)
    setActiveAttempt(null)
    setDraftElements([])
    setDraftRelations([])
    if (!actorId || !releaseId) {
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
        `teaching/releases/${encodeURIComponent(releaseId)}/assignments`,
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
        `teaching/releases/${encodeURIComponent(releaseId)}/assignments/me`,
      )
        .then((res) => {
          if (!active || getActorId() !== reqActor) return
          setStudentNotInAudience(false)
          const asgn = res.claimed ? res.assignment : null
          setMyAssignment(asgn)
          const latest = asgn?.attempts?.[asgn.attempts.length - 1] ?? null
          setActiveAttempt(latest)
          const qId = questionId ?? 'q_1'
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
        .finally(() => {
          if (active && getActorId() === reqActor) setOpeningAssignment(false)
        })
    }
    return () => {
      active = false
    }
  }, [actorId, releaseId, questionId, summaryRevision, isTeacherForSelected, isStudentForSelected])

  const targetStandard = selectedRelease && isTeacherForSelected
    ? standardSets.find(s => s.classId === selectedRelease.classId && s.standardSetId === selectedRelease.standardSetId)
    : undefined
  const managingAsTeacher = teacherClasses.length > 0 && !composing
  const otherStandards = targetStandard ? standardSets.filter(s => s !== targetStandard) : standardSets
  const textChanged = formReasoning.trim() !== standardText
  const elementsOnly = formAnnotationScope === 'ELEMENTS_ONLY'
  const standardOverlaps = useMemo(() => overlappingElements(standardElements).size > 0, [standardElements])
  const defaultPrompt = elementsOnly ? '请依据指南 v1.2 标出争议焦点、事实与规范。' : '请依据指南 v1.2 标出争议焦点、事实、规范与支持关系。'
  const deadlineAt = fromLocalDateTimeValue(formDeadlineAt)
  const latestPolicyHint = '请确认按最后一次提交计分'
  function publishIssue() {
    if (!formClassId) return '请先选择班级'
    if (!formReasoning.trim()) return '请先填写裁判理由'
    if (textChanged) return '原文已更改，请更新标准标注'
    if (!standardElements.length) return '请至少添加一个标准要素'
    if (standardOverlaps) return '请先处理标准标注中的重叠要素'
    if (formDeadlineAt && (!deadlineAt || Date.parse(deadlineAt) <= Date.now())) return '请选择晚于当前时间的截止时间'
    const cap = Number(formMaxAttempts)
    if (formAttemptPolicy !== 'SINGLE' && (!Number.isInteger(cap) || cap < 1 || cap > 10)) return '提交次数需为 1 至 10 的整数'
    if (formAttemptPolicy === 'MULTI_LATEST' && !multiLatestConfirmed) return latestPolicyHint
    return ''
  }
  const publishBlock = composing ? publishIssue() : ''

  function focusLatestPolicy() {
    const checkbox = latestConfirmRef.current
    checkbox?.scrollIntoView({ block: 'center', behavior: 'instant' })
    checkbox?.focus({ preventScroll: true })
  }

  function editForm() {
    setFormChanged(true)
    setNotice(null)
    setError(null)
  }

  function useNewSource() {
    const text = formReasoning.trim()
    if (!text || text === standardText) return
    editForm()
    setFormReasoning(text)
    setStandardText(text)
    setStandardElements([])
    setStandardRelations([])
  }

  async function handlePublishPracticeAndStandard() {
    const issue = publishIssue()
    if (submitting || issue) {
      if (issue) setError(new Error(issue))
      return
    }
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      const text = standardText
      const validElems = standardElements
      const validRels = elementsOnly ? [] : standardRelations
      const suffix = Date.now().toString(36)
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
          maxAttempts: resolveMaxAttempts(formAttemptPolicy, formMaxAttempts),
          annotationScope: formAnnotationScope,
          deadlineAt: deadlineAt || null,
          questions: [
            {
              questionId: 'q_1',
              title: formReleaseTitle.trim() || '案例题目',
              docId: `doc_${suffix}`,
              dRev: 'dRev-1',
              prompt: formPrompt.trim() || defaultPrompt,
              reasoningRange: { start16: 0, end16: text.length },
              reasoningText: text,
            },
          ],
        },
      })

      setFormChanged(false)
      setComposing(false)
      const attemptPolicyLabel =
        formAttemptPolicy === 'SINGLE'
          ? '仅一次'
          : `${formAttemptPolicy === 'MULTI_BEST' ? '多次取最高' : '多次取最后一次'}（最多 ${resolveMaxAttempts(formAttemptPolicy, formMaxAttempts)} 次）`
      setNotice(`已发布《${formReleaseTitle.trim() || '课堂论证练习'}》（提交次数：${attemptPolicyLabel}）。${formPublishStdNow ? '学生提交后可查看标准标注。' : '标准标注暂未公开。'}`)
      await loadAll()
      setSelectedReleaseId(releaseId)
      setResultsRevision(v => v + 1)
      // Publishing replaces the long composer with the class summary.
      // Restore the user's place instead of leaving them in the learning library.
      requestAnimationFrame(() => catalog.current?.scrollIntoView({ block: 'start', behavior: 'instant' }))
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
      setNotice(`已公开《${std.title}》，已提交作答的学生可查看标准标注。`)
      await loadAll()
      setResultsRevision(v => v + 1)
    } catch (err) {
      setError(err)
    } finally {
      setSubmitting(false)
    }
  }

  async function handleClaimAndOpen() {
    if (!releaseId || !selectedRelease || submitting || openingAssignment || deadlinePassed) return
    const retry = !!activeAttempt?.locked
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      const claimRes = myAssignment?.assignmentId && myAssignment.claimed !== false ? myAssignment : await apiRequest<AssignmentView>(
        `teaching/releases/${encodeURIComponent(releaseId)}/assignments/claim`,
        { method: 'POST', autoIdempotency: true, body: {} },
      )
      if (getActorId() !== actorId) return
      setMyAssignment(claimRes)
      const attRes = await apiRequest<AttemptView>(
        `teaching/assignments/${encodeURIComponent(claimRes.assignmentId ?? '')}/attempts`,
        { method: 'POST', autoIdempotency: true, body: {} },
      )
      if (getActorId() !== actorId) return
      if (attRes.studentId !== actorId || attRes.releaseId !== selectedRelease.releaseId ||
          attRes.assignmentId !== claimRes.assignmentId || attRes.locked || !attRes.draft) {
        throw new Error('无法确认作答草稿，请刷新后重试。')
      }
      // Opening an existing attempt may return a draft saved in another tab.
      const answer = attRes.answers[selectedRelease.questions[0]?.questionId ?? 'q_1']
      setDraftElements(answer?.elements ?? [])
      setDraftRelations(answer?.relations ?? [])
      setDraftDirty(false)
      setSubmitChanceConfirmed(false)
      setActiveAttempt(attRes)
      requestAnimationFrame(() => workbench.current?.scrollIntoView({ block: 'start', behavior: 'instant' }))
      setNotice(retry ? '已开始第 ' + attRes.ordinal + ' 次作答，上一次提交仍保留。' : '练习已领取，可以开始作答。')
    } catch (err) {
      setError(err)
    } finally {
      setSubmitting(false)
    }
  }

  const reasoningText = selectedRelease?.questions[0]?.reasoningText ?? ''
  const canAnnotate = !!activeAttempt && !activeAttempt.locked && !studentNotInAudience
  const hasOverlaps = useMemo(() => overlappingElements(draftElements).size > 0, [draftElements])

  function markAnswerChanged() {
    setNotice(null)
    setError(null)
    setSubmitChanceConfirmed(false)
    setDraftDirty(true)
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
    if (getActorId() !== actorId || saved.attemptId !== attempt.attemptId || saved.studentId !== actorId ||
        saved.releaseId !== release.releaseId || !saved.draft || saved.locked || !saved.answers?.[qId] ||
        !saved.etag || saved.etag === attempt.etag) throw new Error('未能确认保存结果，请核对草稿后再提交。')
    setActiveAttempt(saved)
    setDraftDirty(false)
    return saved
  }

  async function handleSaveDraft() {
    if (!canSaveDraft) return
    if (!selectedRelease || !activeAttempt || activeAttempt.releaseId !== selectedRelease.releaseId) return
    setAnswerAction('save')
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      await persistDraft(activeAttempt, selectedRelease)
      setNotice('作答草稿已保存。')
    } catch (err) {
      setError(err)
    } finally {
      setAnswerAction('')
      setSubmitting(false)
    }
  }

  async function handleSubmitAttempt() {
    if (!canConfirmAnswer) return
    if (!selectedRelease || !activeAttempt || activeAttempt.locked || !submitChanceConfirmed ||
        activeAttempt.releaseId !== selectedRelease.releaseId) return
    setAnswerAction('submit')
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
      setNotice('提交成功，本次作答已锁定。')
      await loadAll()
    } catch (err) {
      setError(err)
    } finally {
      setAnswerAction('')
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

  async function selectRelease(id: string) {
    if (submitting || loading || id === selectedReleaseId) return
    if (draftDirty && !(await confirmAction('切换练习会丢失未保存的作答。确定切换吗？', {
      title: '切换练习',
      confirmLabel: '放弃作答并切换',
      cancelLabel: '继续作答',
      danger: true,
    }))) return
    setError(null)
    setNotice(null)
    setViewedStandard(null)
    setActiveAttempt(null)
    setMyAssignment(null)
    setSelectedReleaseId(id)
  }


  const deadlinePassed = !!selectedRelease?.deadlineAt && Date.parse(selectedRelease.deadlineAt) <= Date.now()
  const canConfirmAnswer = canAnnotate && !submitting && !deadlinePassed && !openingAssignment && !hasOverlaps && draftElements.length > 0
  const canSaveDraft = canConfirmAnswer && draftDirty
  const canRepeat = activeAttempt?.locked && selectedRelease && selectedRelease.attemptPolicy !== 'SINGLE'
    && activeAttempt.ordinal < (selectedRelease.maxAttempts ?? 1)
    && (!selectedRelease.deadlineAt || Date.parse(selectedRelease.deadlineAt) > Date.now())
  function answerHint() {
    if (answerAction === 'save') return '正在保存草稿…'
    if (answerAction === 'submit') return '正在提交作答…'
    if (deadlinePassed) return '已过截止时间，无法提交'
    if (hasOverlaps) return '请先处理重叠要素'
    if (!draftElements.length) return '请先添加要素'
    if (!submitChanceConfirmed) return '请先勾选确认框'
    if (error) return '请检查操作失败提示'
    return draftDirty ? '提交时会先保存草稿' : '已核对，可以提交'
  }
  const showStandardRelations = selectedRelease?.annotationScope !== 'ELEMENTS_ONLY'
  const standardStateLabel = selectedRelease?.standardReadable
    ? '只读对照'
    : !selectedRelease?.standardPublic
      ? '等待教师公开'
      : '等待提交作答'
  const standardStateNote = selectedRelease?.standardReadable
    ? showStandardRelations ? '可查看标准要素和关系。' : '可查看标准要素。'
    : !selectedRelease?.standardPublic
      ? selectedRelease?.studentSubmitted ? '作答已提交，公开后可查看。' : '需教师公开且本人提交后才能查看。'
      : '标准已公开，请先提交本次作答。'

  const standardPanel = selectedRelease && isStudentForSelected && !studentNotInAudience && selectedRelease.standardSetId && (
    <>
      <div className="tp-standard-row" data-state={selectedRelease.standardReadable ? 'ready' : selectedRelease.standardPublic ? 'attention' : 'readonly'}>
        <svg
          className="tp-lock"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="2"
          strokeLinecap="round"
          strokeLinejoin="round"
          aria-hidden="true"
        >
          <rect x="5" y="11" width="14" height="9" rx="2" />
          <path d={selectedRelease.standardReadable ? "M8 11V7a4 4 0 0 1 8 0" : "M8 11V8a4 4 0 0 1 8 0v3"} />
        </svg>
        <strong>标准标注 · {standardStateLabel}</strong>
        <span className="tp-standard-txt">{standardStateNote}</span>
        {selectedRelease.standardReadable && (
          <button
            type="button"
            className="tp-standard-btn"
            onClickCapture={actionTarget.capture} onClick={() => void handleLoadStandard(selectedRelease.standardSetId!)}
          >
            {viewedStandard?.standardSetId === selectedRelease.standardSetId
              ? '重新载入标准标注'
              : '查看标准标注 →'}
          </button>
        )}
      </div>
      {selectedRelease.standardReadable && viewedStandard && viewedStandard.standardSetId === selectedRelease.standardSetId && (
        <div className="tp-standard-view" data-teaching-section="published-standard">
          <h4>{viewedStandard.title}</h4>
          {viewedStandard.standards.map((s) => (
            <div key={s.sRev}>
              {showStandardRelations && s.relations.length > 0 && <div className="tp-live-graph">
                <h5>标准关系图</h5>
                <PracticeGraph
                  points={s.elements.map(e => ({id:e.elementId, seq:e.displayNo, type:e.typeCode, text:elementQuote(e, reasoningText)}))}
                  rows={s.relations.map(r => ({ ...r, expression:r.expression || '#' + r.seq }))} />
              </div>}
              <h5>标准要素（{s.elements.length}）</h5>
              <ul className="tp-item-list">
                {s.elements.map((e) => (
                  <li key={e.elementId} className="tp-item">
                    <div className="tp-item-head">
                      <span className="tp-tag">p{e.displayNo}</span>
                      <strong data-element={elementGroup(e.typeCode)}>{typeLabel(e.typeCode, LABEL_DICTIONARY.labels)}</strong>
                      <code className="tp-range">
                        [{e.start16}, {e.end16})
                      </code>
                    </div>
                    <p className="tp-quote">「{elementQuote(e, reasoningText)}」</p>
                  </li>
                ))}
              </ul>
              {showStandardRelations && <h5>标准关系（{s.relations.length}）</h5>}
              {showStandardRelations && (s.relations.length === 0 ? (
                <p className="tp-hint">该标准未标注关系。</p>
              ) : (
                <ul className="tp-item-list">
                  {s.relations.map((r) => (
                    <li key={r.relationId} className="tp-item tp-relation-item">
                      <div className="tp-item-head">
                        <span className="tp-tag" data-relation={r.kind}>{r.relationId}</span>
                        <strong>
                          {r.kind} · {r.expression}
                        </strong>
                      </div>
                      <p className="tp-quote">
                        {relationReadable(r, s.elements, s.relations, reasoningText)}
                      </p>
                    </li>
                  ))}
                </ul>
              ))}
            </div>
          ))}
        </div>
      )}
    </>
  )

  return (
    <>
    <div className="page" data-teaching-page="f10-f11">
      {studentClasses.length && selectedRelease ? <h1 className="sr-only">教学支持 · 练习与作答</h1> :
        <PageHeader title={teacherClasses.length ? '教学支持 · 练习管理' : '教学支持 · 练习与作答'} />}

      {!actorId ? (
        <section className="panel">
          <p className="notice action-required">
            请先登录以查看班级和练习。
          </p>
        </section>
      ) : (
        <>
          {loading && !releases.length && <LoadingLine label="正在加载班级和练习…" />}
          <ErrorNotice inline error={catalogError} />
          {Boolean(error) && (
            <ActionFeedback target={actionTarget} error={error}>
              <ErrorNotice error={error} />
              {error instanceof ApiError && error.code === 'SCOPE_DENIED' && (
                <p className="hint">
                  提示：未公开标准暂不可查看、你不在本次发布受众名单内，或当前角色不具备该教学操作权限。
                </p>
              )}
            </ActionFeedback>
          )}
          {/* 已发布练习与待发布的题目分开显示。 */}
          <section className="tp-ctx-bar" ref={catalog} data-teaching-section="catalog">
            {releases.length > 0 && (
              <span className="tp-ctx-label">
                <i className="tp-slash" aria-hidden="true" />
                当前练习
              </span>
            )}
            {releases.length === 0 ? (
              <span className="tp-ctx-empty">
                {teacherClasses.length
                  ? '暂无已发布的练习'
                  : '尚无可领取的练习，可先进入学习中心。'}
              </span>
            ) : (
              <span className="tp-ctx-pick">
                <select
                  aria-label="当前练习"
                  value={selectedReleaseId}
                  disabled={submitting || loading || composing}
                  onChange={(e) => void selectRelease(e.target.value)}
                >
                  {releases.map((rel) => (
                    <option key={rel.releaseId} value={rel.releaseId}>
                      {rel.title}（{rel.classId}）
                    </option>
                  ))}
                </select>
              </span>
            )}
            <span className="tp-ctx-meta">
              {classes.length === 0
                ? '暂无，请联系任课教师确认班级分配'
                : classes
                    .map(
                      (c) =>
                        `${c.name}（${c.groupId} · ${c.roleInClass === 'TEACHER' ? '教师' : '学生'}）`,
                    )
                    .join('、')}
            </span>
            {selectedRelease && (
              <span
                className={
                  selectedRelease.standardPublic ? 'tp-chip tp-chip-sage' : 'tp-chip tp-chip-apricot'
                }
              >
                {selectedRelease.standardPublic ? '标准已公开' : '标准未公开'}
              </span>
            )}
            {teacherClasses.length > 0 && (
              <button className="btn btn-primary tp-new" disabled={submitting}
                aria-expanded={composing} onClick={() => {setComposing(!composing); setNotice(null); setError(null)}}>
                {composing ? '返回练习管理' : formChanged ? '继续编辑练习' : '新建练习'}
              </button>
            )}
            <button
              type="button"
              className="tp-ctx-link"
              onClick={() =>
                document
                  .querySelector<HTMLElement>('[data-teaching-section="f9-learning"]')
                  ?.focus()
              }
            >
              查阅图例与示例 ↓
            </button>
          </section>

          {/* 2. F10 教师工作区 */}
          {teacherClasses.length > 0 && composing && (
            <section className="panel tp-workspace tp-composer" data-teaching-section="f10-teacher">
              <div className="tp-ws-head">
                <h2 className="tp-ws-title">新建练习</h2>
                {formChanged ? <span className="tp-chip badge-attention" role="status">尚未发布，离开页面会丢失修改</span> :
                  <span className="tp-hint">先设置题目，再核对标准标注和公开方式。</span>}
              </div>
              <fieldset className="tp-publish-fields" disabled={submitting} onChange={editForm}>
                <div className="form-grid tp-release-fields">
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
                    标准集标题
                    <input value={formStdTitle} onChange={(e) => setFormStdTitle(e.target.value)} />
                  </label>
                  <label>
                    题目要求提示
                    <input placeholder={defaultPrompt} value={formPrompt} onChange={(e) => setFormPrompt(e.target.value)} />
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
                      value={formMaxAttempts}
                      onChange={(e) => {
                        const next = e.target.value
                        setFormMaxAttempts(next)
                        setMultiLatestConfirmed(false)
                        setFormAttemptPolicy((prev) => nextAttemptPolicy(prev, next))
                      }}
                    />
                    <span className="hint" style={{ display: 'block' }}>
                      {formAttemptPolicy === 'SINGLE'
                        ? '「仅一次」固定为 1；输入 2~10 会自动切换为「多次取最高」。'
                        : '允许范围 1~10 次；学生达到上限后不能再新建作答草稿。'}
                    </span>
                  </label>
                  <label>
                    截止时间（可选，{formatLocalDateTimeLabel()}）
                    <input
                      type="datetime-local"
                      value={formDeadlineAt}
                      onChange={(e) => setFormDeadlineAt(e.target.value)}
                    />
                  </label>
                </div>
                {formAttemptPolicy === 'MULTI_LATEST' && (
                  <label className="tp-lock-confirm tp-policy-confirm">
                    <input
                      type="checkbox"
                      ref={latestConfirmRef}
                      checked={multiLatestConfirmed}
                      onChange={(e) => setMultiLatestConfirmed(e.target.checked)}
                    />
                    <span>确认按最后一次提交计分，<b className="lock-warning">后一次成绩可能更低</b></span>
                  </label>
                )}
                <label className="tp-source-label">
                  裁判理由原文
                  <textarea rows={3} value={formReasoning} onChange={e => setFormReasoning(e.target.value)} />
                </label>
                {textChanged && <div className="btn-row">
                  <button type="button" className="btn btn-primary" disabled={!formReasoning.trim()}
                    onClick={useNewSource}>按新原文标注</button>
                  <button type="button" className="btn btn-secondary" onClick={() => setFormReasoning(standardText)}>还原原文</button>
                  <ActionHint>使用新原文将清空当前题目的标准要素和关系。</ActionHint>
                </div>}
              </fieldset>
              {!textChanged && <>
                <div className="tp-prompt-strip">
                  <span className="tp-prompt-tag">标准标注</span>
                  <p>{standardText === DEMO_REASONING_TEXT ? '已载入示例，' : ''}请按题目要求核对{elementsOnly ? '要素。' : '要素和关系图。'}发布后学生将按此标准进行比对。</p>
                </div>
                <PracticeAnnotationEditor
                  key={formAnnotationScope}
                  status="editing" standard
                  reasoningText={standardText}
                  scope={formAnnotationScope}
                  submitting={submitting}
                  draftElements={standardElements}
                  draftRelations={elementsOnly ? [] : standardRelations}
                  setDraftElements={setStandardElements}
                  setDraftRelations={setStandardRelations}
                  onEdited={() => { editForm(); if (elementsOnly) setStandardRelations([]) }}
                />
              </>}
              <div className="tp-action-bar">
                <label className="tp-lock-confirm">
                  <input type="checkbox" disabled={submitting} checked={formPublishStdNow}
                    onChange={e => { setFormPublishStdNow(e.target.checked); editForm() }} />
                  <span>发布时公开标准标注，学生提交后可查看</span>
                </label>
                <div className="btn-row tp-action-right">
                  {publishBlock && (
                    <ActionHint id={publishHintId}>
                      {publishBlock}
                      {publishBlock === latestPolicyHint && (
                        <button type="button" className="tp-hint-jump" onClick={focusLatestPolicy}>去确认</button>
                      )}
                    </ActionHint>
                  )}
                  <button type="button" className="btn btn-primary" disabled={submitting || !!publishBlock}
                    aria-describedby={publishBlock ? publishHintId : undefined}
                    onClickCapture={actionTarget.capture} onClick={() => void handlePublishPracticeAndStandard()}>
                    {submitting ? '发布中…' : '发布本班练习'}
                  </button>
                </div>
              </div>
            </section>
          )}
          {managingAsTeacher && !isStudentForSelected && (
            <SuccessNotice target={actionTarget}>{notice}</SuccessNotice>
          )}
          {managingAsTeacher && (isTeacherForSelected || otherStandards.length > 0) && (
            <section className="panel tp-teacher" data-teaching-section="f10-teacher">
              {selectedRelease && isTeacherForSelected && <>
                <header className="tp-teacher-summary">
                  <div>
                    <h2>{selectedRelease.title}</h2>
                    <p className="tp-hint">{selectedRelease.annotationScope === 'ELEMENTS_ONLY' ? '仅标要素' : '要素与关系'} · {
                      selectedRelease.attemptPolicy === 'MULTI_LATEST' ? '多次取最后一次' :
                      selectedRelease.attemptPolicy === 'MULTI_BEST' ? '多次取最高' : '仅一次'
                    }{selectedRelease.deadlineAt && ' · 截止于 ' + new Date(selectedRelease.deadlineAt).toLocaleString('zh-CN')}</p>
                  </div>
                  {targetStandard && <div className="btn-row">
                    <strong>{targetStandard.title}</strong>
                    {!targetStandard.published && <button type="button" className="btn btn-secondary" disabled={submitting}
                      onClickCapture={actionTarget.capture} onClick={() => void handlePublishStandard(targetStandard)}>公开标准标注</button>}
                  </div>}
                </header>
                {teacherSummary ? <>
                  <div className="tp-audience">
                    <span>应交 <b>{teacherSummary.assignedCount}</b> 人</span>
                    <span>已领取 <b>{teacherSummary.claimedCount}</b> 人</span>
                    <span>已提交 <b>{teacherSummary.submittedCount}</b> 人</span>
                    <span>未提交 <b>{teacherSummary.unsubmittedCount}</b> 人</span>
                  </div>
                  {teacherSummary.assignments.length > 0 ?
                    <ul className="tp-students" aria-label="本次练习提交情况">
                      {teacherSummary.assignments.map(a => <li key={a.studentId}>
                        <strong>{a.studentId}</strong>
                        <span className={'tp-chip ' + (a.submitted ? 'tp-chip-sage' : 'tp-chip-apricot')}>
                          {a.submitted ? '已提交 ' + (a.submittedAttemptCount ?? a.attempts.length) + ' 次' : a.claimed ? '已领取未提交' : '未领取'}
                        </span>
                        {a.latestSubmittedAt && <span className="tp-hint">最近提交于 {new Date(a.latestSubmittedAt).toLocaleString('zh-CN')}</span>}
                      </li>)}
                    </ul> : <p className="tp-hint">本次发布没有可作答的学生。</p>}
                </> : !error && <LoadingLine label="正在读取班级提交情况…" />}
              </>}
              {otherStandards.length > 0 &&
                <details className="tp-other-standards">
                  <summary>{targetStandard ? '其他标准集' : '标准集'}（{otherStandards.length}）</summary>
                  <ul className="tp-students">
                    {otherStandards.map(s => <li key={s.standardSetId}>
                      <strong>{s.title}</strong>
                      <span className="tp-hint">{s.classId} · {s.standardSetId}</span>
                      {s.published ? <span className="tp-chip tp-chip-sage">已公开</span> :
                        <button type="button" className="btn btn-secondary" disabled={submitting}
                          onClickCapture={actionTarget.capture} onClick={() => void handlePublishStandard(s)}>公开标准标注</button>}
                    </li>)}
                  </ul>
                </details>}
            </section>
          )}

          {/* 3. F11 学生作答工作台：左原文分句 / 右标注面板 / 底部清单与操作 */}
          {!composing && selectedRelease && isStudentForSelected && (
            <section className="panel tp-workspace" ref={workbench} data-teaching-section="f11-student">
              <div className="tp-ws-head">
                <h2 className="tp-ws-title">
                  <i className="tp-slash" aria-hidden="true" />
                  作答工作台
                </h2>
                {activeAttempt ? (
                  <>
                    <span className="tp-chip tp-chip-violet">第 {activeAttempt.ordinal} 次作答</span>
                    <span
                      className={activeAttempt.locked || deadlinePassed ? 'tp-chip tp-chip-locked' : draftDirty ? 'tp-chip badge-attention' : 'tp-chip tp-chip-sage'}
                      role="status"
                    >
                      {activeAttempt.locked ? '已提交锁定（只读）' : deadlinePassed ? '已截止（只读）' : draftDirty ? '草稿未保存' : draftElements.length ? '草稿已保存' : '草稿可编辑'}
                    </span>
                    {selectedRelease.deadlineAt && <span className="tp-hint">截止于 {new Date(selectedRelease.deadlineAt).toLocaleString('zh-CN')}</span>}
                    <details className="json-details tp-tech">
                      <summary>技术详情</summary>
                      作答编号 {activeAttempt.attemptId} · ETag {activeAttempt.etag}
                    </details>
                  </>
                ) : (
                  !studentNotInAudience && (
                    <span className={deadlinePassed ? 'tp-chip tp-chip-locked' : 'tp-chip tp-chip-apricot'}>
                      {openingAssignment ? '读取作答中…' : deadlinePassed ? '已截止' : myAssignment ? '已领取未作答' : '待领取'}
                    </span>
                  )
                )}
              </div>

              {currentQuestion && (
                <div className="tp-prompt-strip">
                  <span className="tp-prompt-tag">作答要求</span>
                  <p>{currentQuestion.prompt || '按指南 15 码字典完成要素与关系标注'}</p>
                </div>
              )}

              {studentNotInAudience ? (
                <p className="tp-ws-notice notice notice-readonly" data-teaching-notice="not-in-audience">
                  你不在本次练习的发布受众名单内，不可领取或作答。
                </p>
              ) : currentQuestion && !openingAssignment && (
                <PracticeAnnotationEditor
                  key={selectedRelease.releaseId + '/' + (activeAttempt?.attemptId ?? 'preview')}
                  reasoningText={reasoningText}
                  scope={selectedRelease.annotationScope}
                  status={activeAttempt?.locked ? 'locked' : deadlinePassed ? 'expired' : !activeAttempt ? 'preview' : 'editing'}
                  submitting={submitting}
                  claimed={!!myAssignment}
                  draftDirty={draftDirty}
                  draftElements={draftElements}
                  draftRelations={draftRelations}
                  setDraftElements={setDraftElements}
                  setDraftRelations={setDraftRelations}
                  onEdited={markAnswerChanged}
                  saveAction={
                    <div className="answer-actions tp-save-row">
                      <button type="button" className="btn tp-save"
                        disabled={!canSaveDraft}
                        onClickCapture={actionTarget.capture} onClick={() => void handleSaveDraft()}>
                        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinejoin="round" aria-hidden="true">
                          <path d="M5 3h11l5 5v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z M7 3v6h9V3 M7 21v-8h10v8"/>
                        </svg>
                        {answerAction === 'save' ? '保存中…' : '保存作答草稿'}
                      </button>
                    </div>
                  }
                />
              )}

              {!studentNotInAudience && !openingAssignment && !deadlinePassed &&
                (!activeAttempt ? (
                  <div className="tp-action-bar">
                    <p className="tp-action-note">
                      {myAssignment
                        ? '练习已领取，开始作答后可随时保存草稿。'
                        : '领取练习后可随时保存草稿，正式提交才会占用次数。'}
                    </p>
                    <div className="tp-action-right">
                      <button
                        type="button"
                        className="btn btn-primary tp-action-primary"
                        disabled={submitting}
                        onClickCapture={actionTarget.capture} onClick={() => void handleClaimAndOpen()}
                      >
                        {myAssignment ? '开始作答' : '领取练习并开始作答'}
                      </button>
                    </div>
                  </div>
                ) : !activeAttempt.locked ? (
                  <div className="tp-action-bar">
                    <label className="tp-lock-confirm">
                      <input
                        type="checkbox"
                        disabled={!canConfirmAnswer}
                        aria-describedby={submitHintId}
                        checked={submitChanceConfirmed}
                        onChange={(e) => setSubmitChanceConfirmed(e.target.checked)}
                      />
                      <span>
                        我已核对作答，提交将占用 1 次机会，<b className="lock-warning">本次作答不可再修改</b>
                      </span>
                    </label>
                    <DraftActions id={submitHintId} hint={answerHint()}
                      state={answerAction ? 'pending' : canConfirmAnswer && submitChanceConfirmed && !error ? 'ready' : 'attention'}>
                      <button type="button" className="btn btn-secondary tp-action-btn" disabled={!canSaveDraft}
                        onClickCapture={actionTarget.capture} onClick={() => void handleSaveDraft()}>
                        {answerAction === 'save' ? '保存中…' : '保存草稿'}
                      </button>
                      <button
                        type="button"
                        className="btn btn-primary tp-action-primary"
                        aria-describedby={submitHintId}
                        disabled={!canConfirmAnswer || !submitChanceConfirmed}
                        onClickCapture={actionTarget.capture} onClick={() => void handleSubmitAttempt()}
                      >
                        {answerAction === 'submit' ? '提交中…' : '提交并锁定作答'}
                      </button>
                    </DraftActions>
                  </div>
                ) : canRepeat ? (
                  <div className="tp-action-bar">
                    <span className="tp-action-note">还可作答 {(selectedRelease.maxAttempts ?? 1) - activeAttempt.ordinal} 次，
                      {selectedRelease.attemptPolicy === 'MULTI_LATEST' ? '以最后一次提交为准。' : '取最高成绩。'}</span>
                    <div className="tp-action-right">
                      <button type="button" className="btn btn-primary tp-action-primary" disabled={submitting}
                        onClickCapture={actionTarget.capture} onClick={() => void handleClaimAndOpen()}>
                        开始第 {activeAttempt.ordinal + 1} 次作答
                      </button>
                    </div>
                  </div>
                ) : null)}
              <SuccessNotice target={actionTarget}>{notice}</SuccessNotice>
            </section>
          )}
        </>
      )}
    </div>
    {!composing && (!actorId || selectedReleaseId) &&
      renderResults({ selectedReleaseId, resultsRevision, standardPanel, classes, releases, loading, onRefresh: refreshResults })}
    </>
  )
}
