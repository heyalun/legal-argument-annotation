import { useEffect, useMemo, useRef, useState } from 'react'
import { stateLabel } from '../stages'
import { docLabel, errorText, loadSource, matchesQuote, selectedSpan, sourceSpans } from './model'
import type { DocumentScope, Quote, Source, Span } from './model'

type Props = {
  taskId: string
  work: DocumentScope
  quote?: Quote
  onPick?: (quote: Quote) => void
  onBack: () => void
}

export function QuoteReader({ taskId, work, quote, onPick, onBack }: Props) {
  const [source, setSource] = useState<Source>()
  const [error, setError] = useState('')
  const [revision, reload] = useState(0)
  const [picked, setPicked] = useState<Span | undefined>(quote)
  const textRoot = useRef<HTMLDivElement>(null)
  const mark = useRef<HTMLElement>(null)
  const spans = useMemo(() => source ? sourceSpans(source) : [], [source])

  useEffect(() => {
    let valid = true
    loadSource(taskId, work.workId).then(data => {
      if (!valid) return
      if (data.workId !== work.workId || data.dRev !== work.dRev || (quote && !matchesQuote(data, quote))) {
        setError('文书版本或原文已变化，无法核实这段引文。')
        return
      }
      setSource(data)
    }).catch(e => { if (valid) setError(errorText(e)) })
    return () => { valid = false }
  }, [taskId, work.workId, work.dRev, quote, revision])

  useEffect(() => {
    if (!source || !quote) return
    const el = mark.current ?? textRoot.current?.querySelector('[data-picked="true"]')
    el?.scrollIntoView({ block: 'center' })
  }, [source, quote])

  useEffect(() => {
    if (!onPick || !source) return
    function track() {
      const range = textRoot.current && selectedSpan(textRoot.current, window.getSelection())
      if (range) setPicked(range)
    }
    document.addEventListener('selectionchange', track)
    return () => document.removeEventListener('selectionchange', track)
  }, [onPick, source])

  const excerpt = picked && source ? source.text.slice(picked.start16, picked.end16) : ''
  const invalid = !excerpt.trim() || excerpt.length > 500
  return <>
    <div className="td-reader-head">
      <h3>{docLabel(work)}</h3>
      <p>{stateLabel(work.state)} · 裁判理由</p>
      {onPick && <p>点选整句，或拖选一段原文。只会引用选中的文字。</p>}
    </div>
    {error ? <div className="td-empty">
      <p role="alert">{error}</p>
      {quote && <blockquote>{quote.text}</blockquote>}
      <button type="button" onClick={() => { setError(''); reload(n => n + 1) }}>重试</button>
    </div> : !source ? <p role="status" className="td-empty">正在读取原文…</p>
    : <div className="td-reader" ref={textRoot} tabIndex={0} aria-label="裁判理由原文">
      {onPick ? spans.map(span => {
        const { start16, end16 } = span
        const part = source.text.slice(start16, end16)
        if (!part.trim()) return part
        return <span key={start16} role="button" tabIndex={0}
          data-picked={picked && picked.start16 === start16 && picked.end16 === end16}
          onClick={() => {
            const range = textRoot.current && selectedSpan(textRoot.current, window.getSelection())
            setPicked(range || span)
          }}
          onKeyDown={e => {
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault()
              setPicked(span)
            }
          }}>{part}</span>
      }) : quote && <>
        {source.text.slice(0, quote.start16)}<mark ref={mark}>{quote.text}</mark>{source.text.slice(quote.end16)}
      </>}
    </div>}
    {onPick && source && <div className="td-pick-summary">
      <strong>{!excerpt.trim() ? '请先选择原文' : excerpt.length > 500 ? '引文过长，请缩短到 500 字以内' : '已选原文'}</strong>
      {excerpt.trim() && <blockquote>{excerpt}</blockquote>}
    </div>}
    <div className="td-footer">
      <button type="button" onClick={onBack}>{onPick ? '取消' : '返回讨论'}</button>
      {onPick && source && <button type="button" className="td-primary" disabled={invalid}
        onClick={() => { if (picked) onPick({ ...picked, text: excerpt, dRev: source.dRev }) }}>引用所选原文</button>}
    </div>
  </>
}
