import type { AnnotationSource, Element, Interval } from './model'

/** Gaps come from the immutable unified cut. Do not materialize them as annotations. */
export type SentenceRow = Interval & { unit: number; lastUnit: number; item?: Element }

export function sentenceRows(source: AnnotationSource, ordered: Element[]): SentenceRow[] {
  const units = source.cutUnits
  const rows: SentenceRow[] = []
  let unit = 0, cursor = 0
  function seek(at: number) {
    while (unit + 1 < units.length && units[unit].end16 <= at) unit++
    return unit + 1
  }
  function gap(to: number) {
    while (cursor < to) {
      const number = seek(cursor)
      const end16 = Math.min(to, units[unit]?.end16 ?? to)
      if (end16 <= cursor) throw new Error('切分单元未覆盖裁判理由，请刷新后重试。')
      rows.push({ start16: cursor, end16, unit: number, lastUnit: number })
      cursor = end16
    }
  }
  for (const item of ordered) {
    gap(item.start16)
    const number = seek(item.start16)
    rows.push({ start16: item.start16, end16: item.end16, unit: number, lastUnit: seek(item.end16 - 1), item })
    cursor = Math.max(cursor, item.end16)
  }
  gap(source.reasoningText.length)
  return rows
}

export function rowName(row: SentenceRow) {
  return '分句 ' + row.unit + (row.lastUnit === row.unit ? '' : '–' + row.lastUnit)
}

// Textarea selection uses LF even when the bound document has CRLF.
export function nativeOffset(text: string, offset: number) {
  return text.slice(0, offset).replace(/\r\n/g, '\n').length
}

export function sourceOffset(text: string, nativeOffset: number) {
  let offset = nativeOffset
  for (let at = text.indexOf('\r\n'); at !== -1 && at < offset; at = text.indexOf('\r\n', at + 2)) offset++
  return offset
}


/** A number such as 11000 is a text query. Only #N addresses a cut unit. */
export function findSentences(text: string, rows: SentenceRow[], query: string) {
  const term = query.trim().toLowerCase()
  if (!term) return []
  const number = /^#([1-9]\d*)$/.exec(term)
  return rows.filter(part => number
    ? part.unit <= Number(number[1]) && part.lastUnit >= Number(number[1])
    : text.slice(part.start16, part.end16).toLowerCase().includes(term))
}
