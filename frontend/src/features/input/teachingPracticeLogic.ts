export type SpanUnit = {
  index: number
  start16: number
  end16: number
  text: string
}

export type PracticeElementLike = {
  elementId: string
  displayNo: number
  start16: number
  end16: number
  typeCode: string
  quote?: string
}

export type PracticeRelationLike = {
  relationId: string
  kind: 'S' | 'A' | 'J' | 'M' | 'I'
  expression?: string
  operands: { role: string; kind: 'PROPOSITION' | 'RELATION'; id: string }[]
}

const BREAK_CHARS = new Set(['。', '；', ';', '，', ',', '！', '？', '!', '?', '\n'])
const TERMINAL_CHARS = new Set(['。', '；', ';', '！', '？', '!', '?'])
const QUOTE_PAIRS: Record<string, string> = {
  '“': '”',
  '「': '」',
  '『': '』',
  '‘': '’',
  '"': '"',
}

/** 按句号、分号、逗号与换行切出可点选的原文分句，区间使用 UTF-16 半开坐标。 */
export function splitReasoningUnits(text: string): SpanUnit[] {
  const units: SpanUnit[] = []
  if (!text) return units
  const stack: string[] = []
  let start = 0
  const push = (end: number) => {
    if (end <= start) return
    units.push({ index: units.length + 1, start16: start, end16: end, text: text.slice(start, end) })
    start = end
  }
  for (let i = 0; i < text.length; ) {
    const ch = text[i]
    if (QUOTE_PAIRS[ch]) {
      stack.push(QUOTE_PAIRS[ch])
      i += 1
      continue
    }
    if (stack.length > 0 && stack[stack.length - 1] === ch) {
      stack.pop()
      i += 1
      if (stack.length === 0 && i > 1 && TERMINAL_CHARS.has(text[i - 2])) {
        push(i)
      }
      continue
    }
    i += 1
    if (stack.length === 0 && BREAK_CHARS.has(ch)) {
      push(i)
    }
  }
  push(text.length)
  return units.map((unit, index) => ({ ...unit, index: index + 1 }))
}

export function elementQuote(
  element: Pick<PracticeElementLike, 'start16' | 'end16' | 'quote'>,
  reasoningText: string,
): string {
  return element.quote ?? reasoningText.slice(element.start16, element.end16)
}

export function truncateQuote(value: string, limit = 28): string {
  const compact = value.replace(/\s+/g, ' ').trim()
  const chars = Array.from(compact)
  return chars.length > limit ? `${chars.slice(0, limit).join('')}…` : compact
}

export function relationHint(kind: PracticeRelationLike['kind']): string {
  switch (kind) {
    case 'S':
      return '支持：起点是支持者（理由/前提），终点是被支持的结论。'
    case 'A':
      return '反对：起点是反对者，终点是被反对的命题或支持关系。'
    case 'J':
      return '组合：多个成员共同构成一个结论，按成员顺序选择至少两个端点。'
    case 'M':
      return '匹配：起点须为个别判断（S 类），终点须为一般判断（G 类），严格保留个别→一般方向。'
    case 'I':
      return '同一：多个表述指向同一命题，按成员顺序选择至少两个端点。'
  }
}

export function relationReadable(
  relation: PracticeRelationLike,
  elements: readonly PracticeElementLike[],
  relations: readonly PracticeRelationLike[],
  reasoningText: string,
): string {
  const elementById = new Map(elements.map((element) => [element.elementId, element]))
  const relationById = new Map(relations.map((row) => [row.relationId, row]))
  const label = (kind: 'PROPOSITION' | 'RELATION', id: string): string => {
    if (kind === 'RELATION') {
      return relationById.get(id)?.expression || `#${id}`
    }
    const element = elementById.get(id)
    if (!element) return id
    const quote = truncateQuote(elementQuote(element, reasoningText), 22)
    return quote ? `p${element.displayNo}「${quote}」` : `p${element.displayNo}`
  }
  const parts = relation.operands.map((operand) => label(operand.kind, operand.id))
  const joiner = relation.kind === 'J' || relation.kind === 'I' ? ' + ' : ' → '
  const expression = relation.expression || `${relation.kind}(${parts.join(', ')})`
  return parts.length > 0 ? `${expression}（${parts.join(joiner)}）` : expression
}

export type AttemptPolicy = 'SINGLE' | 'MULTI_BEST' | 'MULTI_LATEST'

/** 提交次数策略为「仅一次」时固定为 1，其余策略限制在 1~10。 */
export function resolveMaxAttempts(policy: AttemptPolicy, rawMaxAttempts: string): number {
  const parsed = Number.parseInt(rawMaxAttempts, 10)
  if (!Number.isFinite(parsed)) return 1
  const clamped = Math.max(1, Math.min(10, parsed))
  return policy === 'SINGLE' ? 1 : clamped
}

/** 输入大于 1 的最大提交次数时，自动从「仅一次」切到「多次取最高」。 */
export function nextAttemptPolicy(policy: AttemptPolicy, rawMaxAttempts: string): AttemptPolicy {
  const parsed = Number.parseInt(rawMaxAttempts, 10)
  return policy === 'SINGLE' && Number.isFinite(parsed) && parsed > 1 ? 'MULTI_BEST' : policy
}

export function typeLabel(code: string, labels: readonly { code: string; nameZh: string }[]): string {
  const found = labels.find((item) => item.code === code)
  return found ? `${code} · ${found.nameZh}` : code
}
