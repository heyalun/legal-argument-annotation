import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { ApiError, apiRequest, getActorId, newIdempotencyKey } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { DiscussionForm, newDraft } from './DiscussionForm'
import type { Draft } from './DiscussionForm'
import { DiscussionList } from './DiscussionList'
import { DiscussionThread } from './DiscussionThread'
import type { ResponseDraft } from './DiscussionThread'
import { QuoteReader } from './QuoteReader'
import { boardPath, errorText, loadSource, matchesQuote } from './model'
import type { Board, Quote } from './model'
import './discussion.css'

export function useDiscussionCounts(actor: string, loaded: boolean, token: number) {
  const [current, setCurrent] = useState<{ actor: string; counts: Record<string, number> }>()
  const [revision, setRevision] = useState(0)
  useEffect(() => {
    if (!loaded || !actor) return
    let live = true
    apiRequest<Record<string, number>>('annotation/discussion-counts').then(counts => {
      if (live && actor === getActorId()) setCurrent({ actor, counts })
    }).catch(() => { if (live) setCurrent(undefined) })
    return () => { live = false }
  }, [actor, loaded, token, revision])
  return {
    counts: loaded && current?.actor === actor ? current.counts : {},
    refresh: () => setRevision(n => n + 1),
  }
}

type Props = {
  taskId: string
  workId?: string
  variant?: 'task' | 'work' | 'compact' | 'quote' | 'thread'
  initialTopic?: string
  threadLabel?: string
  count?: number
  quoted?: Quote
  onChange?: () => void
}

function Bubble() {
  return <svg aria-hidden="true" viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor"
    strokeLinecap="round" strokeLinejoin="round" strokeWidth="1.75">
    <path d="M7 18.5H6a3.5 3.5 0 0 1-3.5-3.5V7A3.5 3.5 0 0 1 6 3.5h12A3.5 3.5 0 0 1 21.5 7v8a3.5 3.5 0 0 1-3.5 3.5h-6.5L7 22z"/>
    <path d="M7.5 9h9m-9 4h5"/>
  </svg>
}

export function DiscussionButton(props: Props) {
  const { taskId, workId, variant = 'task', count = 0 } = props
  const [session, open] = useState('')
  const label = variant === 'thread' ? props.threadLabel || '查看讨论'
    : variant === 'quote' ? '引用并讨论' : variant === 'compact' ? '讨论' : '任务讨论'
  return <>
    <button type="button" className={'td-launch td-launch-' + variant} aria-haspopup="dialog"
      aria-label={label + (count ? '，' + count + ' 条待解决' : '')}
      title={count ? count + ' 条待解决' : label} onClick={() => open(getActorId())}>
      <Bubble/>{label}{count > 0 && <span>{count}</span>}
    </button>
    {session && <DiscussionSession key={taskId + '/' + workId} {...props} session={session} close={() => open('')}/>}
  </>
}

function DiscussionSession(props: Props & { session: string; close: () => void }) {
  const actor = useActorId()
  useEffect(() => {
    if (actor !== props.session) props.close()
  }, [actor, props])
  return actor === props.session ? createPortal(<Drawer {...props}/>, document.body) : null
}

function Drawer({ taskId, workId, quoted, session, close, onChange, initialTopic }: Props & { session: string; close: () => void }) {
  const root = useRef<HTMLDialogElement>(null)
  const heading = useRef<HTMLHeadingElement>(null)
  const [board, setBoard] = useState<Board>()
  const [workFilter, chooseWork] = useState(workId ?? '')
  const [filter, chooseFilter] = useState<'ALL' | 'OPEN' | 'RESOLVED'>('ALL')
  const [draft, setDraft] = useState<Draft>()
  const [response, setResponse] = useState<ResponseDraft>({ text: '' })
  const [topicId, setTopicId] = useState(initialTopic ?? '')
  const [reader, setReader] = useState(false)
  const [loading, setLoading] = useState(true)
  const [loadKey, reload] = useState(0)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [discard, setDiscard] = useState<'back' | 'close'>()
  const initialQuote = useRef(quoted)
  const retry = useRef<{ signature: string; key: string } | null>(null)
  const path = boardPath(taskId)
  const view = board?.topics.find(v => v.topic.id === topicId && (!initialTopic || topicId !== initialTopic || v.topic.workId === workId))
  const work = board?.works.find(w => w.workId === (draft?.workId || view?.topic.workId))
  const busy = loading || saving
  const dirty = !!(draft?.title || draft?.text || draft?.quote || draft?.reason || response.text || response.accept)

  useEffect(() => {
    const dialog = root.current!
    dialog.showModal()
    return () => dialog.close()
  }, [])

  useEffect(() => {
    let live = true
    setLoading(true)
    setError('')
    async function load() {
      const next = await apiRequest<Board>(path)
      if (!live || getActorId() !== session) return
      if (next.taskId !== taskId || (workId && !next.works.some(w => w.workId === workId))) {
        throw new ApiError(404, '工作项不可见。')
      }
      const initial = initialQuote.current
      if (initial && workId) {
        const origin = next.works.find(w => w.workId === workId)
        if (origin?.canStart === 'PROPOSITION') {
          const source = await loadSource(taskId, workId)
          if (!live || getActorId() !== session) return
          if (source.workId === workId && matchesQuote(source, initial)) {
            setDraft(newDraft(origin.canStart, workId, initial))
          } else setError('原文或版本已变化，请从当前文书重新引用。')
        } else setError('当前还不能发起命题讨论，请确认本轮是否已交齐。')
        initialQuote.current = undefined
      }
      setBoard(next)
    }
    load().catch(e => {
      if (!live) return
      setError(errorText(e))
      if (e instanceof ApiError && [401, 403, 404].includes(e.status)) setBoard(undefined)
    }).finally(() => { if (live) setLoading(false) })
    return () => { live = false }
  }, [path, session, taskId, workId, loadKey])

  // Keep each view's reading position for this drawer session only.
  const positions = useRef(new Map<string, number>())
  const page = reader ? 'reader' : draft ? 'form' : topicId ? 'topic:' + topicId : 'list:' + workFilter + ':' + filter
  useLayoutEffect(() => {
    if (!board) return
    // Short viewports scroll the shell instead of the individual lists.
    const shell = root.current?.querySelector<HTMLElement>('.td-shell')
    if (shell) shell.scrollTop = reader ? 0 : positions.current.get('shell:' + page) ?? 0
    if (reader) return
    const content = root.current?.querySelector<HTMLElement>('.td-list-scroll, .td-thread, .td-fields')
    if (content) content.scrollTop = positions.current.get(page) ?? 0
  }, [page, reader, !!board])
  useLayoutEffect(() => { heading.current?.focus({ preventScroll: true }) }, [reader, topicId, draft?.kind])

  function clearNotice() {
    setError('')
    setSuccess('')
  }
  function leave(target: 'back' | 'close', force = false) {
    if (saving) return
    if (target === 'back' && reader) { setReader(false); return }
    if (dirty && !force) { setDiscard(target); return }
    setDiscard(undefined)
    if (target === 'close') { close(); return }
    clearNotice()
    retry.current = null
    setReader(false)
    setDraft(undefined)
    setResponse({ text: '' })
    setTopicId('')
  }

  async function post(payload: object, etag: string, action?: 'resolve' | 'replies') {
    if (busy || session !== getActorId()) return
    const url = action ? path + '/' + encodeURIComponent(topicId) + '/' + action : path
    const signature = JSON.stringify([url, payload])
    if (retry.current?.signature !== signature) retry.current = { signature, key: newIdempotencyKey() }
    setSaving(true)
    clearNotice()
    try {
      const result = await apiRequest<{ topicId: string }>(url, {
        method: 'POST', ifMatch: etag, idempotencyKey: retry.current.key, body: payload,
      })
      if (session !== getActorId() || !root.current) return
      retry.current = null
      setSuccess(action === 'resolve' ? '已标记为解决' : action === 'replies' ? '回复已发送'
        : draft?.kind === 'NOTICE' ? '公告已发布' : draft?.kind === 'FEEDBACK' ? '反馈已提交' : '讨论已发布')
      if (draft && workFilter && draft.workId) chooseWork(draft.workId)
      if (draft || action === 'resolve') chooseFilter('ALL')
      setDraft(undefined)
      setResponse({ text: '' })
      setTopicId(result.topicId)
      setLoading(true)
      reload(n => n + 1)
      onChange?.()
      window.dispatchEvent(new CustomEvent('task-discussion-changed', { detail: taskId }))
    } catch (e) {
      if (e instanceof ApiError && [401, 403, 404].includes(e.status)) setBoard(undefined)
      setError(errorText(e))
    } finally { setSaving(false) }
  }
  const feedback = <>
    {success && <p role="status" className="td-success">{success}</p>}
    {error && <p role="alert" className="td-error">{error}</p>}
  </>
  const subpage = !!(draft || topicId || reader)
  const title = reader ? (draft ? '引用原文' : '原文定位')
    : draft ? (draft.kind === 'NOTICE' ? '发布公告' : draft.kind === 'FEEDBACK' ? '反馈问题' : '发起讨论')
    : topicId ? '讨论详情' : '任务讨论'
  return <dialog ref={root} className="td-drawer" data-own-motion aria-labelledby="td-title"
    onScrollCapture={event => {
      const el = event.target
      if (!(el instanceof HTMLElement)) return
      if (el.matches('.td-shell')) positions.current.set('shell:' + page, el.scrollTop)
      if (el.matches('.td-list-scroll, .td-thread, .td-fields')) positions.current.set(page, el.scrollTop)
    }}
    onCancel={e => { e.preventDefault(); if (discard) setDiscard(undefined); else leave(subpage ? 'back' : 'close') }}
    onClick={e => { if (e.target === root.current) leave('close') }}>
    <div className="td-shell">
      <header className="td-header">
        {subpage ? <button className="td-icon" type="button" aria-label="返回" disabled={saving} onClick={() => leave('back')}>←</button>
          : <span className="td-brand"><Bubble/></span>}
        <div>
          <h2 id="td-title" ref={heading} tabIndex={-1}>{title}</h2>
          <p>{board?.name || taskId}</p>
        </div>
        {!reader && <button type="button" className="td-link" disabled={busy} onClick={() => reload(n => n + 1)}>
          {loading ? '读取中…' : '刷新'}
        </button>}
        <button className="td-icon" type="button" aria-label="关闭讨论" disabled={saving} onClick={() => leave('close')}>×</button>
      </header>
      {discard && <div className="td-discard" role="alert">
        <b>还有未发送的内容，离开会丢失。</b>
        <div className="td-actions">
          <button type="button" onClick={() => setDiscard(undefined)} autoFocus>继续编辑</button>
          <button type="button" className="td-danger" onClick={() => leave(discard, true)}>放弃并离开</button>
        </div>
      </div>}
      <div className="td-content" inert={!!discard}>
        {!board ? <div className="td-empty">
          {loading ? <p role="status">正在读取讨论…</p> : <>{feedback}
            <button type="button" onClick={() => reload(n => n + 1)}>重新加载</button></>}
        </div>
        : reader && work ? <QuoteReader taskId={taskId} work={work} quote={draft ? draft.quote : view?.topic.quote ?? undefined}
            onPick={draft ? quote => { setDraft({ ...draft, quote }); setReader(false) } : undefined}
            onBack={() => setReader(false)}/>
        : draft ? <DiscussionForm board={board} draft={draft} busy={busy} change={setDraft} feedback={feedback}
            onQuote={() => setReader(true)} onSend={(body, etag) => void post(body, etag)}/>
        : view ? <DiscussionThread view={view} work={work} draft={response} change={setResponse} busy={busy}
            onLocate={() => setReader(true)} feedback={feedback} success={success}
            onSend={(action, payload) => void post(payload, view.etag, action)}/>
        : topicId ? <div className="td-empty">{feedback}<p>{loading ? '正在更新讨论…' : '该话题已不可见。'}</p></div>
        : <>{feedback}<DiscussionList board={board} workId={workFilter || (board.works.length === 1 ? board.works[0].workId : '')}
            filter={filter} onWork={id => { chooseWork(id); chooseFilter('ALL') }} onFilter={chooseFilter}
            onOpen={id => { clearNotice(); setTopicId(id) }}
            onCreate={(kind, w) => {
              clearNotice()
              positions.current.delete('form')
              positions.current.delete('shell:form')
              setDraft(newDraft(kind, w?.workId))
            }}/></>}
      </div>
    </div>
  </dialog>
}
