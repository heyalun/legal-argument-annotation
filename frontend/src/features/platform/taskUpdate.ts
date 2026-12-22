import { apiRequest, getActorId } from '../../api/client.ts'

export type UpdateTaskResponse = {
  taskId: string
  taskStatus: string
  deadlineAt?: string | null
  missingForPublish?: string[]
  revision?: number
  etag?: string
}

export type SubmitUpdateTaskResult =
  | { kind: 'updated'; response: UpdateTaskResponse }
  | { kind: 'stale' }
  | { kind: 'error'; error: unknown }

export async function submitUpdateTask(options: {
  taskId: string
  etag: string
  payload: Record<string, unknown>
  requestActor: string
}): Promise<SubmitUpdateTaskResult> {
  try {
    const response = await apiRequest<UpdateTaskResponse>(
      `annotation/tasks/${encodeURIComponent(options.taskId)}`,
      {
        method: 'PUT',
        ifMatch: options.etag,
        autoIdempotency: true,
        body: options.payload,
      },
    )
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'updated', response }
  } catch (error) {
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'error', error }
  }
}
