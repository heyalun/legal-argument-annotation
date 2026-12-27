import { apiRequest, getActorId } from '../../api/client.ts'
import {
  projectReport,
  type AuthorizedComparison,
} from '../relation-render/graph/projectReport'

export type AuthorizedComparisonOutcome =
  | { kind: 'ready'; comparison: AuthorizedComparison }
  | { kind: 'unavailable' }
  | { kind: 'stale' }

export function canReadAuthorizedComparison(rights?: { ra?: boolean } | null) {
  return !!rights?.ra
}

// 宿主只消费当前关系裁定者读取到的最新 current=true 关系报告；任何字段/版本/摘要/
// renderInput/layout 不合法的候选都在注入 WorkGraphPage 前清空，绝不保留旧数据。
export function selectAuthorizedComparison(
  raw: unknown,
  actorId: string,
  workId: string,
): AuthorizedComparison | null {
  try {
    if (!raw || typeof raw !== 'object') return null
    const reports = (raw as { reports?: unknown }).reports
    if (!Array.isArray(reports)) return null
    let chosen: Record<string, unknown> | null = null
    for (const item of reports) {
      if (!item || typeof item !== 'object') continue
      const report = item as Record<string, unknown>
      if (report.current === true && report.round === 'RELATION') chosen = report
    }
    if (!chosen || chosen.workId !== workId || !Array.isArray(chosen.lanes)) return null
    const binding = {
      workId: chosen.workId,
      taskId: chosen.taskId,
      docId: chosen.docId,
      dRev: chosen.dRev,
      gRev: chosen.gRev,
      cRev: chosen.cRev,
      pRev: chosen.pRev,
      reportId: chosen.reportId,
      submissionSetDigest: chosen.submissionSetDigest,
    }
    const candidate = {
      actorId,
      binding,
      report: chosen,
      algorithmVersion: chosen.algorithmVersion,
      lanes: chosen.lanes,
    } as unknown as AuthorizedComparison
    projectReport(candidate, actorId, workId)
    return candidate
  } catch {
    return null
  }
}

export async function loadAuthorizedComparison(options: {
  workId: string
  requestActor: string
}): Promise<AuthorizedComparisonOutcome> {
  try {
    const raw = await apiRequest<unknown>(
      `annotation/works/${encodeURIComponent(options.workId)}/relation-compare-reports`,
    )
    if (options.requestActor !== getActorId()) return { kind: 'stale' }
    const comparison = selectAuthorizedComparison(raw, options.requestActor, options.workId)
    return comparison ? { kind: 'ready', comparison } : { kind: 'unavailable' }
  } catch {
    if (options.requestActor !== getActorId()) return { kind: 'stale' }
    return { kind: 'unavailable' }
  }
}
