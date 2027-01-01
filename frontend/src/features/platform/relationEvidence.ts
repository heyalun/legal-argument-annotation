import { canonicalSignature, parseSignature, type SignatureNode } from './relationDraft'

type RawSignature = { type?: string; operands?: unknown[] }

// Nested operands are length-prefixed. A substring search confuses P1 and P10
// and cannot safely recover the endpoints of a relation within a relation.
function decode(s?: RawSignature | null) {
  if (!s?.type || !Array.isArray(s.operands) || !s.operands.every(v => typeof v === 'string')) return null
  try { return parseSignature({ type: s.type, operands: s.operands }) }
  catch { return null }
}

export function referenceIds(...signatures: (RawSignature | undefined | null)[]) {
  const ids = new Set<string>()
  function collect(node: SignatureNode) {
    for (const operand of node.operands) {
      if (operand.kind === 'PROPOSITION') ids.add(operand.id)
      else collect(operand.node)
    }
  }
  for (const signature of signatures) {
    const root = decode(signature)
    if (root) collect(root)
  }
  return ids
}

export function relationKey(signature?: RawSignature | null) {
  const root = decode(signature)
  return root ? canonicalSignature(root) : null
}

// Count a report row once per referenced proposition, including nested operands.
// If a reference cannot be checked, keep the original report navigation intact.
export function relationHotspots(
  rows: readonly { key: string; left?: { signature: RawSignature } | null; right?: { signature: RawSignature } | null }[],
  quotes: readonly { elementId: string; displayNo: number; text: string }[] | null,
) {
  if (!quotes?.length || !rows.length) return []
  const spots = new Map(quotes.map(q => [q.elementId, { ...q, rows: new Set<string>() }]))
  for (const row of rows) {
    const refs = new Set<string>()
    for (const side of [row.left, row.right]) {
      if (!side) continue
      const ids = referenceIds(side.signature)
      if (!ids.size) return []
      for (const id of ids) refs.add(id)
    }
    for (const id of refs) {
      const spot = spots.get(id)
      if (!spot) return []
      spot.rows.add(row.key)
    }
  }
  return [...spots.values()].filter(s => s.rows.size).sort((a, b) => a.displayNo - b.displayNo)
}
