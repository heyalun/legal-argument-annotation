import { DocumentFields, parseDocuments } from './DocumentFields'
import { GuidePicker } from './GuidePicker'
import { AdjudicatorPicker, AnnotatorPicker } from './ActorPickers'
import {
  forwardRef,
  useEffect,
  useImperativeHandle,
  useRef,
  useState,
  type FormEvent,
} from 'react'
import { getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { submitUpdateTask } from '../taskUpdate'
import { useReferenceOptions } from '../referenceOptions'
import { formatLocalDateTimeLabel, fromLocalDateTimeValue, toLocalDateTimeValue } from '../time'

const ALL_LABEL_CODES = [
  'IS',
  'AS',
  'SS',
  'JG',
  'JD',
  'Non-O',
  'SF',
  'GF',
  'SM',
  'SM-C',
  'GM-L',
  'GM-I',
  'GM-U',
  'GM-M',
  'GM-O',
]

type EditableRound = {
  annotatorIds?: string[]
  adjudicatorId?: string | null
  coAssignmentAcknowledged?: boolean
}

export type EditableTaskConfig = {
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
  rounds?: { proposition?: EditableRound; relation?: EditableRound }
  etag?: string
}

export type SaveDraftOutcome =
  | {
      kind: 'saved'
      missingForPublish: string[]
      etag?: string
      revision?: number
      hasUnsavedChanges: boolean
    }
  | { kind: 'invalid'; error: unknown }
  | { kind: 'error'; error: unknown }
  | { kind: 'stale' }

export type TaskConfigEditorHandle = {
  saveDraft: () => Promise<SaveDraftOutcome>
  isDirty: () => boolean
}

type DocumentEntry = {
  docId: string
  dRev: string
  title?: string
  caseNo?: string
}

function initialDocumentsText(documents: unknown[] | undefined): string {
  if (!documents || documents.length === 0) {
    return ''
  }
  const cleaned = documents.map((item) => {
    if (!item || typeof item !== 'object') {
      return item
    }
    const record = item as Record<string, unknown>
    const entry: Record<string, unknown> = { docId: record.docId, dRev: record.dRev }
    if (typeof record.title === 'string' && record.title) {
      entry.title = record.title
    }
    if (typeof record.caseNo === 'string' && record.caseNo) {
      entry.caseNo = record.caseNo
    }
    return entry
  })
  return JSON.stringify(cleaned, null, 2)
}

export const TaskConfigEditor = forwardRef<TaskConfigEditorHandle, {
  task: EditableTaskConfig
  onRequestSave: () => void
  onDirtyChange?: (dirty: boolean) => void
}>(function TaskConfigEditor({ task, onRequestSave, onDirtyChange }, ref) {
  const actorId = useActorId()
  const reference = useReferenceOptions()
  const [name, setName] = useState(task.name ?? '')
  const [description, setDescription] = useState(task.description ?? '')
  const [course, setCourse] = useState(task.course ?? '')
  const [guideRevisionId, setGuideRevisionId] = useState(task.guideRevisionId ?? '')
  const [deadlineAt, setDeadlineAt] = useState(() => toLocalDateTimeValue(task.deadlineAt))
  const [documentsText, setDocumentsText] = useState(() =>
    initialDocumentsText(task.documents),
  )
  const [enabledCodes, setEnabledCodes] = useState<string[]>(() =>
    task.enabledLabelCodes && task.enabledLabelCodes.length > 0
      ? task.enabledLabelCodes
      : ALL_LABEL_CODES,
  )
  const [cancelAck, setCancelAck] = useState(!!task.cancelRequiredSubclassAcknowledged)
  const [diffThreshold, setDiffThreshold] = useState(String(task.diffThreshold ?? 0.1))
  const [cutToleranceChars, setCutToleranceChars] = useState(
    String(task.cutToleranceChars ?? 2),
  )
  const [advanceMode, setAdvanceMode] = useState(
    task.advanceMode === 'AUTO' ? 'AUTO' : 'MANUAL',
  )
  const [propAnnotators, setPropAnnotators] = useState<string[]>(
    task.rounds?.proposition?.annotatorIds ?? [],
  )
  const [propAdjudicator, setPropAdjudicator] = useState(
    task.rounds?.proposition?.adjudicatorId ?? '',
  )
  const [propCoAck, setPropCoAck] = useState(
    !!task.rounds?.proposition?.coAssignmentAcknowledged,
  )
  const [relAnnotators, setRelAnnotators] = useState<string[]>(
    task.rounds?.relation?.annotatorIds ?? [],
  )
  const [relAdjudicator, setRelAdjudicator] = useState(
    task.rounds?.relation?.adjudicatorId ?? '',
  )
  const [relCoAck, setRelCoAck] = useState(
    !!task.rounds?.relation?.coAssignmentAcknowledged,
  )

  const snapshot = JSON.stringify({
    name,
    description,
    course,
    guideRevisionId,
    deadlineAt,
    documentsText,
    enabledCodes,
    cancelAck,
    diffThreshold,
    cutToleranceChars,
    advanceMode,
    propAnnotators,
    propAdjudicator,
    propCoAck,
    relAnnotators,
    relAdjudicator,
    relCoAck,
  })
  const snapshotRef = useRef(snapshot)
  snapshotRef.current = snapshot
  const [savedSnapshot, setSavedSnapshot] = useState(snapshot)
  const dirty = snapshot !== savedSnapshot
  const onDirtyChangeRef = useRef(onDirtyChange)
  onDirtyChangeRef.current = onDirtyChange

  useEffect(() => {
    onDirtyChangeRef.current?.(dirty)
  }, [dirty])

  useEffect(() => () => onDirtyChangeRef.current?.(false), [])

  const toggleCode = (code: string) => {
    if (code === 'SM-C') setCancelAck(false)
    setEnabledCodes((previous) =>
      previous.includes(code)
        ? previous.filter((item) => item !== code)
        : ALL_LABEL_CODES.filter((item) => item === code || previous.includes(item)),
    )
  }

  const saveDraft = async (): Promise<SaveDraftOutcome> => {
    if (!actorId || !task.etag) {
      return { kind: 'error', error: new Error('当前缺少保存所需的任务版本，请刷新后重试。') }
    }

    let documents: DocumentEntry[]
    try {
      documents = parseDocuments(documentsText)
    } catch (parseError) {
      return { kind: 'invalid', error: parseError }
    }

    const threshold = Number(diffThreshold)
    if (!Number.isFinite(threshold) || threshold < 0.05 || threshold > 0.3) {
      return { kind: 'invalid', error: new Error('差异阈值应为 0.05~0.30 之间的数值') }
    }
    const tolerance = Number(cutToleranceChars)
    if (!Number.isInteger(tolerance) || tolerance < 0 || tolerance > 10) {
      return { kind: 'invalid', error: new Error('切点容差应为 0~10 之间的整数') }
    }
    if (enabledCodes.length === 0) {
      return { kind: 'invalid', error: new Error('至少启用 1 个要素类型编码') }
    }
    if (!enabledCodes.includes('SM-C') && !cancelAck) {
      return {
        kind: 'invalid',
        error: new Error('取消必备子类 SM-C 须勾选二次确认（取消后该类型要素将无处可标）'),
      }
    }

    const payload: Record<string, unknown> = {
      documents,
      enabledLabelCodes: enabledCodes,
      cancelRequiredSubclassAcknowledged: cancelAck,
      diffThreshold: threshold,
      cutToleranceChars: tolerance,
      advanceMode,
      rounds: {
        proposition: {
          annotatorIds: propAnnotators,
          adjudicatorId: propAdjudicator.trim() || null,
          coAssignmentAcknowledged: propCoAck,
        },
        relation: {
          annotatorIds: relAnnotators,
          adjudicatorId: relAdjudicator.trim() || null,
          coAssignmentAcknowledged: relCoAck,
        },
      },
    }
    if (name.trim()) payload.name = name.trim()
    if (description.trim()) payload.description = description.trim()
    if (course.trim()) payload.course = course.trim()
    if (guideRevisionId.trim()) payload.guideRevisionId = guideRevisionId.trim()
    const deadlineIso = fromLocalDateTimeValue(deadlineAt)
    if (deadlineIso) payload.deadlineAt = deadlineIso

    const requestActor = actorId
    const requestSnapshot = snapshot
    const outcome = await submitUpdateTask({
      taskId: task.taskId,
      etag: task.etag,
      payload,
      requestActor,
    })
    if (outcome.kind === 'stale') {
      return { kind: 'stale' }
    }
    if (outcome.kind === 'error') {
      return { kind: 'error', error: outcome.error }
    }
    const hasUnsavedChanges = snapshotRef.current !== requestSnapshot
    if (requestActor === getActorId()) {
      setSavedSnapshot(requestSnapshot)
    }
    return {
      kind: 'saved',
      missingForPublish: outcome.response.missingForPublish ?? [],
      etag: outcome.response.etag,
      revision: outcome.response.revision,
      hasUnsavedChanges,
    }
  }

  useImperativeHandle(ref, () => ({
    saveDraft,
    isDirty: () => snapshot !== savedSnapshot,
  }))

  return (
    <section className="panel" id="task-config-editor">
      <div className="section-head">
        <h2>编辑草稿配置</h2>
        {dirty ? <span className="badge badge-attention" role="status">草稿有未保存的修改</span> :
          <span className="hint">保存后可继续编辑，发布前请核对人员分配。</span>}
      </div>

      <form
        className="form-grid"
        onSubmit={(event: FormEvent) => {
          event.preventDefault()
          onRequestSave()
        }}
      >
        <label className="field">
          <span>任务名称</span>
          <input
            value={name}
            onChange={(event) => setName(event.target.value)}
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
            rows={2}
            placeholder="可选"
            maxLength={1000}
          />
        </label>
        <GuidePicker
          id="task-editor-guide"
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

        <fieldset className="fieldset field-wide">
          <legend>启用要素类型编码</legend>
          <div className="badge-row">
            {ALL_LABEL_CODES.map((code) => (
              <label className="checkbox" key={code}>
                <input
                  type="checkbox"
                  checked={enabledCodes.includes(code)}
                  onChange={() => toggleCode(code)}
                />
                <span>{code}</span>
              </label>
            ))}
          </div>
          {!enabledCodes.includes('SM-C') && <label className="checkbox">
            <input
              type="checkbox"
              checked={cancelAck}
              onChange={(event) => setCancelAck(event.target.checked)}
            />
            <span className="lock-warning">确认取消必备子类 SM-C，取消后将无法标注合同及合同解释</span>
          </label>}
        </fieldset>

        <fieldset className="fieldset field-wide">
          <legend>命题轮分配</legend>
          <AnnotatorPicker
            id="task-editor-prop-annotators"
            actors={reference.actors}
            role="PROPOSITION_ANNOTATOR"
            value={propAnnotators}
            onChange={setPropAnnotators}
            hint="发布任务需至少 2 名命题标注员。"
            wide
          />
          <AdjudicatorPicker
            id="task-editor-prop-adjudicator"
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
            id="task-editor-rel-annotators"
            actors={reference.actors}
            role="RELATION_ANNOTATOR"
            value={relAnnotators}
            onChange={setRelAnnotators}
            wide
          />
          <AdjudicatorPicker
            id="task-editor-rel-adjudicator"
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
      </form>
    </section>
  )
})
