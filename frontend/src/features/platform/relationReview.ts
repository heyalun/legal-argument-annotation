import type { Snapshot } from '../relation-render/adjudication/read'
import { matchingCandidate, type Candidate, type RecordView, type Report } from './relationAdjudication'

export type ReviewRow = Snapshot['rows'][number]

// A relation ID is local to one submission. A valid shortcut must match
// both users, the selected version, code and ordered signature.
export function relationReview(report: Report, record: RecordView, candidates: Candidate[]) {
  const linked = report.current && report.reportId === record.reportId && report.workId === record.workId
    && record.round === 'RELATION' && report.round === record.round && report.submissionSetDigest
    && record.submissionSetDigest === report.submissionSetDigest
  const key = (code: string, users: string[], side: string, relationId?: string) =>
    JSON.stringify([code, [...users].sort(), side, relationId])
  const bySide = new Map(candidates.map(c => [key(c.differenceCode, c.versionUserIds, c.sideUser, c.relationId), c]))
  function optionsFor(row: ReviewRow) {
    const users = [row.a.userId, row.b.userId]
    const choices: Candidate[] = []
    for (const [user, side] of [[row.a, row.left], [row.b, row.right]] as const) {
      if (!side) continue
      const c = bySide.get(key(row.code, users, user.userId, side.relationId))
      if (!c || c.submissionId !== user.submissionId || !c.signature
          || c.signature.type !== side.signature.type
          || JSON.stringify(c.signature.operands) !== JSON.stringify(side.signature.operands)) return []
      choices.push(c)
    }
    return choices
  }
  const open = [...record.difficultIssues, ...record.handoverOpenIssues].filter(issue => issue.status === 'OPEN')
  function isSaved(row: ReviewRow) {
    if (!linked) return false
    const choices = optionsFor(row)
    return choices.length > 0 && !open.some(issue => matchingCandidate(issue, choices))
      && record.items.some(item => item.versionUserIds.length === 2 &&
        (item.method === 'REDRAW' || (item.method === 'ADOPT_ANNOTATOR' && item.sourceSubmissionId))
        && matchingCandidate(item, choices, item.sourceSubmissionId))
  }
  return { optionsFor, isSaved }
}
