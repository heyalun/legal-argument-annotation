import { validInterval, type Interval } from './model'
import type { Candidate, DifferenceCode, RecordView, Report, Target } from './adjudication'
import type { ReasoningContext } from './workView'

export const differenceNames: Record<DifferenceCode, string> = {
  LABEL_MISMATCH: '标签不同', BOUNDARY_MISMATCH: '边界不同',
  ORDER_OR_OWNERSHIP_MISMATCH: '序号或归属不同', UNMATCHED_ELEMENT: '未匹配要素',
}
type Mark = Report['versions'][number]['elements'][number]
type Side = { user: string; mark: Mark }
type Conflict = { code: DifferenceCode; users: string[]; sides: Side[] }
export type HeatCell = Interval & {
  number: number
  marks: Side[]
  conflicts: Conflict[]
  codes: DifferenceCode[]
  multi: boolean
  unmatched: boolean
  impact: number
}
export type HeatMap = {
  cells: HeatCell[]
  users: string[]
  unmatched: number
  different: number
  multi: number
}
export type HeatFilter = 'ALL' | 'MULTI' | DifferenceCode

// The preview endpoint omits the saved report's revision metadata. Never guess
// coordinates when any returned version or pair cannot be verified.
type Pair = {
  leftUserId?: string; rightUserId?: string
  matches?: { left?: Partial<Mark>; right?: Partial<Mark>; differences?: string[] }[]
  unmatchedLeft?: Partial<Mark>[]; unmatchedRight?: Partial<Mark>[]
}
export type MapInput = {
  workId?: string; taskId?: string; docId?: string; cRev?: string; gRev?: string; dRev?: string
  reportId?: string; round?: string
  versions?: { userId?: string; elements?: Partial<Mark>[] }[]
  comparisons?: Pair[]
}

function indexAt(units: Interval[], position: number) {
  let lo = 0, hi = units.length
  while (lo < hi) {
    const mid = (lo + hi) >>> 1
    if (units[mid].end16 <= position) lo = mid + 1
    else hi = mid
  }
  return lo
}

// A three-way split requires three different labels on the same matched
// element, not three unrelated labels in one long cut unit.
function hasThreeLabels(conflicts: Conflict[]) {
  const neighbours = new Map<Side, Side[]>()
  for (const { code, sides } of conflicts) {
    if (code !== 'LABEL_MISMATCH') continue
    for (const side of sides) {
      const other = sides[0] === side ? sides[1] : sides[0]
      const previous = neighbours.get(side) ?? []
      if (previous.some(peer => peer.user !== other.user && peer.mark.typeCode !== other.mark.typeCode
          && peer.mark.start16 < other.mark.end16 && peer.mark.end16 > other.mark.start16)) return true
      previous.push(other)
      neighbours.set(side, previous)
    }
  }
  return false
}

export function buildHeatMap(source: ReasoningContext, report: MapInput): HeatMap | null {
  const { reasoningText: text, cutUnits: units } = source
  if (!source.workId || report.workId !== source.workId || report.round !== 'PROPOSITION'
      || !source.permissions?.adjudicateProposition || source.coordinateBasis !== 'REASONING_LOCAL'
      || !Array.isArray(units) || !units.length || !text) return null
  for (const key of ['taskId', 'docId', 'dRev', 'gRev', 'cRev'] as const) {
    if ((report.reportId || report[key] !== undefined) && report[key] !== source[key]) return null
  }
  if (units.some((u, i) => !validInterval(text, u) || u.start16 !== (i ? units[i - 1].end16 : 0))
      || units[units.length - 1].end16 !== text.length) return null
  const versions = report.versions ?? []
  const pairs = report.comparisons ?? []
  if (!Array.isArray(versions) || !Array.isArray(pairs) || versions.length < 2 ||
      pairs.length !== versions.length * (versions.length - 1) / 2) return null
  const cells: HeatCell[] = units.map((unit, i) => ({
    ...unit, number: i + 1, marks: [], conflicts: [], codes: [], multi: false, unmatched: false, impact: 0,
  }))
  const authors = new Map<string, Map<string, Side>>()
  const unmatched = new Set<Side>()
  const seen = new Set<string>()
  for (const { userId, elements } of versions) {
    if (!userId || authors.has(userId) || !Array.isArray(elements)) return null
    const sides = new Map<string, Side>()
    authors.set(userId, sides)
    for (const mark of elements) {
      if (!mark.elementId || !mark.typeCode || !mark.displayNo || sides.has(mark.elementId)
          || !validInterval(text, mark as Interval)) return null
      const side = { user: userId, mark: mark as Mark }
      sides.set(mark.elementId, side)
      for (let i = indexAt(units, side.mark.start16); i < units.length && units[i].start16 < side.mark.end16; i++) {
        cells[i].marks.push(side)
      }
    }
  }
  for (const pair of pairs) {
    const { leftUserId: a, rightUserId: b } = pair
    if (!a || !b || a === b || !authors.has(a) || !authors.has(b) || !Array.isArray(pair.matches)) return null
    const users = [a, b].sort()
    const key = JSON.stringify(users)
    if (seen.has(key)) return null
    seen.add(key)
    const used = new Set<Side>()
    function find(user: string, mark?: Partial<Mark>) {
      const side = mark?.elementId && authors.get(user)?.get(mark.elementId)
      if (!side || used.has(side) || side.mark.start16 !== mark?.start16 || side.mark.end16 !== mark.end16
          || side.mark.typeCode !== mark.typeCode || side.mark.displayNo !== mark.displayNo) return null
      used.add(side)
      return side
    }
    function append(code: DifferenceCode, sides: Side[]) {
      const start = Math.min(...sides.map(s => s.mark.start16))
      const end = Math.max(...sides.map(s => s.mark.end16))
      const conflict = { code, users, sides }
      for (let i = indexAt(units, start); i < units.length && units[i].start16 < end; i++) {
        cells[i].conflicts.push(conflict)
      }
    }
    for (const match of pair.matches) {
      const left = find(a, match.left), right = find(b, match.right)
      if (!left || !right || !Array.isArray(match.differences)) return null
      for (const code of new Set(match.differences)) {
        if (!Object.hasOwn(differenceNames, code) || code === 'UNMATCHED_ELEMENT') return null
        append(code as DifferenceCode, [left, right])
      }
    }
    for (const [user, marks] of [[a, pair.unmatchedLeft], [b, pair.unmatchedRight]] as const) {
      for (const mark of marks ?? []) {
        const side = find(user, mark)
        if (!side) return null
        unmatched.add(side)
        append('UNMATCHED_ELEMENT', [side])
      }
    }
    if (used.size !== authors.get(a)!.size + authors.get(b)!.size) return null
  }
  for (const cell of cells) {
    const matched = cell.conflicts.filter(c => c.code !== 'UNMATCHED_ELEMENT')
    cell.unmatched = matched.length !== cell.conflicts.length
    cell.codes = [...new Set(matched.map(c => c.code))]
    cell.multi = versions.length >= 3 && hasThreeLabels(matched)
    // Display priority only. Count distinct categories, never pairs or unmatched entries.
    cell.impact = new Set(matched.flatMap(c => c.users)).size * cell.codes.length
  }
  return { cells, users: [...authors.keys()], unmatched: unmatched.size,
    different: cells.filter(c => c.codes.length).length, multi: cells.filter(c => c.multi).length }
}

export function reviewQueue(map: HeatMap, filter: HeatFilter, prioritize: boolean) {
  const queue = map.cells.filter(c => filter === 'MULTI' ? c.multi : filter === 'ALL' ? c.conflicts.length
    : filter === 'UNMATCHED_ELEMENT' ? c.unmatched : c.codes.includes(filter))
  if (prioritize) queue.sort((a, b) => Number(b.multi) - Number(a.multi) || b.impact - a.impact || a.number - b.number)
  return queue
}

export function cellLabel(cell: HeatCell) {
  const labels = cell.codes.map(c => differenceNames[c])
  if (cell.multi) labels.unshift('多方分歧')
  if (cell.unmatched) labels.push('未匹配要素')
  return labels.join('、') || (cell.marks.length ? '一致' : '无可比要素')
}

function addresses(t: Target, diff: Conflict) {
  return t.differenceCode === diff.code && t.versionUserIds.length === diff.users.length
    && diff.users.every(user => t.versionUserIds.includes(user))
}

export function conflictFor(cell: HeatCell, candidate: Candidate) {
  return cell.conflicts.find(diff => addresses(candidate, diff)
    && diff.sides.some(s => s.user === candidate.sideUser && s.mark.elementId === candidate.elementId))
}

function targetKey(code: DifferenceCode, users: string[], id: string) {
  return JSON.stringify([code, [...users].sort(), id])
}

// A decision only belongs to its official report. A closed discussion, unsaved
// edit, or decision about just one pair of a three-way conflict cannot finish it.
export function reviewProgress(map: HeatMap, report: Report, record: RecordView) {
  const saved = new Set<number>()
  const resolved = new Set<Conflict>()
  if (!report.current || !report.reportId || record.workId !== report.workId || record.round !== report.round
      || !report.submissionSetDigest || record.reportId !== report.reportId
      || record.submissionSetDigest !== report.submissionSetDigest) return { saved, resolved }
  const byTarget = new Map<string, Set<Conflict>>()
  for (const diff of new Set(map.cells.flatMap(c => c.conflicts))) {
    for (const { mark } of diff.sides) {
      const key = targetKey(diff.code, diff.users, mark.elementId)
      if (!byTarget.has(key)) byTarget.set(key, new Set())
      byTarget.get(key)!.add(diff)
    }
  }
  const find = (t: Target) => byTarget.get(targetKey(t.differenceCode, t.versionUserIds, t.elementId))
  for (const item of record.items) {
    const targets = find(item)
    if (!targets) continue
    // Local IDs can be reused in two submissions. Never infer two decisions
    // from one ambiguous redraw. An adopted submission identifies its side.
    if (item.method === 'REDRAW' && targets.size === 1) targets.forEach(diff => resolved.add(diff))
    if (item.method === 'ADOPT_ANNOTATOR' && item.sourceSubmissionId) {
      const user = report.versions.find(v => v.submissionId === item.sourceSubmissionId)?.userId
      for (const diff of targets) {
        if (diff.sides.some(s => s.user === user && s.mark.elementId === item.elementId)) resolved.add(diff)
      }
    }
  }
  for (const issue of [...record.difficultIssues, ...record.handoverOpenIssues]) {
    if (issue.status === 'OPEN') find(issue)?.forEach(diff => resolved.delete(diff))
  }
  for (const cell of map.cells) {
    if (cell.conflicts.length && cell.conflicts.every(diff => resolved.has(diff))) {
      saved.add(cell.number)
    }
  }
  return { saved, resolved }
}
