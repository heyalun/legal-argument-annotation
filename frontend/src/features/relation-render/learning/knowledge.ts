export type Jump = { knowledgePointId: string; gRev: string }
export const anchors = {
  '要素类型': 'data-element',
  '关系类型': 'data-relation-code',
  '图示符号': 'data-symbol',
} as const
export type KnowledgePoint = Jump & { entryKey: keyof typeof anchors; code: string }

// The report supplies the revision. Only offer links from its authorized directory.
export function knowledgePointHref(gRev: string, allowed: ReadonlySet<string>) {
  return (knowledgePointId: string) => gRev.trim() && knowledgePointId.trim() && allowed.has(knowledgePointId)
    ? '#/teaching/learning?' + new URLSearchParams({ gRev, knowledgePointId })
    : undefined
}

export function learningJump(query: URLSearchParams): Jump | undefined {
  if (!query.has('knowledgePointId') && !query.has('gRev')) return
  const one = (key: string) => query.getAll(key).length === 1 ? query.get(key)! : ''
  return { knowledgePointId: one('knowledgePointId'), gRev: one('gRev') }
}
