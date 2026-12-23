import { ApiError, apiRequest, getActorId } from '../../api/client.ts'

export type ExportFormat = 'JSON' | 'CSV' | 'SVG' | 'PNG' | 'PDF'

export const FORMAT_CONTENT_ITEMS: Record<ExportFormat, string[]> = {
  JSON: ['RELATION_DATA', 'PROPOSITION_DATA', 'MERGED_RESULT', 'DIAGRAM'],
  CSV: ['PROPOSITION_DATA'],
  SVG: ['DIAGRAM'],
  PNG: ['DIAGRAM'],
  PDF: ['SUMMARY_REPORT'],
}

export type ExportOutcome =
  | { kind: 'success'; data: unknown }
  | { kind: 'stale' }
  | { kind: 'error'; error: unknown }

export type ExportFileOutcome =
  | { kind: 'downloaded'; blob: Blob; filename: string; sha256?: string }
  | { kind: 'stale' }
  | { kind: 'error'; error: unknown }

export async function submitExportJob(options: {
  workId: string
  body: Record<string, unknown>
  requestActor: string
}): Promise<ExportOutcome> {
  try {
    const data = await apiRequest<unknown>('annotation/exports', {
      method: 'POST',
      autoIdempotency: true,
      body: { ...options.body, workId: options.workId },
    })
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

export async function fetchExportFile(options: {
  jobId: string
  part: string
  requestActor: string
  fallbackFilename?: string
}): Promise<ExportFileOutcome> {
  const headers: Record<string, string> = {}
  if (options.requestActor) {
    headers['X-Actor-Id'] = options.requestActor
  }
  let response: Response
  try {
    response = await fetch(
      `/api/v1/annotation/exports/${encodeURIComponent(options.jobId)}/files/${encodeURIComponent(options.part)}`,
      { headers },
    )
  } catch (error) {
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return {
      kind: 'error',
      error: new ApiError(
        0,
        error instanceof Error ? `网络请求失败：${error.message}` : '网络请求失败',
      ),
    }
  }
  if (!response.ok) {
    let message = `HTTP ${response.status}`
    let code: string | undefined
    let details: unknown
    try {
      const text = await response.text()
      if (text) {
        const payload = JSON.parse(text) as unknown
        if (payload && typeof payload === 'object' && 'error' in payload) {
          const rawError = (payload as { error?: unknown }).error
          if (rawError && typeof rawError === 'object') {
            const record = rawError as Record<string, unknown>
            if (typeof record.code === 'string') code = record.code
            if (typeof record.message === 'string') message = record.message
            details = record.details
          }
        }
      }
    } catch {
      // 错误响应不是 JSON 时保留 HTTP 状态文案
    }
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'error', error: new ApiError(response.status, message, code, details) }
  }
  let blob: Blob
  try {
    blob = await response.blob()
  } catch (error) {
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return {
      kind: 'error',
      error: error instanceof Error ? error : new Error('下载响应读取失败'),
    }
  }
  if (options.requestActor !== getActorId()) {
    return { kind: 'stale' }
  }
  const filename =
    parseContentDispositionFilename(response.headers.get('content-disposition')) ??
    options.fallbackFilename ??
    `${options.jobId}-${options.part}`
  const sha256 = response.headers.get('x-export-file-sha256') ?? undefined
  return { kind: 'downloaded', blob, filename, sha256 }
}

export function parseContentDispositionFilename(header: string | null): string | null {
  if (!header) {
    return null
  }
  const extended = header.match(/filename\*\s*=\s*(?:UTF-8'')?([^;]+)/i)
  if (extended) {
    const raw = extended[1].trim().replace(/^"|"$/g, '')
    try {
      return decodeURIComponent(raw)
    } catch {
      return raw
    }
  }
  const plain = header.match(/filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;]+)/i)
  if (!plain) {
    return null
  }
  return (plain[1] ?? plain[2] ?? '').trim() || null
}

export function triggerBrowserDownload(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  anchor.rel = 'noopener'
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 0)
}
