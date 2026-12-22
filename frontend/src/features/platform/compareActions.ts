import { apiRequest, getActorId } from '../../api/client.ts'

export type CompareRound = 'PROPOSITION' | 'RELATION'

export type CompareOutcome =
  | { kind: 'success'; data: unknown }
  | { kind: 'stale' }
  | { kind: 'error'; error: unknown }

function roundPrefix(round: CompareRound): string {
  return round === 'PROPOSITION' ? 'proposition-' : 'relation-'
}

export async function submitCompareAction(options: {
  workId: string
  round: CompareRound
  action: 'compare' | 'save-report'
  requestActor: string
}): Promise<CompareOutcome> {
  const suffix = options.action === 'compare' ? 'compare' : 'compare-reports'
  try {
    const data = await apiRequest<unknown>(
      `annotation/works/${encodeURIComponent(options.workId)}/${roundPrefix(options.round)}${suffix}`,
      options.action === 'save-report'
        ? { method: 'POST', autoIdempotency: true, body: {} }
        : { method: 'POST' },
    )
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'success', data }
  } catch (error) {
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'error', error }
  }
}

export async function loadCompareReports(options: {
  workId: string
  round: CompareRound
  requestActor: string
}): Promise<CompareOutcome> {
  try {
    const data = await apiRequest<unknown>(
      `annotation/works/${encodeURIComponent(options.workId)}/${roundPrefix(options.round)}compare-reports`,
    )
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'success', data }
  } catch (error) {
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'error', error }
  }
}
