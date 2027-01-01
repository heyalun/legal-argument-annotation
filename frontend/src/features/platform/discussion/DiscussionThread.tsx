import { useEffect, useRef } from 'react'
import { docLabel, statusLabels, timeLabel, topicLabels } from './model'
import type { DocumentScope, Message, TopicView } from './model'

export type ResponseDraft = { text: string; resolve?: boolean; accept?: string }

function Byline({ message }: { message: Message }) {
  return <div className="td-byline">
    <span>{message.author} <small>{message.role}</small></span>
    <time dateTime={message.at}>{timeLabel(message.at)}</time>
  </div>
}

type Props = {
  view: TopicView
  work?: DocumentScope
  draft: ResponseDraft
  change: (response: ResponseDraft) => void
  onLocate: () => void
  onSend: (action: 'resolve' | 'replies', payload: object) => void
  busy: boolean
  feedback: React.ReactNode
  success: string
}

export function DiscussionThread({ view, work, draft, change, onLocate, onSend, busy, feedback, success }: Props) {
  const { topic, status, canReply, canResolve } = view
  const fixed = topic.kind === 'FEEDBACK'
  const accepted = topic.replies.find(m => m.id === topic.acceptedReplyId)
  const remaining = topic.replies.filter(m => m !== accepted)
  const accepting = topic.replies.find(m => m.id === draft.accept)
  const thread = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (busy || !success || !thread.current) return
    thread.current.scrollTop = !topic.resolution && topic.replies.length ? thread.current.scrollHeight : 0
  }, [success, busy, topic])
  return <>
    <div className="td-thread" ref={thread}>
      <div className="td-line">
        <span className="td-category">{topicLabels[topic.kind]}{work && ' · ' + docLabel(work)}</span>
        <span className="td-status" data-state={status}>{statusLabels[status]}</span>
      </div>
      {topic.kind !== 'NOTICE' && <h3>{topic.title}</h3>}
      <Byline message={topic.first}/>
      {topic.quote && <button type="button" className="td-ref td-locate" onClick={onLocate}>
        <span className="td-line"><b>引用原文</b><span>定位原文 ↗</span></span>
        <span className="td-bodytext">{topic.quote.text}</span>
      </button>}
      <p className="td-bodytext">{topic.first.text}</p>
      {topic.resolution && <div className="td-conclusion">
        <strong>{fixed ? '处理结果' : accepted ? '已采纳的回复' : '讨论结论'}</strong>
        <Byline message={accepted ?? topic.resolution}/>
        <p className="td-bodytext">{(accepted ?? topic.resolution).text}</p>
        {accepted && <p className="td-hint">{topic.resolution.author} 于 {timeLabel(topic.resolution.at)} 采纳</p>}
        {!fixed && <p className="td-hint">仅作讨论纪要，正式裁定仍以工作台记录为准。</p>}
      </div>}
      {!fixed && topic.kind !== 'NOTICE' && (!accepted || !!remaining.length) && <section className="td-replies">
        <h4>{accepted ? '其他回复' : '回复'} · {remaining.length}</h4>
        {remaining.map(m => <article key={m.id}>
          <Byline message={m}/>
          <p className="td-bodytext">{m.text}</p>
          {canResolve && <button type="button" className="td-link" disabled={busy || !!draft.text.trim()}
            onClick={() => change({ text: '', accept: m.id })}>采纳这条回复</button>}
        </article>)}
        {!topic.replies.length && <p className="td-hint">暂无回复</p>}
      </section>}
      {status === 'CLOSED' && <p className="td-caution">讨论已结束，仅供查阅。</p>}
      {status === 'OPEN' && !canReply && !canResolve && <p className="td-hint">
        {fixed ? '已发送给任务创建者，等待处理。' : '仅本轮成员可以回复。'}
      </p>}
    </div>
    {(canReply || canResolve) && <form className="td-response" onSubmit={e => {
      e.preventDefault()
      if (busy) return
      if (fixed) onSend('resolve', {})
      else if (accepting) onSend('resolve', { acceptedReplyId: accepting.id })
      else if (draft.text.trim()) onSend(draft.resolve ? 'resolve' : 'replies', { text: draft.text })
    }}>
      {accepting ? <div className="td-ref">
        <b>采纳后将结束讨论</b><blockquote>{accepting.author} · {accepting.text}</blockquote>
      </div> : !fixed && <>
        {canResolve && <div className="td-line td-switch">
          <span>{draft.resolve ? '填写讨论结论' : '参与讨论'}</span>
          <button type="button" className="td-link" disabled={busy}
            onClick={() => change({ ...draft, resolve: !draft.resolve })}>{draft.resolve ? '返回回复' : '写结论并解决'}</button>
        </div>}
        <textarea rows={3} placeholder={draft.resolve ? '写下结论，仅用于结束讨论，不会更改正式裁定' : '写下你的回复…'}
          aria-label={draft.resolve ? '讨论结论' : '回复内容'} maxLength={2000} required disabled={busy}
          value={draft.text} onChange={e => change({ ...draft, text: e.target.value })}/>
      </>}
      <div className="td-actions">
        {accepting && <button type="button" disabled={busy} onClick={() => change({ text: '' })}>取消</button>}
        <button type="submit" className="td-primary" disabled={busy || (!fixed && !accepting && !draft.text.trim())}>
          {busy ? '提交中…' : fixed ? '标记为已处理' : accepting ? '确认采纳并解决' : draft.resolve ? '确认解决' : '发送回复'}
        </button>
      </div>
      {feedback}
    </form>}
    {!canReply && !canResolve && feedback}
  </>
}
