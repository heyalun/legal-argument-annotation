type Signature = Readonly<{ type: string; operands: readonly string[] }>
type Side = Readonly<{ signature: Signature }>
type RelationImpactRow = Readonly<{
  key: string
  a: Readonly<{ userId: string }>
  b: Readonly<{ userId: string }>
  code: 'DIRECTION_OR_TARGET_MISMATCH' | 'RELATION_TYPE_MISMATCH' | 'RELATION_MISSING_OR_EXTRA'
  left: Side | null
  right: Side | null
}>

type ReportBinding = Readonly<{ reportId: string; pRev: string; submissionSetDigest: string }>
export type RelationImpactRanking = ReportBinding & Readonly<{ ranking: readonly string[] }>

const unordered = (type: string) => type === 'J' || type === 'I'

function signatureKey(signature: Signature): string {
  const { type, operands } = signature
  return JSON.stringify([type, unordered(type) ? [...operands].sort() : operands])
}

function magnitude(code: RelationImpactRow['code'], left: Signature | null, right: Signature | null): number {
  if (code !== 'DIRECTION_OR_TARGET_MISMATCH' || !left || !right) return 1
  if (unordered(left.type)) {
    const rightMembers = new Set(right.operands)
    const common = left.operands.filter(operand => rightMembers.has(operand)).length
    return Math.max(left.operands.length, right.operands.length) - common
  }
  const slots = Math.max(left.operands.length, right.operands.length)
  let changed = 0
  for (let i = 0; i < slots; i++) {
    if (left.operands[i] !== right.operands[i]) changed++
  }
  return changed
}

/** Ranks validated location rows from one current report, in their original order for ties. */
export function rankRelationDifferences(
  { reportId, pRev, submissionSetDigest }: ReportBinding,
  rows: readonly RelationImpactRow[],
): RelationImpactRanking | null {
  if (!reportId || !pRev || !submissionSetDigest) return null

  const groups = new Map<string, { participants: Set<string>; magnitude: number }>()
  const rowsByKey = new Map<string, { participants: Set<string>; magnitude: number }>()
  for (const { key, a, b, code, left, right } of rows) {
    if (!key || rowsByKey.has(key)) return null
    const signatures = [left, right].flatMap(side => side ? [signatureKey(side.signature)] : []).sort()
    const groupKey = JSON.stringify([code, signatures])
    let group = groups.get(groupKey)
    if (!group) {
      group = { participants: new Set(), magnitude: magnitude(code, left?.signature ?? null, right?.signature ?? null) }
      groups.set(groupKey, group)
    }
    group.participants.add(a.userId)
    group.participants.add(b.userId)
    rowsByKey.set(key, group)
  }

  // Stable sort keeps report order across equally scored rows, even from different groups.
  const ranking = [...rowsByKey]
    .map(([key, group]) => ({ key, score: group.participants.size * group.magnitude }))
    .sort((a, b) => b.score - a.score)
    .map(({ key }) => key)
  return { reportId, pRev, submissionSetDigest, ranking }
}
