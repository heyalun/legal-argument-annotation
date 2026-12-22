const ACTOR_STORAGE_KEY = 'la.actorId'

type ActorListener = () => void

let cachedActorId: string | null = null
const listeners = new Set<ActorListener>()

function readActorId(): string {
  try {
    return window.localStorage.getItem(ACTOR_STORAGE_KEY) ?? ''
  } catch {
    return ''
  }
}

export function getActorId(): string {
  if (cachedActorId === null) {
    cachedActorId = readActorId()
  }
  return cachedActorId
}

export function setActorId(next: string): void {
  cachedActorId = next.trim()
  try {
    if (cachedActorId) {
      window.localStorage.setItem(ACTOR_STORAGE_KEY, cachedActorId)
    } else {
      window.localStorage.removeItem(ACTOR_STORAGE_KEY)
    }
  } catch {
    // 本地存储不可用时仅保留内存态
  }
  listeners.forEach((listener) => listener())
}

export function subscribeActor(listener: ActorListener): () => void {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

export function newIdempotencyKey(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `idem-${Date.now()}-${Math.random().toString(16).slice(2)}`
}

export type ApiRequestOptions = {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE'
  body?: unknown
  ifMatch?: string
  idempotencyKey?: string
  autoIdempotency?: boolean
}

export class ApiError extends Error {
  readonly status: number
  readonly code?: string
  readonly details?: unknown

  constructor(status: number, message: string, code?: string, details?: unknown) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.details = details
  }
}

export async function apiRequest<T>(path: string, options: ApiRequestOptions = {}): Promise<T> {
  const method = options.method ?? 'GET'
  const headers: Record<string, string> = { Accept: 'application/json' }
  const actorId = getActorId()
  if (actorId) {
    headers['X-Actor-Id'] = actorId
  }
  const idempotencyKey =
    options.idempotencyKey ?? (options.autoIdempotency ? newIdempotencyKey() : undefined)
  if (idempotencyKey) {
    headers['Idempotency-Key'] = idempotencyKey
  }
  if (options.ifMatch) {
    headers['If-Match'] = options.ifMatch
  }

  const init: RequestInit = { method, headers }
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json'
    init.body = JSON.stringify(options.body)
  }

  const url = `/api/v1/${path.replace(/^\/+/, '')}`
  let response: Response
  try {
    response = await fetch(url, init)
  } catch (error) {
    throw new ApiError(
      0,
      error instanceof Error ? `网络请求失败：${error.message}` : '网络请求失败',
    )
  }

  const text = await response.text()
  let payload: unknown = null
  if (text) {
    const contentType = response.headers.get('content-type') ?? ''
    if (contentType.includes('json')) {
      try {
        payload = JSON.parse(text) as unknown
      } catch {
        payload = text
      }
    } else {
      payload = text
    }
  }

  if (!response.ok) {
    let code: string | undefined
    let message = `HTTP ${response.status}`
    let details: unknown
    if (payload && typeof payload === 'object' && 'error' in payload) {
      const rawError = (payload as { error?: unknown }).error
      if (rawError && typeof rawError === 'object') {
        const errorRecord = rawError as Record<string, unknown>
        if (typeof errorRecord.code === 'string') {
          code = errorRecord.code
        }
        if (typeof errorRecord.message === 'string') {
          message = errorRecord.message
        }
        details = errorRecord.details
      }
    } else if (typeof payload === 'string' && payload.trim()) {
      message = payload
    }
    throw new ApiError(response.status, message, code, details)
  }

  return payload as T
}
