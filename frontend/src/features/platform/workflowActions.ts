import { apiRequest, getActorId } from '../../api/client.ts'

export type WorkflowActionOutcome =
  | { kind: 'stale' }
  | { kind: 'success'; data: unknown }
  | { kind: 'error'; error: unknown }

export async function submitWorkflowAction(options: {
  workId: string
  etag: string
  path: string
  body?: Record<string, unknown>
  requestActor: string
}): Promise<WorkflowActionOutcome> {
  try {
    const data = await apiRequest<unknown>(
      `annotation/works/${encodeURIComponent(options.workId)}/${options.path}`,
      {
        method: 'POST',
        ifMatch: options.etag,
        autoIdempotency: true,
        body: options.body,
      },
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
