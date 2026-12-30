import { apiRequest, getActorId } from '../../api/client'

export type RelationDifferenceCode =
  | 'RELATION_TYPE_MISMATCH'
  | 'DIRECTION_OR_TARGET_MISMATCH'
  | 'RELATION_MISSING_OR_EXTRA'

export type RelationSignature = { type: string; operands: string[] }
export type ComparedRelation = {
  relationId?: string
  expression?: string
  signature?: RelationSignature | null
}
export type RelationComparison = {
  leftUserId: string
  leftDraftId?: string
  rightUserId: string
  rightDraftId?: string
  differences?: Array<{
    code?: string
    left?: ComparedRelation | null
    right?: ComparedRelation | null
  }>
}
export type RelationVersion = {
  userId: string
  draftId?: string
  revision?: number
  submissionId?: string
  relations?: ComparedRelation[]
}
export type Report = {
  reportId: string
  workId: string
  taskId: string
  docId: string
  dRev: string
  gRev: string
  cRev: string
  pRev?: string | null
  round: string
  current: boolean
  submissionSetDigest: string
  versions: RelationVersion[]
  comparisons: RelationComparison[]
  presence?: unknown[]
  alignment?: unknown
}
export type RelationTarget = {
  targetKind: 'RELATION'
  differenceCode: RelationDifferenceCode
  relationId?: string
  signature?: RelationSignature
  versionUserIds: string[]
}
export type Candidate = RelationTarget & {
  key: string
  label: string
  sideUser: string
  submissionId?: string
  blocked: boolean
}
export type Item = RelationTarget & {
  recordId?: string
  method: 'ADOPT_ANNOTATOR' | 'REDRAW'
  sourceSubmissionId?: string | null
  guideClauses: string[]
  reason: string
  decidedAt?: string
}
export type Issue = RelationTarget & {
  issueId?: string
  title: string
  description: string
  status: 'OPEN' | 'RESOLVED'
  resolution?: string | null
  guideClauses: string[]
  sourceAdjudicatorId?: string
  sourceRecordId?: string
  sourceRevision?: number
}
export type RecordView = {
  workId: string
  round: string
  adjudicatorId: string
  exists: boolean
  etag: string
  revision: number
  reportId: string | null
  submissionSetDigest: string | null
  items: Item[]
  difficultIssues: Issue[]
  handoverOpenIssues: Issue[]
  savedAt: string | null
}
export type RecordPayload = { reportId: string; items: Item[]; difficultIssues: Issue[] }
export type AdjudicationContext = {
  workId: string
  taskId: string
  docId: string
  dRev: string
  gRev: string
  cRev: string
  state: string
  archived: boolean
  permissions: { adjudicateRelation: boolean }
}

const labels: Record<RelationDifferenceCode, string> = {
  RELATION_TYPE_MISMATCH: '关系类型差异',
  DIRECTION_OR_TARGET_MISMATCH: '方向或目标差异',
  RELATION_MISSING_OR_EXTRA: '关系缺失或多余',
}

function signatureOf(value: unknown): RelationSignature | undefined {
  if (!value || typeof value !== 'object') return undefined
  const raw = value as { type?: unknown; operands?: unknown }
  if (typeof raw.type !== 'string' || !raw.type.trim()) return undefined
  if (!Array.isArray(raw.operands) || raw.operands.length === 0) return undefined
  const operands: string[] = []
  for (const operand of raw.operands) {
    if (typeof operand !== 'string' || !operand.trim()) return undefined
    operands.push(operand.trim())
  }
  return { type: raw.type.trim(), operands }
}

function signatureMatches(first: RelationSignature, second: RelationSignature): boolean {
  return first.type === second.type
    && first.operands.length === second.operands.length
    && first.operands.every((operand, index) => operand === second.operands[index])
}

function targetIdentity(target: RelationTarget): string {
  return JSON.stringify([
    target.differenceCode,
    target.relationId ?? null,
    target.signature ? [target.signature.type, target.signature.operands] : null,
  ])
}

function targetFromSide(
  code: RelationDifferenceCode,
  side: ComparedRelation,
  users: string[],
): RelationTarget | null {
  const relationId = typeof side.relationId === 'string' && side.relationId.trim()
    ? side.relationId.trim()
    : undefined
  const signature = signatureOf(side.signature)
  if (!relationId && !signature) return null
  return {
    targetKind: 'RELATION',
    differenceCode: code,
    ...(relationId ? { relationId } : {}),
    ...(signature ? { signature } : {}),
    versionUserIds: [...users],
  }
}

function targetLabel(target: RelationTarget): string {
  const signature = target.signature
    ? target.signature.type + '(' + target.signature.operands.join(', ') + ')'
    : '未定位签名'
  return (target.relationId ? target.relationId + ' · ' : '') + signature
}

export function candidatesFor(report: Report, actorId: string): Candidate[] {
  const submissionByUser = new Map(
    report.versions.map((version) => [version.userId, version.submissionId]),
  )
  type Fact = { code: RelationDifferenceCode; users: string[]; sides: Array<{ side: ComparedRelation; user: string }> }
  const facts: Fact[] = []
  const entries: Candidate[] = []

  for (const pair of report.comparisons ?? []) {
    const users = [pair.leftUserId, pair.rightUserId]
    for (const difference of pair.differences ?? []) {
      const code = difference.code
      if (!code || !(code in labels)) continue
      const typedCode = code as RelationDifferenceCode
      const sides: Array<{ side: ComparedRelation; user: string }> = []
      if (difference.left) sides.push({ side: difference.left, user: pair.leftUserId })
      if (difference.right) sides.push({ side: difference.right, user: pair.rightUserId })
      facts.push({ code: typedCode, users, sides })
      for (const { side, user } of sides) {
        const target = targetFromSide(typedCode, side, users)
        if (!target) continue
        const candidate: Candidate = {
          ...target,
          key: JSON.stringify([targetIdentity(target), user, [...users].sort()]),
          label: labels[typedCode] + ' · ' + user + (report.versions.length > 2 ? '（对照 ' + users.find(id => id !== user) + '）' : '') + ' · '
            + (side.expression || targetLabel(target)),
          sideUser: user,
          submissionId: submissionByUser.get(user),
          blocked: false,
        }
        entries.push(candidate)
      }
    }
  }

  // 服务端按报告实际差异参与版本判定兼任回避，同一目标的任一匹配差异涉及本人即须回避。
  const blockedTargets = new Set<string>()
  for (const fact of facts) {
    if (!fact.users.includes(actorId)) continue
    for (const { side, user } of fact.sides) {
      const target = targetFromSide(fact.code, side, fact.users)
      if (target) blockedTargets.add(targetIdentity(target))
      if (user === actorId) blockedTargets.add(targetIdentity({
        targetKind: 'RELATION',
        differenceCode: fact.code,
        ...(side.relationId ? { relationId: side.relationId } : {}),
        ...(signatureOf(side.signature) ? { signature: signatureOf(side.signature)! } : {}),
        versionUserIds: fact.users,
      }))
    }
  }

  return [...new Map(entries.map((entry) => [entry.key, {
    ...entry,
    blocked: blockedTargets.has(targetIdentity(entry)),
  }])).values()]
}

export function targetOf(candidate: RelationTarget): RelationTarget {
  return {
    targetKind: 'RELATION',
    differenceCode: candidate.differenceCode,
    ...(candidate.relationId ? { relationId: candidate.relationId } : {}),
    ...(candidate.signature ? {
      signature: { type: candidate.signature.type, operands: [...candidate.signature.operands] },
    } : {}),
    versionUserIds: [...candidate.versionUserIds],
  }
}

function targetMatchesCandidate(target: RelationTarget, candidate: RelationTarget): boolean {
  if (target.differenceCode !== candidate.differenceCode) return false
  if (!target.relationId && !target.signature) return false
  if (target.relationId && target.relationId !== candidate.relationId) return false
  if (target.signature && (!candidate.signature || !signatureMatches(target.signature, candidate.signature))) {
    return false
  }
  return target.versionUserIds.length > 0
    && target.versionUserIds.every((user) => candidate.versionUserIds.includes(user))
}

export function matchingCandidate(
  target: RelationTarget,
  candidates: Candidate[],
  sourceSubmissionId?: string | null,
) {
  return candidates.find((candidate) => !candidate.blocked
    && targetMatchesCandidate(target, candidate)
    && (!sourceSubmissionId || candidate.submissionId === sourceSubmissionId))
}

export function payloadProblems(body: RecordPayload, candidates: Candidate[]): string[] {
  const problems: string[] = []
  for (const [index, item] of body.items.entries()) {
    if (!matchingCandidate(item, candidates, item.method === 'ADOPT_ANNOTATOR' ? item.sourceSubmissionId : null)
      || (item.method === 'ADOPT_ANNOTATOR' && !item.sourceSubmissionId)
      || !item.reason.trim() || !item.guideClauses.some((clause) => clause.trim())) {
      problems.push('认定 ' + (index + 1) + ' 的关系差异、来源、理由或指南条款需核对')
    }
  }
  for (const [index, issue] of body.difficultIssues.entries()) {
    if (!matchingCandidate(issue, candidates) || !issue.title.trim() || !issue.description.trim()
      || (issue.status === 'RESOLVED'
        && (!issue.resolution?.trim() || !issue.guideClauses.some((clause) => clause.trim())))) {
      problems.push('疑难 ' + (index + 1) + ' 的关系定位、说明或解决依据需核对')
    }
  }
  return problems
}

export function toPayload(reportId: string, items: Item[], issues: Issue[]): RecordPayload {
  const target = (entry: RelationTarget): RelationTarget => ({
    targetKind: 'RELATION',
    differenceCode: entry.differenceCode,
    ...(entry.relationId ? { relationId: entry.relationId } : {}),
    ...(entry.signature ? {
      signature: { type: entry.signature.type, operands: [...entry.signature.operands] },
    } : {}),
    versionUserIds: [...entry.versionUserIds],
  })
  const clauses = (entries: string[]) => entries.map((entry) => entry.trim()).filter(Boolean)
  return {
    reportId,
    items: items.map((item) => ({
      ...target(item),
      ...(item.recordId ? { recordId: item.recordId } : {}),
      method: item.method,
      ...(item.method === 'ADOPT_ANNOTATOR' ? { sourceSubmissionId: item.sourceSubmissionId } : {}),
      guideClauses: clauses(item.guideClauses),
      reason: item.reason.trim(),
    })),
    difficultIssues: issues.map((issue) => ({
      ...target(issue),
      ...(issue.issueId ? { issueId: issue.issueId } : {}),
      title: issue.title.trim(),
      description: issue.description.trim(),
      status: issue.status,
      guideClauses: clauses(issue.guideClauses),
      ...(issue.status === 'RESOLVED' ? { resolution: issue.resolution?.trim() } : {}),
    })),
  }
}

function scope(source: AdjudicationContext, id: string) {
  return 'annotation/works/' + encodeURIComponent(source.workId) + '/' + id
}

function validateRecord(record: RecordView, source: AdjudicationContext, actorId: string) {
  if (record.workId !== source.workId || record.round !== 'RELATION'
    || record.adjudicatorId !== actorId || typeof record.etag !== 'string'
    || !Array.isArray(record.items) || !Array.isArray(record.difficultIssues)
    || !Array.isArray(record.handoverOpenIssues)) {
    throw new Error('关系裁定记录的身份或返回结构不一致')
  }
}

export async function loadRelationAdjudication(
  source: AdjudicationContext,
  actorId: string,
  isCurrent: () => boolean,
) {
  const record = await apiRequest<RecordView>(scope(source, 'adjudication-records/RELATION'))
  if (!isCurrent()) return null
  validateRecord(record, source, actorId)
  const result = await apiRequest<{ workId: string; round: string; reports: Report[] }>(
    scope(source, 'relation-compare-reports'),
  )
  if (!isCurrent()) return null
  if (result.workId !== source.workId || result.round !== 'RELATION'
    || !Array.isArray(result.reports)) {
    throw new Error('关系比对报告归属不一致')
  }
  const reports = result.reports.filter((report) => report.current
    && report.workId === source.workId && report.taskId === source.taskId
    && report.docId === source.docId && report.dRev === source.dRev
    && report.gRev === source.gRev && report.cRev === source.cRev
    && report.round === 'RELATION')
  return { record, reports }
}

export async function saveRelationAdjudication(
  source: AdjudicationContext,
  actorId: string,
  etag: string,
  key: string,
  body: RecordPayload,
) {
  if (getActorId() !== actorId) throw new Error('登录主体已改变，认定记录未发送')
  const record = await apiRequest<RecordView>(scope(source, 'adjudication-records/RELATION'), {
    method: 'PUT',
    ifMatch: etag,
    idempotencyKey: key,
    body,
  })
  validateRecord(record, source, actorId)
  if (record.reportId !== body.reportId) throw new Error('返回认定记录的关系比对报告不一致')
  return record
}

export function validateAdjudicationContext(
  workId: string,
  context: AdjudicationContext,
): void {
  if (context.workId !== workId
    || typeof context.taskId !== 'string' || !context.taskId
    || typeof context.docId !== 'string' || !context.docId
    || typeof context.dRev !== 'string' || typeof context.gRev !== 'string'
    || typeof context.cRev !== 'string' || typeof context.state !== 'string'
    || typeof context.archived !== 'boolean' || !context.permissions
    || typeof context.permissions.adjudicateRelation !== 'boolean') {
    throw new Error('关系裁定上下文字段不完整或与当前工作项不一致')
  }
}

export async function loadRelationAdjudicationContext(
  workId: string,
  isCurrent: () => boolean,
): Promise<AdjudicationContext | null> {
  const context = await apiRequest<AdjudicationContext>(
    'annotation/works/' + encodeURIComponent(workId) + '/reasoning-context',
  )
  if (!isCurrent()) return null
  validateAdjudicationContext(workId, context)
  return context
}
