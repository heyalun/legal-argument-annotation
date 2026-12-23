import dictionary from '../../../../contracts/input/label-dictionary.json'

export type Interval = { start16: number; end16: number }
export type Element = Interval & {
  elementId: string
  displayNo: number
  typeCode: string
  quoteHash?: string
  reason?: string
  flags?: string[]
  sourceRefs?: { fromElementIds?: string[]; fromSubmissionIds?: string[] }
}

/** Only a server-authorized, reasoning-local binding may supply this context. */
export type AnnotationSource = {
  workId: string
  docId: string
  dRev: string
  gRev: string
  cRev: string
  coordinateBasis: 'REASONING_LOCAL'
  reasoningText: string
  cutUnits: (Interval & { unitId: string })[]
  enabledLabelCodes: string[]
}

export function availableLabels(source: AnnotationSource) {
  return dictionary.labels.filter((label) => source.enabledLabelCodes.includes(label.code))
}

function splitsSurrogate(text: string, index: number): boolean {
  return index > 0 && index < text.length
    && text.charCodeAt(index - 1) >= 0xd800 && text.charCodeAt(index - 1) <= 0xdbff
    && text.charCodeAt(index) >= 0xdc00 && text.charCodeAt(index) <= 0xdfff
}

export function validInterval(text: string, range: Interval): boolean {
  const { start16, end16 } = range
  return Number.isInteger(start16) && Number.isInteger(end16)
    && start16 >= 0 && end16 <= text.length && start16 < end16
    && !splitsSurrogate(text, start16) && !splitsSurrogate(text, end16)
}

export function renumber(elements: Element[]): Element[] {
  return [...elements].sort((a, b) => a.start16 - b.start16 || a.end16 - b.end16)
    .map((element, index) => ({ ...element, displayNo: index + 1 }))
}

export function addElement(
  source: AnnotationSource, elements: Element[], range: Interval, id: string,
): Element[] {
  if (!validInterval(source.reasoningText, range)) throw new Error('请选择合法的原文区间')
  if (elements.some((element) => element.elementId === id
    || range.start16 < element.end16 && element.start16 < range.end16)) {
    throw new Error('所选区间与已有要素重叠')
  }
  return renumber([...elements, { ...range, elementId: id, displayNo: 0, typeCode: '',
    flags: ['UNLABELED_PENDING'] }])
}

export function relabel(element: Element, typeCode: string): Element {
  const flags = (element.flags ?? []).filter((flag) => flag !== 'UNLABELED_PENDING')
  if (!typeCode) flags.push('UNLABELED_PENDING')
  return { ...element, typeCode, flags }
}

export function splitElement(
  source: AnnotationSource, elements: Element[], id: string, at: number, ids: [string, string],
): Element[] {
  const element = elements.find((item) => item.elementId === id)
  if (!element || !validInterval(source.reasoningText, { start16: element.start16, end16: at })
    || !validInterval(source.reasoningText, { start16: at, end16: element.end16 })) {
    throw new Error('拆分点必须位于要素内部的合法 UTF-16 边界')
  }
  const remaining = elements.filter((item) => item.elementId !== id)
  const shared = { typeCode: '', displayNo: 0, flags: ['UNLABELED_PENDING'],
    sourceRefs: { ...element.sourceRefs, fromElementIds: [element.elementId] } }
  return renumber([...remaining,
    { ...shared, elementId: ids[0], start16: element.start16, end16: at },
    { ...shared, elementId: ids[1], start16: at, end16: element.end16 }])
}

export function mergeElements(elements: Element[], ids: [string, string], newId: string): Element[] {
  const ordered = renumber(elements)
  const index = ordered.findIndex((element) => element.elementId === ids[0])
  const left = ordered[index], right = ordered[index + 1]
  if (!left || !right || right.elementId !== ids[1] || left.end16 !== right.start16) {
    throw new Error('仅能合并相邻且连续的要素')
  }
  const sourceRefs = { fromElementIds: ids, fromSubmissionIds: [...new Set([
    ...(left.sourceRefs?.fromSubmissionIds ?? []), ...(right.sourceRefs?.fromSubmissionIds ?? []),
  ])] }
  return renumber([...ordered.filter((item) => !ids.includes(item.elementId)),
    { elementId: newId, displayNo: 0, start16: left.start16, end16: right.end16,
      typeCode: '', flags: ['UNLABELED_PENDING'], sourceRefs }])
}

export function submissionProblems(source: AnnotationSource, elements: Element[]): string[] {
  const labels = availableLabels(source)
  const allowed = new Set(labels.map((label) => label.code))
  const propositions = new Set(labels.filter((label) => label.kind === 'PROPOSITION').map((label) => label.code))
  const problems: string[] = []
  if (!elements.some((element) => propositions.has(element.typeCode))) problems.push('至少须有一个命题要素')
  const ids = new Set<string>()
  for (const [i, element] of renumber(elements).entries()) {
    if (!element.elementId || ids.has(element.elementId)) problems.push('要素 ID 缺失或重复')
    ids.add(element.elementId)
    if (!allowed.has(element.typeCode)) problems.push('要素 ' + (i + 1) + ' 的标签缺失或未启用')
    if (!validInterval(source.reasoningText, element)) problems.push('要素 ' + (i + 1) + ' 原文区间无效')
  }
  return problems
}

async function quoteHash(text: string): Promise<string> {
  const bytes = new TextEncoder().encode(text)
  const hash = await crypto.subtle.digest('SHA-256', bytes)
  return Array.from(new Uint8Array(hash), (value) => value.toString(16).padStart(2, '0')).join('')
}

export async function verifyFrozenQuotes(source: AnnotationSource, elements: Element[]): Promise<void> {
  const labels = new Set(availableLabels(source).map((label) => label.code))
  const ids = new Set<string>()
  for (const [index, element] of elements.entries()) {
    if (!element.elementId || ids.has(element.elementId) || !labels.has(element.typeCode)
      || element.displayNo !== index + 1 || !validInterval(source.reasoningText, element)
      || (index > 0 && element.start16 < elements[index - 1].start16)) {
      throw new Error('冻结要素 ' + (index + 1) + ' 的标识、标签或原文区间无效')
    }
    ids.add(element.elementId)
    const hash = await quoteHash(source.reasoningText.slice(element.start16, element.end16))
    if (hash !== element.quoteHash) {
      throw new Error('冻结要素 ' + element.elementId + ' 的原文引文哈希不一致')
    }
  }
}

export async function serializeDraft(source: AnnotationSource, elements: Element[]) {
  return { elements: await Promise.all(renumber(elements).map(async (element) => {
    if (!validInterval(source.reasoningText, element)) throw new Error('原文区间无效')
    return { ...element, quoteHash: await quoteHash(source.reasoningText.slice(element.start16, element.end16)) }
  })) }
}
