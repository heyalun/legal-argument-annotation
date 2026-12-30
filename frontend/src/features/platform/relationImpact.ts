import { locate, sameBase, type Comparison } from '../relation-render/adjudication/model'
import type { Snapshot } from '../relation-render/adjudication/read'
import { rankRelationDifferences, type RelationImpactRanking } from '../proposition/relationImpact'
import type { AdjudicationContext, Report } from './relationAdjudication'

const nonEmpty = (value: unknown): value is string => typeof value === 'string' && value.length > 0

export function rankFormalRelationReport(
  report: Report,
  context: AdjudicationContext,
): RelationImpactRanking | null {
  // One submission can be reviewed against the document, but has no pair to rank.
  if (!Array.isArray(report.versions) || report.versions.length < 2) return null
  const binding = {
    reportId: report.reportId,
    pRev: report.pRev ?? '',
    submissionSetDigest: report.submissionSetDigest,
  }
  if (!nonEmpty(binding.reportId) || !nonEmpty(binding.pRev) || !nonEmpty(binding.submissionSetDigest)) {
    return null
  }
  if (report.current !== true || report.round !== 'RELATION'
    || report.taskId !== context.taskId || !sameBase(report, context)
    || context.state !== 'PENDING_RELATION_ADJUDICATION' || context.archived) {
    return null
  }
  try {
    const rows = locate(report as unknown as Comparison, binding.reportId)
    const ranked = rankRelationDifferences(binding, rows)
    if (!ranked || ranked.reportId !== binding.reportId || ranked.pRev !== binding.pRev
      || ranked.submissionSetDigest !== binding.submissionSetDigest) {
      return null
    }
    const keys = new Set(rows.map((row) => row.key))
    if (keys.size !== rows.length || ranked.ranking.length !== rows.length
      || new Set(ranked.ranking).size !== rows.length
      || !ranked.ranking.every((key) => keys.has(key))) {
      return null
    }
    return ranked
  } catch {
    return null
  }
}

export function acceptRelationRanking(
  snapshot: Snapshot,
  ranking: RelationImpactRanking | null | undefined,
): readonly string[] | undefined {
  if (!ranking || !nonEmpty(ranking.reportId) || !nonEmpty(ranking.pRev)
    || !nonEmpty(ranking.submissionSetDigest)) {
    return undefined
  }
  if (!snapshot.reportId || snapshot.reportId !== ranking.reportId) return undefined
  if (snapshot.work.activePRev !== ranking.pRev) return undefined
  if (!snapshot.linked || snapshot.record.submissionSetDigest !== ranking.submissionSetDigest) {
    return undefined
  }
  const keys = new Set(snapshot.rows.map((row) => row.key))
  if (keys.size !== snapshot.rows.length || ranking.ranking.length !== keys.size
    || new Set(ranking.ranking).size !== keys.size
    || !ranking.ranking.every((key) => keys.has(key))) {
    return undefined
  }
  return ranking.ranking
}
