import { SuccessNotice, useActionTarget } from '../platform/ActionFeedback'
import { DraftActions } from '../platform/ActionHint'
import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import { getActorId, newIdempotencyKey } from '../../api/client'
import { ErrorNotice } from '../platform/ui'
import { Link } from '../../router'
import { CutPreview, PropositionEditor } from './PropositionEditor'
import { sentenceRows } from './sentenceRows'
import { confirmAction } from '../platform/confirm'
import { loadAdjudication, type Report } from './adjudication'
import { submissionProblems, verifyFrozenQuotes } from './model'
import { createSaveBody, openDraft, readContent, resumeDraft, saveDraft, submitDraft,
  type DraftContent, type DraftDetail, type PropositionOperation } from './writeFlow'
import type { ReasoningContext } from './workView'

type Props = {
  existing?: string
  report?: Report
  jump?: { start16: number }
  onReturn?: () => void
  source: ReasoningContext
  actorId: string
  operation: PropositionOperation
  onSubmitted: (message: string) => void
  onDirtyChange: (dirty: boolean) => void
  onBusyChange: (busy: boolean) => void
}

export function PropositionWritePanel({ existing, report, jump, onReturn, source, actorId, operation, onSubmitted, onDirtyChange, onBusyChange }: Props) {
  const panel = useRef<HTMLElement>(null)
  useLayoutEffect(() => {
    if (!jump) return
    panel.current?.scrollIntoView({ block: 'start' })
    panel.current?.focus({ preventScroll: true })
  }, [jump])
  const [draft, setDraft] = useState<DraftDetail | null>(null)
  const [initialStart, setInitialStart] = useState<number>()
  const [editorGeneration, setEditorGeneration] = useState(0)
  const [content, setContent] = useState<DraftContent>({ elements: [], reason: '', guideClauses: [] })
  const [dirty, setDirty] = useState(false)
  const [confirmed, setConfirmed] = useState(false)
  const submitHintId = useId()
  const [busy, setBusy] = useState(existing ? 'resume' : '')
  const actionTarget = useActionTarget()
  const [error, setError] = useState<unknown>(null)
  const [notice, setNotice] = useState('')
  const mounted = useRef(false)
  const pending = useRef(false)
  const keys = useRef(new Map<string, { fingerprint: string; key: string }>())
  const adjudicating = operation === 'ADJUDICATE_PROPOSITION'
  const problems = submissionProblems(source, content.elements)

  useEffect(() => {
    mounted.current = true
    return () => { mounted.current = false; onDirtyChange(false); onBusyChange(false) }
  }, [onDirtyChange, onBusyChange])
  useEffect(() => {
    if (!existing) return
    let active = true
    const guard = () => active && getActorId() === actorId
    // Only issue a read if this exact view is still mounted after React's effect replay.
    queueMicrotask(async () => {
      if (!guard()) return
      onBusyChange(true)
      try {
        const saved = await resumeDraft(source, actorId, operation, existing, guard)
        const restored = await readContent(source, saved.content)
        if (!guard()) return
        setDraft(saved)
        setContent(restored)
      } catch (err) {
        if (guard()) setError(err)
      } finally {
        if (guard()) { setBusy(''); onBusyChange(false) }
      }
    })
    return () => { active = false }
  }, [existing, source, actorId, operation, onBusyChange])

  function current() { return mounted.current && getActorId() === actorId }
  function markDirty(value: boolean) { setDirty(value); onDirtyChange(value) }
  function edit(next: DraftContent) {
    setContent(next)
    markDirty(true)
    setConfirmed(false)
    setNotice('')
    setError(null)
  }
  function keyFor(action: string, fingerprint: string) {
    const previous = keys.current.get(action)
    if (previous?.fingerprint === fingerprint) return previous.key
    const key = newIdempotencyKey()
    keys.current.set(action, { fingerprint, key })
    return key
  }
  async function run(action: string, task: () => Promise<void>) {
    if (pending.current || !current()) return
    pending.current = true
    onBusyChange(true)
    setBusy(action); setError(null); setNotice('')
    try { await task() }
    catch (failure) { if (current()) setError(failure) }
    finally {
      pending.current = false
      if (current()) { setBusy(''); onBusyChange(false) }
    }
  }

  async function open(start?: number) {
    await run('open', async () => {
      const opened = existing ? await resumeDraft(source, actorId, operation, existing, current)
        : await openDraft(source, actorId, operation, keyFor('open', operation), current)
      const saved = await readContent(source, opened.content)
      if (!current()) return
      setInitialStart(start); setDraft(opened); setContent(saved); markDirty(false); setConfirmed(false)
      // 重读同一修订也要清除临时拆分点、选区和编辑提示。
      setEditorGeneration(previous => previous + 1)
      keys.current.delete('open')
    })
  }
  async function copyVersion(userId: string, submissionId: string) {
    if (!draft || !adjudicating || !report?.current || !submissionId || userId === actorId) return
    await run('copy', async () => {
      if ((content.elements.length || dirty) && !await confirmAction('将用 ' + userId + ' 的标注替换当前草稿中的全部要素。确认后仍需保存，原提交不受影响。', {
        title: '替换裁定稿中的要素？', confirmLabel: '替换要素', cancelLabel: '取消', danger: true,
      })) return
      if (!current()) return
      // Re-read the current official report. Neither a personal draft nor an expired report can seed a decision.
      const fresh = await loadAdjudication(source, actorId, current)
      if (!current()) return
      const version = fresh?.reports.find(item => item.reportId === report.reportId
        && item.submissionSetDigest === report.submissionSetDigest)?.versions.find(v => v.userId === userId && v.submissionId === submissionId)
      if (!version?.elements?.length) throw new Error('提交版本已更新，请重新比对并选择有效报告。')
      await verifyFrozenQuotes(source, version.elements)
      if (!current()) return
      const elements = version.elements.map(({ elementId, displayNo, start16, end16, typeCode }) => ({
        elementId: 'p_' + newIdempotencyKey(), displayNo, start16, end16, typeCode,
        sourceRefs: { fromElementIds: [elementId], fromSubmissionIds: [submissionId] },
      }))
      edit({ ...content, elements })
      setInitialStart(jump?.start16 ?? elements[0].start16)
      setEditorGeneration(n => n + 1)
      setNotice('已带入 ' + userId + ' 的 ' + elements.length + ' 个要素，请核对并保存。')
    })
  }

  async function save() {
    if (!draft || !dirty) return
    const captured = draft
    await run('save', async () => {
      const body = await createSaveBody(source, operation, content)
      const key = keyFor('save', JSON.stringify([captured.draftId, captured.etag, body]))
      const saved = await saveDraft(source, actorId, operation, captured, body, key, current)
      if (!current()) return
      setDraft(saved)
      setContent(previous => ({ ...previous, elements: body.elements }))
      markDirty(false); setConfirmed(false)
      keys.current.delete('save')
      setNotice('草稿已保存 · 修订 ' + saved.revision)
    })
  }
  async function submit() {
    if (!draft || dirty || problems.length || adjudicating || !confirmed || !draft.content) return
    const captured = draft
    await run('submit', async () => {
      const key = keyFor('submit', JSON.stringify([captured.draftId, captured.etag]))
      const result = await submitDraft(source, actorId, captured, confirmed, key, current)
      if (!current()) return
      markDirty(false)
      keys.current.delete('submit')
      setNotice('个人草稿已提交并锁定 · ' + result.submissionId)
      onSubmitted('提交成功，个人草稿已锁定。')
    })
  }

  const pendingLabels = content.elements.filter(el => !el.typeCode).length
  const unmarked = sentenceRows(source, content.elements).filter(row => !row.item).length
  const title = adjudicating ? '统一裁定稿' : '个人标注'
  const canConfirm = !busy && !dirty && !problems.length && !!draft?.content
  // Unmarked source text calls for human review. Only created elements require a label.
  function submissionHint() {
    if (busy === 'save') return '正在保存草稿…'
    if (busy === 'submit') return '正在提交标注…'
    if (pendingLabels) return '请补齐 ' + pendingLabels + ' 个要素的标签'
    if (problems.length) return problems[0]
    if (dirty || !draft?.content) return '请先保存草稿'
    if (error) return '提交未成功，请查看下方提示'
    if (unmarked) return '未标注 ' + unmarked + ' 段' + (confirmed ? '，已核对' : '，请核对后勾选')
    return confirmed ? '已核对，可以提交' : '请先勾选确认框'
  }
  const hintState = busy ? 'pending' : canConfirm && confirmed && !unmarked && !error ? 'ready' : 'attention'
  const saveLabel = busy === 'save' ? '保存中…' : dirty && error ? '重试保存' : '保存草稿'
  return <section data-proposition-write className="pp-paper" ref={panel} tabIndex={-1}>
    <div className="pp-bar">
      <div className="pp-line">
        <h2>{title}</h2>
        {draft ? <span className={'badge '+(dirty ? 'badge-attention' : 'badge-ok')} role="status">
            {dirty ? '未保存' : draft.content ? '已保存' : '草稿可编辑'}</span>
          : <span className="pp-hint">统一切分 · {source.cutUnits.length} 个分句</span>}
      </div>
      <div className="btn-row">
        {onReturn && <button type="button" className="dm-jump" onClick={onReturn}>↑ 返回分歧</button>}
        {!draft ? <button type="button" className="btn btn-primary" disabled={!!busy} onClickCapture={actionTarget.capture} onClick={() => void open(jump?.start16)}>
          {busy ? '读取中…' : existing ? '重新读取草稿' : adjudicating ? '打开裁定草稿' : '开始标注'}
        </button> : <button type="button" className="btn btn-primary proposition-save" disabled={!!busy || !dirty}
          onClickCapture={actionTarget.capture} onClick={() => void save()}>{saveLabel}</button>}
      </div>
    </div>
    <ErrorNotice target={actionTarget} error={error} />
    <SuccessNotice target={actionTarget}>{notice}</SuccessNotice>
    {!draft ? <>
      <p className="pp-instruction">{busy === 'resume' ? '正在读取已保存的草稿…' :
        adjudicating ? '点击分句打开裁定稿，可选用已提交版本或逐句重标。' : '点击分句开始标注。拆分或合并只影响个人草稿。'}</p>
      <CutPreview source={source} busy={!!busy} jump={jump} onCapture={actionTarget.capture} onOpen={start => void open(start)} />
    </> : <>
      {adjudicating && report?.current && <div className="pp-copy pp-line">
        <strong>从已提交版本带入</strong>
        {report.versions.filter(v => v.submissionId && v.userId !== actorId && v.elements?.length).map(v =>
          <button key={v.submissionId} type="button" className="btn btn-secondary" disabled={!!busy}
            onClickCapture={actionTarget.capture} onClick={() => void copyVersion(v.userId, v.submissionId!)}>
            选用 {v.userId} · {v.elements.length} 项
          </button>)}
        <span className="pp-hint">也可直接逐句重标。原提交保留。</span>
      </div>}
      <PropositionEditor key={editorGeneration} source={source} elements={content.elements} initialStart={initialStart} jump={jump} busy={!!busy}
        onChange={elements => edit({ ...content, elements })} />
      <div className="pp-bottom">
        {adjudicating ? <>
          <div className="pp-line"><h3>裁定依据</h3>
            <span className="next-step-note">保存后请核对差异认定，再前往概览冻结命题。</span>
          </div>
          <div className="pp-fields">
            <label>裁定理由<textarea disabled={!!busy} rows={2} value={content.reason}
              onChange={event => edit({ ...content, reason: event.target.value })} /></label>
            <label>指南条款（每行一条）<textarea disabled={!!busy} rows={2} value={content.guideClauses.join('\n')}
              onChange={event => edit({ ...content, guideClauses: event.target.value.split('\n') })} /></label>
          </div>
          <div className="pp-line">
            <button type="button" className="btn btn-primary" disabled={!!busy || !dirty} onClickCapture={actionTarget.capture}
              onClick={() => void save()}>{busy === 'save' ? '保存中…' : '保存裁定草稿'}</button>
            {!dirty && draft.content && <Link className="btn btn-secondary" to={'/platform/works/' + encodeURIComponent(source.workId)}>前往命题冻结 →</Link>}
          </div>
        </> : <div className="pp-submit">
          <label><input type="checkbox" checked={confirmed} aria-describedby={submitHintId}
            disabled={!canConfirm}
            onChange={event => setConfirmed(event.target.checked)} /><span>我已核对全部要素，<strong className="lock-warning">提交后将锁定本次草稿</strong></span></label>
          <DraftActions id={submitHintId} state={hintState} hint={submissionHint()}>
            <button type="button" className="btn btn-secondary" disabled={!!busy || !dirty}
              onClickCapture={actionTarget.capture} onClick={() => void save()}>{saveLabel}</button>
            <button type="button" className="btn btn-primary" aria-describedby={submitHintId} disabled={!canConfirm || !confirmed}
              onClickCapture={actionTarget.capture} onClick={() => void submit()}>{busy === 'submit' ? '提交中…' : '确认提交'}</button>
          </DraftActions>
        </div>}
      </div>
    </>}
  </section>
}
