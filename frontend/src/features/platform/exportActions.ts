import { ApiError, apiRequest, authHeaders, getActorId, getSessionToken, newIdempotencyKey } from '../../api/client.ts'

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
  // A lost response may already have a server receipt. Retry only the same request.
  const slot = 'la.export.pending:' + JSON.stringify([options.requestActor, options.workId, options.body])
  let key = newIdempotencyKey()
  try {
    const pending = JSON.parse(sessionStorage.getItem(slot) ?? 'null')
    if (pending?.expires > Date.now() && typeof pending.key === 'string') key = pending.key
  } catch { /* Storage may be unavailable. */ }
  function finish() {
    try { sessionStorage.removeItem(slot) } catch { /* No storage. */ }
  }
  try {
    const data = await apiRequest<unknown>('annotation/exports', {
      method: 'POST',
      idempotencyKey: key,
      body: { ...options.body, workId: options.workId },
    })
    finish()
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    return { kind: 'success', data }
  } catch (error) {
    const uncertain = !(error instanceof ApiError) || error.status === 0 || error.status >= 500 || error.status === 408
    if (uncertain) {
      try {
        sessionStorage.setItem(slot, JSON.stringify({key, expires: Date.now() + 15 * 60_000}))
      } catch { /* The server history remains available. */ }
    } else finish()
    if (options.requestActor !== getActorId()) {
      return { kind: 'stale' }
    }
    if (uncertain) {
      return { kind: 'error', error: new Error('未收到导出回执，作业可能已创建。请检查连接，刷新后先查看“我的导出记录”。如未找到，可在本标签页按原参数重试。') }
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
  const headers: Record<string, string> = options.requestActor
    ? authHeaders(options.requestActor)
    : {}
  let response: Response
  try {
    response = await fetch(
      `/api/v1/annotation/exports/${encodeURIComponent(options.jobId)}/files/${encodeURIComponent(options.part)}`,
      { headers, cache: 'no-store' },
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

async function fileDigest(blob: Blob): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer())
  return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('')
}

export async function saveVerifiedExport(
  handle: FileSystemFileHandle,
  blob: Blob,
  actor: string,
  expectedHash?: string,
): Promise<{ filename: string; size: number; sha256: string } | null> {
  const token = getSessionToken()
  const current = () => actor === getActorId() && token === getSessionToken()
  const sha256 = await fileDigest(blob)
  if (expectedHash && sha256 !== expectedHash.toLowerCase()) {
    throw new Error('下载内容与导出分卷的校验值不一致，已停止写入。')
  }
  if (!current()) return null
  const stream = await handle.createWritable()
  try {
    if (!current()) {
      await stream.abort()
      return null
    }
    await stream.write(blob)
    if (!current()) {
      await stream.abort()
      return null
    }
    await stream.close()
  } catch (error) {
    await stream.abort().catch(() => {})
    throw error
  }
  const saved = await handle.getFile().catch(() => {
    throw new Error('文件已写入，但无法重新读取。请在所选文件夹核对文件。')
  })
  if (saved.size !== blob.size || await fileDigest(saved) !== sha256) {
    throw new Error('保存后的文件与下载内容不一致，请重新选择保存位置。')
  }
  return current() ? { filename: saved.name, size: saved.size, sha256 } : null
}

// 服务端整任务文件名按契约固定，另存时区分格式和不同批次，保留原分卷号。
export function localExportName(
  filename: string,
  job: { range?: string; format?: string; jobId: string },
): string {
  if (job.range !== 'WHOLE_TASK' || !job.format || !/\.zip$/i.test(filename)) return filename
  const suffix = [job.format, job.jobId].map(value => value.replace(/[^a-zA-Z0-9_-]/g, '_')).join('_')
  return filename.slice(0, -4) + '_' + suffix + '.zip'
}

/** Only the local copy is renamed. Keep the server filename and the receipt unchanged. */
export function suggestedDocumentName(filename: string, caseNo?: string) {
  const prefix = caseNo?.trim()
  return prefix && filename.startsWith(prefix + '_' + prefix + '_')
    ? filename.slice(prefix.length + 1) : filename
}

export function localNameIssue(stem: string, ext: string) {
  if (!stem.trim()) return '请填写文件名。'
  if (/[<>:"/\\|?*\u0000-\u001f]/.test(stem)) return '文件名不能包含路径、引号或特殊符号。'
  if (/^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)/i.test(stem) || /[. ]$/.test(stem)) return '请更换文件名，末尾不能有空格或句点。'
  if (new TextEncoder().encode(stem + ext).length > 255) return '文件名过长，请缩短后重试。'
  return ''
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
