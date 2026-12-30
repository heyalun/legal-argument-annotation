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
