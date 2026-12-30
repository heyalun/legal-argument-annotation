import { elementGroup } from '../../../elementGroup'
import { keyOf, type Point } from './model'

/** Quotes are verified by discover(). Retain the interval when no verified quotation was returned. */
export function readingText(text: string) {
  const index = text.lastIndexOf('　原文区间 [')
  return index > 0 ? text.slice(0,index) : text
}

export function FrozenChoices({ points, keys = [], group, slot, choose, submitted, revision }: {
  points: readonly Point[]
  keys?: string[]
  group?: boolean
  slot?: number
  choose?: (point: Point) => (() => void) | undefined
  submitted?: boolean
  revision?: string
}) {
  return <section className="rr-source pp-paper">
    <div className="pp-line">
      <h3>已冻结命题</h3>
      {!choose && <span className="badge badge-locked">只读</span>}
      <span className="pp-hint">{points.length} 个要素{revision && <span title={revision}> · 版本 {revision.length > 16 ? revision.slice(0,12) + '…' : revision}</span>}</span>
    </div>
    <p className="next-step-note">{choose ? (group ? '点选多个成员，再次点击可取消。' :
      (slot === 0 ? '点选起点，再选择终点。' : '请选择终点，或再次点击已选项取消。')) + ' 灰色项不可用。' :
      submitted ? '已提交，当前仅供查阅。' : '非命题要素不能作为关系端点。'}</p>
    <div className="rr-point-list" tabIndex={0} aria-label="按原文顺序查看冻结要素">
      {points.map(point => {
        const idx = keys.indexOf(keyOf({kind:'PROPOSITION',id:point.id}))
        const action = choose?.(point)
        const content = <>
          <span className="pp-tag" data-element={elementGroup(point.type)}>P{point.seq} · {point.type}</span>
          <span className="rr-quote">{readingText(point.text)}</span>
          {idx >= 0 && <b>{group ? '成员' : idx ? '终点' : '起点'}</b>}
        </>
        return choose ? <button type="button" key={point.id} data-point={point.seq} aria-pressed={idx >= 0}
          disabled={!action} onClick={action} title={point.text}>{content}</button>
          : <div key={point.id} title={point.text}>{content}</div>
      })}
    </div>
  </section>
}
