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

/**
 * 提交个人草稿（POST /works/{w}/submissions）：按平台契约 If-Match 校验对象是草稿 ETag，
 * 故先 GET /drafts/{d} 取得最新草稿 etag，再随提交请求发送；其他工作流命令仍使用工作项 ETag。
 */
export async function submitDraftAction(options: {
  workId: string
  draftId: string
  body?: Record<string, unknown>
  requestActor: string
}): Promise<WorkflowActionOutcome> {
  try {
    const draft = await apiRequest<{ etag?: string }>(
      `annotation/works/${encodeURIComponent(options.workId)}/drafts/${encodeURIComponent(options.draftId)}`,
      { method: 'GET' },
    )
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    if (!draft || typeof draft.etag !== 'string' || !draft.etag) {
      throw new Error('草稿数据尚未就绪，无法提交，请刷新后重试')
    }
    const data = await apiRequest<unknown>(
      `annotation/works/${encodeURIComponent(options.workId)}/submissions`,
      {
        method: 'POST',
        ifMatch: draft.etag,
        autoIdempotency: true,
        body: { draftId: options.draftId, ...(options.body ?? {}) },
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
