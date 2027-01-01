import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { apiRequest, getActorId } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { elementGroup } from '../../elementGroup'
import { DiscussionButton } from '../platform/discussion/TaskDiscussion'
import { boardPath, matchesQuote, type Board, type TopicView } from '../platform/discussion/model'
import { availableLabels } from './model'
import type { DifferenceCode } from './adjudication'
import type { ReasoningContext } from './workView'
import { cellLabel, differenceNames, reviewQueue, type HeatCell, type HeatFilter, type HeatMap } from './disagreement'
import './disagreement.css'

type Props = {
  map: HeatMap
  source: ReasoningContext
  initialUnit?: number
  saved?: Set<number>
  onSelect?: (unit: number) => void
  actions?: (cell: HeatCell) => ReactNode
  discuss?: boolean
}

function useThreads(source: ReasoningContext, enabled: boolean) {
  const actor = useActorId()
  const [token, reload] = useState(0)
  const [data, setData] = useState<{ source: ReasoningContext; actor: string; threads: TopicView[]; canStart: boolean }>()
  useEffect(() => {
    if (!enabled || !actor) return
    let live = true
    const { taskId, workId, dRev } = source
    function refresh(e: Event) {
      if ((e as CustomEvent).detail === taskId) reload(n => n + 1)
    }
    window.addEventListener('task-discussion-changed', refresh)
    apiRequest<Board>(boardPath(taskId)).then(board => {
      if (!live || actor !== getActorId()) return
      const work = board.works.find(w => w.workId === workId && w.dRev === dRev)
      if (!work || board.taskId !== taskId) { setData(undefined); return }
      const threads = board.topics.filter(({ topic }) => topic.kind === 'PROPOSITION' && topic.workId === workId
        && topic.quote && matchesQuote({ text: source.reasoningText, workId, dRev, units: source.cutUnits }, topic.quote))
      setData({ source, actor, threads, canStart: !board.archived && work.canStart === 'PROPOSITION' })
    }).catch(() => { if (live) setData(undefined) })
    return () => { live = false; window.removeEventListener('task-discussion-changed', refresh) }
  }, [actor, enabled, source, token])
  return enabled && data?.actor === actor && data.source === source ? data : undefined
}

function tone(cell: HeatCell) {
  return cell.multi ? 'multi' : cell.codes.length > 1 ? 'many' : cell.codes.length ? 'one' :
    cell.marks.length && !cell.unmatched ? 'same' : 'empty'
}

function tooltip(cell: HeatCell, source: ReasoningContext, threads: TopicView[]) {
  const text = source.reasoningText.slice(cell.start16, cell.end16)
  const versions = cell.marks.map(m => m.user + ' · ' + m.mark.typeCode).join('，')
  return ['分句 ' + cell.number + ' · ' + cellLabel(cell), text.slice(0, 90) + (text.length > 90 ? '…' : ''),
    versions, threads.length ? threads.length + ' 条关联讨论' : ''].filter(Boolean).join('\n')
}

function reveal(box: HTMLDivElement | null) {
  const active = box?.querySelector<HTMLElement>('[aria-pressed="true"]')
  if (!box || !active) return
  const a = box.getBoundingClientRect(), b = active.getBoundingClientRect()
  if (b.top < a.top + 3 || b.bottom > a.bottom - 3) box.scrollTop += b.top - a.top - Math.max(0, (a.height - b.height) / 2)
}

const legend = [['same', '一致'], ['one', '单项分歧'], ['many', '多项分歧'], ['multi', '多方分歧'], ['unmatched', '未匹配']]

export function DisagreementMap({ map, source, initialUnit, onSelect, saved, actions, discuss = false }: Props) {
  const [priority, setPriority] = useState(true)
  const [filter, setFilter] = useState<HeatFilter>('ALL')
  const [only, setOnly] = useState(false)
  const queue = useMemo(() => reviewQueue(map, filter, priority), [map, filter, priority])
  const [number, setNumber] = useState(initialUnit || queue[0]?.number || 1)
  const current = map.cells[number - 1] ?? queue[0] ?? map.cells[0]
  const position = queue.indexOf(current)
  const eligible = useMemo(() => new Set(queue), [queue])
  const labels = useMemo(() => availableLabels(source), [source])
  const heat = useRef<HTMLDivElement>(null)
  const original = useRef<HTMLDivElement>(null)
  const details = useRef<HTMLDivElement>(null)
  const board = useThreads(source, discuss)
  const related = useMemo(() => map.cells.map(cell => board?.threads.filter(({topic}) =>
    topic.quote!.start16 < cell.end16 && topic.quote!.end16 > cell.start16) ?? []), [board, map])
  const threads = related[current.number - 1]
  const text = source.reasoningText.slice(current.start16, current.end16)
  const nextPending = saved && [...queue.slice(position + 1), ...queue.slice(0, Math.max(position, 0))]
    .find(cell => !saved.has(cell.number))
  const hasDifferences = !!(map.different || map.unmatched)
  const total = map.cells.filter(c => c.conflicts.length).length
  const visible = only ? map.cells.filter(c => eligible.has(c)) : map.cells

  useLayoutEffect(() => {
    reveal(heat.current)
    reveal(original.current)
    if (details.current) details.current.scrollTop = 0
  }, [current, only, filter])
  useLayoutEffect(() => {
    if (!heat.current || !original.current || typeof ResizeObserver === 'undefined') return
    // Reflow can change both the column count and the height of every sentence.
    const observer = new ResizeObserver(() => {
      reveal(heat.current)
      reveal(original.current)
    })
    observer.observe(heat.current)
    observer.observe(original.current)
    return () => observer.disconnect()
  }, [])
  useEffect(() => { onSelect?.(current.number) }, [current, onSelect])
  function select(cell: HeatCell) {
    if (!eligible.has(cell)) { setOnly(false); setFilter('ALL') }
    setNumber(cell.number)
  }
  function findFirst(value: HeatFilter, byPriority: boolean) {
    const first = reviewQueue(map, value, byPriority)[0]
    if (first) setNumber(first.number)
    setFilter(value)
    setPriority(byPriority)
  }
  const count = queue.length
  return <section className="dm" aria-label="标注分歧热力图">
    <div className="dm-heading">
      <h3>标注分歧热力图</h3>
      <span>{map.users.length} 份提交</span><span>{map.cells.length} 个分句</span>
      {hasDifferences ? <>
        <strong>{total} 句需核对</strong>
        {!!map.multi && <span>{map.multi} 句多方分歧</span>}
        {!!map.unmatched && <span title={map.unmatched + ' 个未匹配要素，按标注人和要素去重，单独列出。'}>
          {map.cells.filter(c => c.unmatched).length} 句含未匹配要素</span>}
      </> : <strong className="dm-clear">未发现分歧</strong>}
      {saved && hasDifferences && <span className="dm-progress" role="status">已认定 {saved.size} / {total} 句</span>}
    </div>
    <div ref={heat} className="dm-grid" role="group" aria-label="按原文顺序选择分句" data-dense={map.cells.length > 80}
      onKeyDown={e => {
        const nodes = heat.current?.querySelectorAll('button')
        if (!nodes?.length) return
        const index = Array.from(nodes).indexOf(e.target as HTMLButtonElement)
        const columns = Array.from(nodes).findIndex(node => node.offsetTop !== nodes[0].offsetTop)
        const step = columns < 1 ? nodes.length : columns
        const pos = ({ ArrowUp: index - step, ArrowDown: index + step, ArrowLeft: index - 1, ArrowRight: index + 1,
          Home: 0, End: nodes.length - 1 } as Record<string, number>)[e.key]
        if (pos === undefined) return
        e.preventDefault()
        if (nodes[pos]) { nodes[pos].focus({ preventScroll: true }); nodes[pos].click() }
      }}>
      {map.cells.map((cell, i) => {
        const title = tooltip(cell, source, related[i])
        return <button type="button" key={cell.number} className="dm-tile" data-tone={tone(cell)}
          data-dim={filter !== 'ALL' && !eligible.has(cell)} data-unmatched={cell.unmatched}
          tabIndex={cell === current ? 0 : -1} aria-pressed={cell === current} title={title}
          aria-label={title + (saved?.has(cell.number) ? '，已认定' : '')} onClick={() => select(cell)}>
          {cell.number}
          {saved?.has(cell.number) && <i className="dm-check" aria-hidden="true">✓</i>}
          {!!related[i].length && <i className="dm-bubble" aria-hidden="true"/>}
        </button>
      })}
    </div>
    <div className="dm-legend">
      {legend.map(([k, label]) => <span key={k}><i data-tone={k} data-unmatched={k === 'unmatched'}/>{label}</span>)}
      {map.cells.some(c => tone(c) === 'empty' && !c.unmatched) && <span><i data-tone="empty"/>无可比要素</span>}
      {board?.threads.length ? <span><i className="dm-bubble"/>有关联讨论</span> : null}
      {!!saved?.size && <span>✓ 已认定</span>}
    </div>
    {hasDifferences && <div className="dm-tools">
      <select aria-label="按分歧类型筛选" value={filter} onChange={e => findFirst(e.target.value as HeatFilter, priority)}>
        <option value="ALL">全部分歧</option>
        {!!map.multi && <option value="MULTI">多方分歧</option>}
        {Object.entries(differenceNames).map(([code, label]) => <option key={code} value={code}
          disabled={!map.cells.some(c => code === 'UNMATCHED_ELEMENT' ? c.unmatched : c.codes.includes(code as DifferenceCode))}>{label}</option>)}
      </select>
      <select aria-label="分歧遍历顺序" value={priority ? 'priority' : 'source'}
        title="多方分歧优先，其余按涉及人数 × 差异类别数排序，同分按原文顺序。未匹配项单列。"
        onChange={e => findFirst(filter, e.target.value === 'priority')}>
        <option value="priority">分歧优先</option><option value="source">原文顺序</option>
      </select>
      <label><input type="checkbox" checked={only} onChange={e => {
        setOnly(e.target.checked)
        if (e.target.checked && position < 0 && queue.length) setNumber(queue[0].number)
      }}/>只看分歧</label>
      <div className="dm-pager">
        <span role="status">{position >= 0 ? (position + 1) + ' / ' + count : '共 ' + count + ' 处'}</span>
        <button type="button" disabled={position <= 0} onClick={() => select(queue[position - 1])}>上一处</button>
        <button type="button" disabled={position + 1 >= count} onClick={() => select(queue[position + 1])}>下一处</button>
        {saved && <button type="button" className="dm-next" disabled={!nextPending}
          onClick={() => nextPending && select(nextPending)}>下一处待认定</button>}
      </div>
    </div>}
    <div className="dm-panes">
      <div className="dm-original" ref={original} aria-label="按分句查看裁判理由">
        {visible.map(cell => <button type="button" key={cell.number} aria-pressed={cell === current}
          data-tone={tone(cell)} onClick={() => select(cell)}>
          <span>分句 {cell.number}</span><span>{source.reasoningText.slice(cell.start16, cell.end16)}</span>
        </button>)}
      </div>
      <div className="dm-inspector">
        <div className="dm-current" data-conflict={!!current.conflicts.length} aria-live="polite">
          <b>分句 {current.number}</b><span>{cellLabel(current)}</span>
          {saved?.has(current.number) && <strong>✓ 已认定</strong>}
        </div>
        <div className="dm-marks" ref={details}>
          {map.users.map(user => {
            const sides = current.marks.filter(m => m.user === user)
            return <div key={user} className="dm-author">
              <b>{user}</b>
              <div>{!sides.length && <small>本句无标注</small>}
              {sides.map(({mark: m}) => <div key={m.elementId}>
                <span className="pp-tag" data-element={elementGroup(m.typeCode)}>P{m.displayNo} · {m.typeCode} {labels.find(l => l.code === m.typeCode)?.nameZh}</span>
                {(m.start16 !== current.start16 || m.end16 !== current.end16) &&
                  <p>「{source.reasoningText.slice(m.start16, m.end16)}」<small> [{m.start16}, {m.end16})</small></p>}
              </div>)}</div>
            </div>
          })}
        </div>
        <div className="dm-actions">
          {board?.canStart && !!text.trim() && text.length <= 500 && <DiscussionButton variant="quote"
            taskId={source.taskId} workId={source.workId} quoted={{ start16: current.start16, end16: current.end16, dRev: source.dRev, text }}/>}
          {threads.map(({topic}, i) => <DiscussionButton key={topic.id} variant="thread" initialTopic={topic.id}
            threadLabel={'查看讨论' + (threads.length > 1 ? ' ' + (i + 1) : '')} taskId={source.taskId} workId={source.workId}/>)}
          {actions?.(current)}
        </div>
      </div>
    </div>
  </section>
}
