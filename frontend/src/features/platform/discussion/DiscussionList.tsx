import { stateLabel } from '../stages'
import { docLabel, statusLabels, timeLabel, topicLabels } from './model'
import type { Board, DocumentScope, Kind } from './model'

type Filter = 'ALL' | 'OPEN' | 'RESOLVED'

type Props = {
  board: Board
  workId: string
  filter: Filter
  onWork: (id: string) => void
  onFilter: (filter: Filter) => void
  onOpen: (id: string) => void
  onCreate: (kind: Kind, work?: DocumentScope) => void
}

function availability(work: DocumentScope) {
  if (work.canStart === 'CUT') return '可与命题轮成员讨论切分边界。'
  if (work.canStart === 'REVIEW') return '可以和本工作项的成员一起复盘。'
  if (work.canStart) return '本轮已交齐，可以邀请本轮成员讨论分歧。'
  if (work.state.endsWith('_ADJUDICATION')) return '本轮交齐后，由裁定者发起讨论，本轮成员可回复。'
  if (work.state === 'CUT_ALIGNING') return '切分对齐讨论仅向命题轮成员开放。'
  return '独立作业期间暂停自由讨论，避免影响他人的判断。'
}

export function DiscussionList({ board, workId, filter, onWork, onFilter, onOpen, onCreate }: Props) {
  const current = board.works.find(w => w.workId === workId)
  const scope = current ? [current] : board.works
  const starter = scope.find(w => w.canStart)
  const feedback = scope.find(w => w.canFeedback)
  const pinned = board.topics.find(v => v.topic.kind === 'NOTICE')
  const topics = board.topics.filter(v => v !== pinned && (!workId || v.topic.workId === workId || v.topic.kind === 'NOTICE'))
  const visible = topics.filter(v => filter === 'ALL' || v.status === filter)
  const open = topics.filter(v => v.status === 'OPEN').length
  const filters = [['ALL', '全部'], ['OPEN', '待解决'], ['RESOLVED', '已解决']] as const
  return <>
    <div className="td-tools">
      {board.works.length > 1 && <select aria-label="按文书筛选" value={workId} onChange={e => onWork(e.target.value)}>
        <option value="">全部文书（{board.works.length}）</option>
        {board.works.map(w => <option key={w.workId} value={w.workId}>{docLabel(w)}</option>)}
      </select>}
      {board.works.length === 1 && <strong className="td-doc">{docLabel(board.works[0])}</strong>}
      {board.archived ? <p className="td-caution">任务已归档，讨论区只读。</p>
        : current ? <p className="td-hint"><b>{stateLabel(current.state)}</b> · {availability(current)}</p>
        : board.works.length === 0 ? <p className="td-hint">草稿阶段仅自己可见，任务发布后成员可查看公告。</p>
        : !starter && <p className="td-hint">选择文书查看当前阶段的讨论权限。</p>}
      {(starter || board.canAnnounce || feedback) && <div className="td-actions">
        {starter?.canStart && <button className="td-primary" type="button" onClick={() => onCreate(starter.canStart!, starter)}>
          <span aria-hidden="true">＋</span> 发起讨论
        </button>}
        {board.canAnnounce && <button type="button" className={starter ? '' : 'td-primary'} onClick={() => onCreate('NOTICE')}>
          发布公告
        </button>}
        {feedback && <button type="button" onClick={() => onCreate('FEEDBACK', feedback)}>反馈问题</button>}
      </div>}
    </div>
    <div className="td-list-scroll" key={workId + filter}>
      {pinned && <button type="button" className="td-pinned" onClick={() => onOpen(pinned.topic.id)}>
        <span className="td-line">
          <b><svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
            <path d="M4 9h5l10-5v15L9 14H4zM9 9v5m-3 0 1 6h4l-1-6M21 9v5" strokeLinejoin="round"/>
          </svg>任务公告</b>
          <time>{timeLabel(pinned.topic.first.at)}</time>
        </span>
        <span className="td-excerpt">{pinned.topic.first.text}</span>
      </button>}
      <div className="td-filters" role="group" aria-label="讨论状态">
        {filters.map(([key, label]) => <button type="button" key={key} aria-pressed={key === filter}
          onClick={() => onFilter(key)}>{label}{key === 'OPEN' && <span>{open}</span>}</button>)}
      </div>
      {!visible.length && <div className="td-empty">
        <svg width="56" height="49" viewBox="0 0 56 49" fill="none" aria-hidden="true">
          <path d="M22 16h25a6 6 0 0 1 6 6v11a6 6 0 0 1-6 6v6l-9-6H22z" fill="#f7dec1" stroke="#cb8851" strokeWidth="1.5" strokeLinejoin="round"/>
          <path d="M10 4h24a7 7 0 0 1 7 7v13a7 7 0 0 1-7 7H20l-10 7v-7a7 7 0 0 1-7-7V11a7 7 0 0 1 7-7z" fill="#fffdf9" stroke="currentColor" strokeWidth="2" strokeLinejoin="round"/>
          <path d="M13 14h18M13 21h11" stroke="#9b6335" strokeWidth="2.2" strokeLinecap="round"/>
        </svg>
        <h3>{filter === 'OPEN' ? '暂无待解决的问题' : filter === 'RESOLVED' ? '暂无已解决的话题' : '暂无讨论'}</h3>
        {filter !== 'ALL' ? <button type="button" className="td-link" onClick={() => onFilter('ALL')}>查看全部</button>
          : starter ? <p>引用一句裁判理由，让同伴直接看到争议所在。</p>
          : feedback ? <p>遇到文书、分配或权限问题，可向任务创建者反馈。</p> : null}
      </div>}
      {visible.map(({ topic, status }) => {
        const work = board.works.find(w => w.workId === topic.workId)
        const latest = topic.resolution ?? topic.replies.at(-1) ?? topic.first
        return <button className="td-row" key={topic.id} type="button" onClick={() => onOpen(topic.id)}>
          <span className="td-line">
            <span className="td-category">{topicLabels[topic.kind]}{!current && work && ' · ' + docLabel(work)}</span>
            <span className="td-status" data-state={status}>{statusLabels[status]}</span>
          </span>
          {topic.kind !== 'NOTICE' && <strong>{topic.title}</strong>}
          {topic.kind !== 'FEEDBACK' && (topic.quote ? <span className="td-excerpt td-quoted">{topic.quote.text}</span>
            : <span className="td-excerpt">{topic.first.text}</span>)}
          <span className="td-line td-meta">
            <span>{topic.first.author}{topic.kind !== 'NOTICE' && topic.kind !== 'FEEDBACK' && ' · ' + topic.replies.length + ' 条回复'}</span>
            <time>{timeLabel(latest.at)}</time>
          </span>
        </button>
      })}
    </div>
  </>
}
