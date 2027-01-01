import { docLabel, feedbackTypes, topicLabels } from './model'
import type { Board, Kind, Quote } from './model'

export type Draft = {
  kind: Kind
  workId: string
  title: string
  text: string
  quote?: Quote
  reason: string
}

export function newDraft(kind: Kind, workId = '', quote?: Quote): Draft {
  return { kind, workId, title: '', text: '', quote, reason: '' }
}

type Props = {
  board: Board
  draft: Draft
  change: (draft: Draft) => void
  onQuote: () => void
  onSend: (payload: object, etag: string) => void
  feedback: React.ReactNode
  busy: boolean
}

export function DiscussionForm({ board, draft, change, onQuote, onSend, feedback, busy }: Props) {
  const { kind, workId, quote, title, text, reason } = draft
  const notice = kind === 'NOTICE'
  const fixed = kind === 'FEEDBACK'
  const works = board.works.filter(w => fixed ? w.canFeedback : w.canStart)
  const work = works.find(w => w.workId === workId)
  const enabled = !board.archived && (notice ? board.canAnnounce : fixed ? !!work : work?.canStart === kind)
  const complete = fixed ? !!reason : text.trim() && (notice || title.trim())
  function submit() {
    if (!enabled || !complete || busy) return
    if (notice) return onSend({ kind, text }, board.etag)
    if (!work) return
    if (fixed) return onSend({ kind, workId, reason }, work.etag)
    const ref = quote && { dRev: quote.dRev, start16: quote.start16, end16: quote.end16 }
    onSend({ kind, workId, title, text, quote: ref }, work.etag)
  }

  return <form className="td-bodyform" onSubmit={event => { event.preventDefault(); submit() }}>
    <fieldset disabled={busy} className="td-fields">
      {!notice && <label>关联文书
        <select value={workId} onChange={e => {
          const next = works.find(w => w.workId === e.target.value)
          if (next) change({ ...draft, quote: undefined, workId: next.workId, kind: fixed ? kind : next.canStart! })
        }}>
          {!work && <option value={workId} disabled>当前文书不可用</option>}
          {works.map(w => <option key={w.workId} value={w.workId}>{docLabel(w)}</option>)}
        </select>
      </label>}
      {fixed ? <>
        <p className="td-hint">仅你和任务创建者可见。请选择需要核查的事项。</p>
        <div className="td-reasons">
          {Object.entries(feedbackTypes).map(([id, label]) => <label key={id}>
            <input type="radio" required name="reason" value={id} checked={reason === id}
              onChange={() => change({ ...draft, reason: id })} />{label}
          </label>)}
        </div>
      </> : <>
        {notice ? <p className="td-hint">最新公告将置顶，任务发布后所有参与者可见。</p> : <>
          <p className="td-hint">{topicLabels[kind]} · {kind === 'REVIEW' ? '本工作项成员可见' : '本轮成员和任务创建者可见'}</p>
          <label>讨论标题
            <input placeholder="用一句话概括分歧" maxLength={80} value={title} required
              onChange={e => change({ ...draft, title: e.target.value })} />
          </label>
          {quote ? <div className="td-ref">
            <div className="td-line"><strong>引用原文</strong>
              <span><button type="button" className="td-link" onClick={onQuote}>重选</button>
                <button type="button" className="td-link" onClick={() => change({ ...draft, quote: undefined })}>移除</button></span>
            </div>
            <blockquote>{quote.text}</blockquote>
          </div> : <button type="button" className="td-add-quote" disabled={!enabled} onClick={onQuote}>
            <span aria-hidden="true">“</span>引用原文
          </button>}
        </>}
        <label>{notice ? '公告内容' : '讨论内容'}
          <textarea rows={notice ? 7 : 5} value={text} placeholder={notice ? '说明任务安排或统一要求' : '写下你的疑问、理由或希望大家确认的地方'}
            maxLength={2000} required onChange={e => change({ ...draft, text: e.target.value })}/>
          <small>{text.length} / 2000</small>
        </label>
      </>}
    </fieldset>
    <div className="td-footer">
      {!enabled && <p className="td-caution">阶段或分配已变化，无法按原方式发布。</p>}
      <button type="submit" disabled={busy || !enabled || !complete} className="td-primary">
        {busy ? '正在发送…' : notice ? '发布公告' : fixed ? '提交反馈' : '发布讨论'}
      </button>
      {feedback}
    </div>
  </form>
}
