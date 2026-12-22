import { apiRequest, getActorId } from '../../api/client.ts'
import { rememberTask } from './recentTasks.ts'

export type CreateTaskResponse = {
  taskId: string
  taskStatus: string
  missingForPublish?: string[]
}

export type SubmitCreateTaskParams = {
  requestActor: string
  payload: Record<string, unknown>
  taskName: string
  navigate: (path: string) => void
}

export type SubmitCreateTaskResult =
  | { kind: 'created'; taskId: string }
  | { kind: 'stale' }
  | { kind: 'error'; error: unknown }

export async function submitCreateTask({
  requestActor,
  payload,
  taskName,
  navigate,
}: SubmitCreateTaskParams): Promise<SubmitCreateTaskResult> {
  try {
    const response = await apiRequest<CreateTaskResponse>('annotation/tasks', {
      method: 'POST',
      body: payload,
      autoIdempotency: true,
    })
    if (requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    rememberTask(response.taskId, taskName.trim() || response.taskId)
    navigate(`/platform/tasks/${encodeURIComponent(response.taskId)}`)
    return { kind: 'created', taskId: response.taskId }
  } catch (error) {
    if (requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'error', error }
  }
}
