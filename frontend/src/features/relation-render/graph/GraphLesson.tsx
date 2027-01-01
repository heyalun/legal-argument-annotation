import { useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { elementGroup } from '../../../elementGroup'
import { names } from '../editor/model'
import { typeLabel } from './graphModel'
import { lessonOrder, lessonStep, type Lesson, type LessonPoint, type LessonRow, type LessonStep } from './lessonModel'
import './lesson.css'

type Presentation = {
  title: string
  figureLabel: (id: string) => string | undefined
  children: (step: LessonStep) => ReactNode
}
type Props = Presentation & { points: readonly LessonPoint[]; rows: readonly LessonRow[] }

export function GraphLesson({ rows, points, ...presentation }: Props) {
  const [open, setOpen] = useState(false)
  const plan = useMemo(() => lessonOrder(rows, points), [rows, points])
  if (!plan) return null
  return <>
    <button type="button" className="gl-open" aria-haspopup="dialog" onClick={() => setOpen(true)}>
      <svg width="16" height="16" viewBox="0 0 20 20" aria-hidden="true">
        <path d="M5 3.6Q5 2 6.5 2.9L17 9.2Q18.2 10 17 10.8L6.5 17.1Q5 18 5 16.4Z" fill="currentColor"/>
      </svg>讲解模式
    </button>
    {open && createPortal(
      <LessonDialog {...presentation} plan={plan} close={() => setOpen(false)}/>,
      document.body,
    )}
  </>
}

function LessonDialog({ title, plan, close, figureLabel, children }: Presentation & { plan: Lesson; close: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null)
  const canvas = useRef<SVGGElement>(null)
  const notes = useRef<HTMLDivElement>(null)
  const next = useRef<HTMLButtonElement>(null)
  const [position, setPosition] = useState(0)
  const [overview, setOverview] = useState(false)
  const total = plan.steps.length
  const index = Math.min(position, total - 1)
  const step = useMemo(() => lessonStep(plan, index), [plan, index])
  const { row, parts } = step
  const figure = figureLabel(row.relationId)
  const last = index === total - 1
  const jump = (to: number) => setPosition(Math.max(0, Math.min(to, total - 1)))

  useLayoutEffect(() => {
    const el = dialog.current!
    el.showModal()
    next.current?.focus({ preventScroll: true })
    return () => el.close()
  }, [])

  // 用画面上实际可见的图元取景，给合框、连线折点和长标签留出边距。
  useLayoutEffect(() => {
    const layer = canvas.current!
    const { x, y, width, height } = layer.getBBox()
    const w = Math.max(310, width + 64)
    const h = Math.max(200, height + 54)
    layer.ownerSVGElement!.setAttribute('viewBox', [x + (width - w) / 2, y + (height - h) / 2, w, h].join(' '))
  }, [step, overview, children])

  useLayoutEffect(() => {
    notes.current!.scrollTop = 0
    // 回看后，原来的引用按钮可能已离开 DOM。让方向键继续作用于讲解窗口。
    if (!dialog.current!.contains(document.activeElement)) next.current?.focus({ preventScroll: true })
  }, [index])

  return <dialog ref={dialog} className="gl-dialog" aria-label="论证图讲解" data-own-motion
    onCancel={e => { e.preventDefault(); close() }}
    onKeyDown={e => {
      if (e.altKey || e.metaKey || e.ctrlKey || e.target instanceof HTMLSelectElement) return
      if (e.key === 'ArrowRight') jump(index + 1)
      else if (e.key === 'ArrowLeft') jump(index - 1)
      else return
      e.preventDefault()
      e.stopPropagation()
    }}>
    <header className="gl-header">
      <h2>论证图讲解</h2>
      <span title={title}>{title}</span>
      <button type="button" className="gl-close" onClick={close} aria-keyshortcuts="Escape">
        退出讲解 <svg width="16" height="16" viewBox="0 0 16 16" aria-hidden="true"><path d="m3 3 10 10M13 3 3 13" fill="none" stroke="currentColor" strokeWidth="1.6"/></svg>
      </button>
    </header>
    <div className="gl-content" data-kind={row.kind}>
      <div className="gl-figure" data-overview={overview}>
        <div className="gl-figure-bar">
          <span>第 {index + 1} 步 <span>/ {total}</span></span>
          <button type="button" onClick={() => setOverview(!overview)}>{overview ? '聚焦本步' : '查看全图'}</button>
        </div>
        <svg className="gl-chart" role="img" aria-label={step.explanation}>
          <g ref={canvas}>{children(step)}</g>
        </svg>
        <div className="gl-expression">
          {figure && <span>图中 {figure}</span>}<code>{row.expression}</code>
        </div>
      </div>
      <div className="gl-notes" ref={notes} tabIndex={0} aria-label="关系与原文">
        <div aria-live="polite" aria-atomic="true">
          <h3><span>{row.kind}</span>{names[row.kind]}</h3>
          <p>{step.explanation}</p>
        </div>
        {parts.map(({ role, label, point, child, jump: to }, i) => <div className="gl-part" key={i}>
          <div className="gl-role">
            {role}{parts.length > 1 && row.operands[0].role === 'MEMBER' && ' ' + (i + 1)}
            {point && <span data-group={elementGroup(point.type)}>{label}{point.type && ' · ' + typeLabel(point.type)}</span>}
          </div>
          {point ? (point.text ? <blockquote>{point.text}</blockquote> : <small>原文暂不可用</small>) :
            <button type="button" className="gl-reference" onClick={() => jump(to)}>
              <span>{label} <b>回看 ↗</b></span>
              <code>{child.expression}</code>
            </button>}
        </div>)}
      </div>
    </div>
    <footer className="gl-footer">
      <button type="button" disabled={!index} aria-keyshortcuts="ArrowLeft" onClick={() => jump(index - 1)}>上一步</button>
      {total <= 6 && <nav aria-label="讲解步骤">
        {plan.steps.map((item, n) => <button key={item.relationId} type="button"
          aria-current={n === index ? 'step' : undefined} onClick={() => jump(n)}>
          <span>{n + 1}</span>{names[item.kind]}
        </button>)}
      </nav>}
      <select className={total <= 6 ? 'gl-compact' : undefined} aria-label="跳到指定步骤" value={index}
        onChange={e => jump(Number(e.target.value))}>
        {plan.steps.map((item, n) => <option key={item.relationId} value={n}>
          {n + 1} · {names[item.kind]}{total > 6 ? '　' + item.expression : ''}
        </option>)}
      </select>
      <button type="button" className="gl-next" ref={next} aria-keyshortcuts={last ? undefined : 'ArrowRight'}
        onClick={last ? close : () => jump(index + 1)}>{last ? '结束讲解' : '下一步'}</button>
    </footer>
  </dialog>
}
