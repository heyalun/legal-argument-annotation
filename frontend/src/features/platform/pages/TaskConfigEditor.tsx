import { DocumentFields, parseDocuments } from './DocumentFields'
import { useState, type FormEvent } from 'react'
import { getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { submitUpdateTask } from '../taskUpdate'
import { ErrorNotice } from '../ui'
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

export function TaskConfigEditor({
  task,
  onSaved,
}: {
  task: EditableTaskConfig
  onSaved: () => void
}) {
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
  const [propAnnotators, setPropAnnotators] = useState(
    (task.rounds?.proposition?.annotatorIds ?? []).join(', '),
  )
  const [propAdjudicator, setPropAdjudicator] = useState(
    task.rounds?.proposition?.adjudicatorId ?? '',
  )
  const [propCoAck, setPropCoAck] = useState(
    !!task.rounds?.proposition?.coAssignmentAcknowledged,
  )
  const [relAnnotators, setRelAnnotators] = useState(
    (task.rounds?.relation?.annotatorIds ?? []).join(', '),
  )
  const [relAdjudicator, setRelAdjudicator] = useState(
    task.rounds?.relation?.adjudicatorId ?? '',
  )
  const [relCoAck, setRelCoAck] = useState(
    !!task.rounds?.relation?.coAssignmentAcknowledged,
  )
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const [result, setResult] = useState<string | null>(null)

  const toggleCode = (code: string) => {
    setEnabledCodes((previous) =>
      previous.includes(code)
        ? previous.filter((item) => item !== code)
        : ALL_LABEL_CODES.filter((item) => item === code || previous.includes(item)),
    )
  }

  const save = async (event: FormEvent) => {
    event.preventDefault()
    if (!actorId || !task.etag) {
      return
    }
    setError(null)
    setResult(null)

    let documents: DocumentEntry[]
    try {
      documents = parseDocuments(documentsText)
    } catch (parseError) {
      setError(parseError)
      return
    }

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
    if (enabledCodes.length === 0) {
      setError(new Error('至少启用 1 个要素类型编码'))
      return
    }
    if (!enabledCodes.includes('SM-C') && !cancelAck) {
      setError(
        new Error('取消必备子类 SM-C 须勾选二次确认（取消后该类型要素将无处可标）'),
      )
      return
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
          annotatorIds: splitIds(propAnnotators),
          adjudicatorId: propAdjudicator.trim() || null,
          coAssignmentAcknowledged: propCoAck,
        },
        relation: {
          annotatorIds: splitIds(relAnnotators),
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
    setBusy(true)
    try {
      const outcome = await submitUpdateTask({
        taskId: task.taskId,
        etag: task.etag,
        payload,
        requestActor,
      })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setError(outcome.error)
        return
      }
      const missing = outcome.response.missingForPublish ?? []
      setResult(
        `草稿已保存，发布前还需补齐 ${missing.length} 项。`,
      )
      onSaved()
    } finally {
      if (requestActor === getActorId()) {
        setBusy(false)
      }
    }
  }

  return (
    <section className="panel" id="task-config-editor">
      <div className="section-head">
        <h2>编辑草稿配置</h2>
        <span className="muted">保存将替换当前草稿配置。</span>
      </div>
      <ErrorNotice error={error} />
      {result && <p className="notice notice-ok" role="status">{result}</p>}
      <form className="form-grid" onSubmit={save}>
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
        <label className="field">
          <span>指南版本</span>
          <input
            value={guideRevisionId}
            onChange={(event) => setGuideRevisionId(event.target.value)}
            placeholder="例如 gRev_1，或从已导入指南选择"
            maxLength={64}
            list="task-editor-guides"
          />
          <datalist id="task-editor-guides">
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
          <label className="checkbox">
            <input
              type="checkbox"
              checked={cancelAck}
              disabled={enabledCodes.includes('SM-C')}
              onChange={(event) => setCancelAck(event.target.checked)}
            />
            <span>确认取消必备子类 SM-C（取消后该类型要素将无处可标）</span>
          </label>
        </fieldset>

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

        <div className="form-actions field-wide">
          <button type="submit" className="btn btn-primary" disabled={busy || !actorId || !task.etag}>
            {busy ? '保存中…' : '保存草稿配置'}
          </button>
          <span className="hint">保存后可继续编辑，发布前请核对人员分配。</span>
        </div>
      </form>
    </section>
  )
}
