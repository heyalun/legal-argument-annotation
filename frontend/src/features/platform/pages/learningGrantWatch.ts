import { authHeaders } from '../../../api/client'

export const LEARNING_GRANT_POLL_MS = 2000

const VERSION_FIELDS = [
  'exampleId',
  'standardSetId',
  'sRev',
  'docId',
  'dRev',
  'gRev',
  'cRev',
  'pRev',
  'rRev',
]

type VersionLike = Record<string, unknown>
type ExampleSummaryLite = { version?: VersionLike | null }

function versionKey(version: VersionLike | null | undefined): string | null {
  if (!version || typeof version !== 'object') return null
  const names = Object.keys(version)
  if (names.length !== VERSION_FIELDS.length) return null
  const result: Record<string, string> = {}
  for (const name of [...VERSION_FIELDS].sort()) {
    if (!Object.hasOwn(version, name)) return null
    const value = version[name]
    if (typeof value !== 'string' || !value.trim()) return null
    result[name] = value
  }
  return JSON.stringify(result)
}

/**
 * 由当前可见示例版本集合派生指纹：授予撤回、过期、新增或示例切换都会改变指纹；
 * 同版响应次序变化不改变指纹，避免无意义的会话重挂载。
 */
export function learningGrantFingerprint(rows: readonly ExampleSummaryLite[]): string {
  const keys: string[] = []
  for (const row of rows) {
    const key = versionKey(row?.version)
    if (key === null) return ''
    keys.push(key)
  }
  keys.sort()
  return JSON.stringify(keys)
}

/**
 * 读取当前主体可见示例指纹：401/403/404 视为无可见示例（返回空集合指纹）；
 * 其他失败或已取消请求返回 null，由调用方保留上一次已知状态。
 */
export async function fetchLearningGrantFingerprint(
  gRev: string,
  actorId: string,
  signal: AbortSignal,
  fetcher: typeof fetch = fetch,
): Promise<string | null> {
  const path =
    '/api/v1/teaching/learning/examples?' + new URLSearchParams({ gRev }).toString()
  let response: Response
  try {
    response = await fetcher(path, {
      signal,
      cache: 'no-store',
      headers: { ...authHeaders(actorId), Accept: 'application/json' },
    })
  } catch {
    return null
  }
  if (signal.aborted) return null
  if (response.status === 401 || response.status === 403 || response.status === 404) {
    return JSON.stringify([])
  }
  if (!response.ok) return null
  try {
    const rows = (await response.json()) as unknown
    if (signal.aborted || !Array.isArray(rows)) return null
    const fingerprint = learningGrantFingerprint(rows as ExampleSummaryLite[])
    return fingerprint || null
  } catch {
    return null
  }
}
