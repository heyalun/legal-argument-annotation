import { apiRequest, getActorId } from '../../api/client'
import type { ReasoningContext } from './workView'

export type DifferenceCode = 'LABEL_MISMATCH' | 'BOUNDARY_MISMATCH' | 'ORDER_OR_OWNERSHIP_MISMATCH' | 'UNMATCHED_ELEMENT'
type ComparedElement = { elementId: string; displayNo: number; typeCode: string; start16: number; end16: number }
type Pair = { leftUserId: string; rightUserId: string
  matches: { left: ComparedElement; right: ComparedElement; differences: DifferenceCode[] }[]
  unmatchedLeft: ComparedElement[]; unmatchedRight: ComparedElement[] }
export type Report = { reportId: string; workId: string; taskId: string; docId: string; dRev: string
  gRev: string; cRev: string; round: string; current: boolean; submissionSetDigest: string
  versions: { userId: string; submissionId?: string; elements: ComparedElement[] }[]; comparisons: Pair[] }
export type Target = { targetKind: 'ELEMENT'; differenceCode: DifferenceCode; elementId: string; versionUserIds: string[] }
export type Candidate = Target & { key: string; label: string; sideUser: string; submissionId?: string; blocked: boolean }
export type Item = Target & { recordId?: string; method: 'ADOPT_ANNOTATOR' | 'REDRAW'
  sourceSubmissionId?: string | null; guideClauses: string[]; reason: string; decidedAt?: string }
export type Issue = Target & { issueId?: string; title: string; description: string; status: 'OPEN' | 'RESOLVED'
  resolution?: string | null; guideClauses: string[]; sourceAdjudicatorId?: string; sourceRecordId?: string }
export type RecordView = { workId: string; round: string; adjudicatorId: string; exists: boolean
  etag: string; revision: number; reportId: string | null; submissionSetDigest: string | null
  items: Item[]; difficultIssues: Issue[]; handoverOpenIssues: Issue[]; savedAt: string | null }
export type RecordPayload = { reportId: string; items: Item[]; difficultIssues: Issue[] }

const labels: Record<DifferenceCode, string> = {
  LABEL_MISMATCH: '标签差异', BOUNDARY_MISMATCH: '边界差异',
  ORDER_OR_OWNERSHIP_MISMATCH: '序号或归属差异', UNMATCHED_ELEMENT: '未匹配要素',
}

function targetKey(target: Target): string {
  return JSON.stringify([target.differenceCode, target.elementId, [...target.versionUserIds].sort()])
}

export function candidatesFor(report: Report, actorId: string): Candidate[] {
  const entries: Candidate[] = []
  for (const pair of report.comparisons) {
    const users = [pair.leftUserId, pair.rightUserId]
    function add(element: ComparedElement, code: DifferenceCode, sideUser: string) {
      if (!element?.elementId || !(code in labels)) return
      const target: Target = { targetKind: 'ELEMENT', differenceCode: code, elementId: element.elementId, versionUserIds: users }
      entries.push({ ...target, key: JSON.stringify([targetKey(target), sideUser]),
        label: labels[code] + ' · ' + users.join(' / ') + ' · ' + sideUser + ' #' + element.displayNo
          + ' ' + element.typeCode + ' [' + element.start16 + ', ' + element.end16 + ') · ' + element.elementId,
        sideUser, submissionId: report.versions.find(version => version.userId === sideUser)?.submissionId,
        blocked: users.includes(actorId) })
    }
    for (const match of pair.matches ?? []) {
      for (const code of match.differences ?? []) {
        add(match.left, code, pair.leftUserId)
        add(match.right, code, pair.rightUserId)
      }
    }
    for (const element of pair.unmatchedLeft ?? []) add(element, 'UNMATCHED_ELEMENT', pair.leftUserId)
    for (const element of pair.unmatchedRight ?? []) add(element, 'UNMATCHED_ELEMENT', pair.rightUserId)
  }
  // The server checks every matched difference involving this element ID/code before allowing a co-role actor.
  const blocked = new Set(entries.filter(entry => entry.blocked).map(entry => JSON.stringify([entry.differenceCode, entry.elementId])))
  return [...new Map(entries.map(entry => [entry.key, { ...entry,
    blocked: blocked.has(JSON.stringify([entry.differenceCode, entry.elementId])) }])).values()]
}

export function targetOf(candidate: Candidate): Target {
  return { targetKind: candidate.targetKind, differenceCode: candidate.differenceCode,
    elementId: candidate.elementId, versionUserIds: [...candidate.versionUserIds] }
}

export function matchingCandidate(target: Target, candidates: Candidate[], sourceSubmissionId?: string | null) {
  return candidates.find(candidate => !candidate.blocked && candidate.differenceCode === target.differenceCode
    && candidate.elementId === target.elementId
    && target.versionUserIds.every(user => candidate.versionUserIds.includes(user))
    && (!sourceSubmissionId || candidate.submissionId === sourceSubmissionId))
}

export function payloadProblems(body: RecordPayload, candidates: Candidate[]): string[] {
  const problems: string[] = []
  for (const [index, item] of body.items.entries()) {
    if (!matchingCandidate(item, candidates, item.method === 'ADOPT_ANNOTATOR' ? item.sourceSubmissionId : null)
      || (item.method === 'ADOPT_ANNOTATOR' && !item.sourceSubmissionId)
      || !item.reason.trim() || !item.guideClauses.some(clause => clause.trim())) {
      problems.push('认定 ' + (index + 1) + ' 的差异、来源、理由或指南条款需核对')
    }
  }
  for (const [index, issue] of body.difficultIssues.entries()) {
    if (!matchingCandidate(issue, candidates) || !issue.title.trim() || !issue.description.trim()
      || (issue.status === 'RESOLVED' && (!issue.resolution?.trim() || !issue.guideClauses.some(clause => clause.trim())))) {
      problems.push('疑难 ' + (index + 1) + ' 的定位、说明或解决依据需核对')
    }
  }
  return problems
}

export function toPayload(reportId: string, items: Item[], issues: Issue[]): RecordPayload {
  const target = (entry: Target): Target => ({ targetKind: 'ELEMENT', differenceCode: entry.differenceCode,
    elementId: entry.elementId, versionUserIds: entry.versionUserIds })
  const clauses = (entries: string[]) => entries.map(entry => entry.trim()).filter(Boolean)
  return {
    reportId,
    items: items.map(item => ({ ...target(item), recordId: item.recordId, method: item.method,
      sourceSubmissionId: item.method === 'ADOPT_ANNOTATOR' ? item.sourceSubmissionId : undefined,
      guideClauses: clauses(item.guideClauses), reason: item.reason.trim() })),
    difficultIssues: issues.map(issue => ({ ...target(issue), issueId: issue.issueId, title: issue.title.trim(),
      description: issue.description.trim(), status: issue.status, guideClauses: clauses(issue.guideClauses),
      resolution: issue.status === 'RESOLVED' ? issue.resolution?.trim() : undefined })),
  }
}

function scope(source: ReasoningContext, id: string) {
  return 'annotation/works/' + encodeURIComponent(source.workId) + '/' + id
}

function validateRecord(record: RecordView, source: ReasoningContext, actorId: string) {
  if (record.workId !== source.workId || record.round !== 'PROPOSITION' || record.adjudicatorId !== actorId
    || typeof record.etag !== 'string' || !Array.isArray(record.items) || !Array.isArray(record.difficultIssues)
    || !Array.isArray(record.handoverOpenIssues)) throw new Error('命题裁定记录的身份或返回结构不一致')
}

export async function loadAdjudication(source: ReasoningContext, actorId: string, isCurrent: () => boolean) {
  const record = await apiRequest<RecordView>(scope(source, 'adjudication-records/PROPOSITION'))
  if (!isCurrent()) return null
  validateRecord(record, source, actorId)
  const result = await apiRequest<{ workId: string; round: string; reports: Report[] }>(
    scope(source, 'proposition-compare-reports'))
  if (!isCurrent()) return null
  if (result.workId !== source.workId || result.round !== 'PROPOSITION') throw new Error('命题比对报告归属不一致')
  const reports = result.reports.filter(report => report.current && report.workId === source.workId
    && report.taskId === source.taskId && report.docId === source.docId && report.dRev === source.dRev
    && report.gRev === source.gRev && report.cRev === source.cRev && report.round === 'PROPOSITION')
  return { record, reports }
}

export async function saveAdjudication(source: ReasoningContext, actorId: string, etag: string,
  key: string, body: RecordPayload) {
  if (getActorId() !== actorId) throw new Error('登录主体已改变，认定记录未发送')
  const record = await apiRequest<RecordView>(scope(source, 'adjudication-records/PROPOSITION'),
    { method: 'PUT', ifMatch: etag, idempotencyKey: key, body })
  validateRecord(record, source, actorId)
  if (record.reportId !== body.reportId) throw new Error('返回认定记录的比对报告不一致')
  return record
}
