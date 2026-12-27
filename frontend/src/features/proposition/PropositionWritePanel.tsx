import { useEffect, useRef, useState } from 'react'
import { getActorId, newIdempotencyKey } from '../../api/client'
import { ErrorNotice } from '../platform/ui'
import { PropositionEditor } from './PropositionEditor'
import { submissionProblems } from './model'
import { createSaveBody, initialElements, openDraft, readContent, saveDraft, submitDraft,
  type DraftContent, type DraftDetail, type PropositionOperation } from './writeFlow'
import type { ReasoningContext } from './workView'

type Props = {
  source: ReasoningContext
  actorId: string
  operation: PropositionOperation
  onSubmitted: (message: string) => void
  onDirtyChange: (dirty: boolean) => void
  onBusyChange: (busy: boolean) => void
}

export function PropositionWritePanel({ source, actorId, operation, onSubmitted, onDirtyChange, onBusyChange }: Props) {
  const [draft, setDraft] = useState<DraftDetail | null>(null)
  const [editorGeneration, setEditorGeneration] = useState(0)
  const [content, setContent] = useState<DraftContent>({ elements: [], reason: '', guideClauses: [] })
  const [dirty, setDirty] = useState(false)
  const [confirmed, setConfirmed] = useState(false)
  const [busy, setBusy] = useState('')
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

  async function open() {
    await run('open', async () => {
      const opened = await openDraft(source, actorId, operation, keyFor('open', operation), current)
      const saved = await readContent(source, opened.content)
      if (!current()) return
      setDraft(opened); setContent(saved); markDirty(false); setConfirmed(false)
      // 重读同一修订也要清除临时拆分点、选区和编辑提示。
      setEditorGeneration(previous => previous + 1)
      keys.current.delete('open')
      setNotice('已读取最新草稿修订。')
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
      onSubmitted('个人草稿已提交并锁定 · ' + result.submissionId)
    })
  }

  return <section data-proposition-write>
    <div className="panel">
      <h2>{adjudicating ? '命题轮统一裁定草稿' : '个人命题标注草稿'}</h2>
      <ErrorNotice error={error} />
      {notice && <p role="status" className="notice notice-ok">{notice}</p>}
      {!draft ? <button type="button" className="btn btn-primary" disabled={!!busy} onClick={() => void open()}>
        {busy === 'open' ? '正在开通和读取草稿…' : '开通或继续草稿'}
      </button> : <>
        <p className="muted">{draft.draftId} · 已保存修订 {draft.revision}{dirty ? ' · 有未保存修改' : ''}</p>
        <button type="button" className="btn btn-secondary" disabled={!!busy}
          onClick={() => void open()}>{dirty ? '丢弃本地修改并重新读取' : '重新读取草稿'}</button>
        <button type="button" className="btn btn-secondary" disabled={!!busy || !!content.elements.length}
          onClick={() => edit({ ...content, elements: initialElements(source) })}>按统一切割单元建立待补要素</button>
      </>}
    </div>
    {draft && <>
      <PropositionEditor key={editorGeneration} source={source} elements={content.elements} readOnly={!!busy}
        onChange={elements => edit({ ...content, elements })} />
      <section className="panel">
        {adjudicating && <>
          <h3>命题裁定依据</h3>
          <label>裁定理由<textarea disabled={!!busy} value={content.reason}
            onChange={event => edit({ ...content, reason: event.target.value })} /></label>
          <label>指南条款（每行一条）<textarea disabled={!!busy} value={content.guideClauses.join('\n')}
            onChange={event => edit({ ...content, guideClauses: event.target.value.split('\n') })} /></label>
          <p className="muted">统一裁定草稿与裁定依据保存后，在工作项流程面板执行命题冻结。未决疑难须先处理。</p>
        </>}
        <button type="button" className="btn btn-primary proposition-save" disabled={!!busy || !dirty}
          onClick={() => void save()}>{busy === 'save' ? '保存中…' : '保存草稿'}</button>
        {!adjudicating && <>
          <h3>提交个人草稿</h3>
          {problems.length > 0 && <ul className="notice notice-warn">
            {problems.map((problem, index) => <li key={index}>{problem}</li>)}
          </ul>}
          <div className="proposition-submit">
            <label><input type="checkbox" checked={confirmed}
              disabled={!!busy || dirty || !!problems.length || !draft.content}
              onChange={event => setConfirmed(event.target.checked)} />我已核对全部要素，确认提交并锁定本人草稿</label>
            <button type="button" className="btn btn-primary" disabled={!!busy || dirty || !!problems.length || !confirmed || !draft.content}
              onClick={() => void submit()}>{busy === 'submit' ? '提交中…' : '确认提交'}</button>
          </div>
        </>}
      </section>
    </>}
  </section>
}
