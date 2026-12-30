import { useRef, useState, type FormEvent } from 'react'
import { ApiError, apiRequest, setSession } from '../../../api/client'
import { useRouter } from '../../../router'

type LoginResponse = {
  token: string
  tokenType: string
  expiresAt: string
  actor: {
    userId: string
    roles: string[]
    classId: string | null
    systemPermissions: string[]
    active: boolean
    revision: number
    etag: string
  }
}

function loginErrorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 401 || error.code === 'UNAUTHENTICATED') {
      return '账号或密码错误，或账号已停用。'
    }
    if (error.status === 422) {
      return error.message
    }
    if (error.status === 0) {
      return error.message
    }
    return `登录失败：${error.message}`
  }
  return error instanceof Error ? error.message : String(error)
}

export function LoginPage() {
  const { navigate } = useRouter()
  const [actorId, setActorId] = useState('')
  const [password, setPassword] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)
  const actorRef = useRef<HTMLInputElement>(null)
  const passwordRef = useRef<HTMLInputElement>(null)

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    if (submitting) return
    const trimmed = actorId.trim()
    if (!trimmed) {
      setError('请输入账号。')
      actorRef.current?.focus()
      return
    }
    if (!password) {
      setError('请输入密码。')
      passwordRef.current?.focus()
      return
    }
    setSubmitting(true)
    setError(null)
    try {
      const result = await apiRequest<LoginResponse>('auth/login', {
        method: 'POST',
        anonymous: true,
        body: { actorId: trimmed, password },
      })
      setSession(result.token, result.actor.userId)
      navigate('/platform')
    } catch (failure) {
      setError(loginErrorMessage(failure))
      passwordRef.current?.focus()
      passwordRef.current?.select()
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div className="login-shell">
      <form className="login-card" onSubmit={submit} aria-busy={submitting}>
        <div className="brand login-brand">
          <span className="brand-mark" aria-hidden="true">LA</span>
          <span>
            <strong>法律论证标注与教学支持系统</strong>
            <small>统一身份认证</small>
          </span>
        </div>
        <div>
          <h1>登录</h1>
          <p className="login-hint">登录后进入标注工作台或教学支持。</p>
        </div>
        <div className="login-field">
          <label htmlFor="login-actor-id">账号</label>
          <input
            ref={actorRef}
            id="login-actor-id"
            value={actorId}
            onChange={(event) => {
              setActorId(event.target.value)
              if (error) setError(null)
            }}
            autoComplete="username"
            autoCapitalize="none"
            spellCheck={false}
            autoFocus
            disabled={submitting}
            aria-invalid={error ? true : undefined}
            aria-describedby={error ? 'login-error' : undefined}
            placeholder="请输入账号"
          />
        </div>
        <div className="login-field">
          <label htmlFor="login-password">密码</label>
          <div style={{ display: 'flex', gap: 8 }}>
            <input
              ref={passwordRef}
              id="login-password"
              type={showPassword ? 'text' : 'password'}
              value={password}
              onChange={(event) => {
                setPassword(event.target.value)
                if (error) setError(null)
              }}
              autoComplete="current-password"
              disabled={submitting}
              aria-invalid={error ? true : undefined}
              aria-describedby={error ? 'login-error' : undefined}
              style={{ flex: 1, minWidth: 0 }}
            />
            <button
              type="button"
              className="btn btn-secondary"
              aria-label={showPassword ? '隐藏密码' : '显示密码'}
              aria-pressed={showPassword}
              onClick={() => setShowPassword((value) => !value)}
              disabled={submitting}
              style={{ flexShrink: 0 }}
            >
              {showPassword ? '隐藏' : '显示'}
            </button>
          </div>
        </div>
        <button
          type="submit"
          className="btn btn-primary"
          disabled={submitting}
          style={{ width: '100%' }}
        >
          {submitting ? '正在登录…' : '登录'}
        </button>
        {error && (
          <div className="login-error notice notice-error" id="login-error" role="alert">
            {error}
          </div>
        )}
        <p className="login-hint" style={{ margin: 0 }}>
          账号由管理员创建和分配；忘记密码或账号停用请联系管理员重置。
        </p>
      </form>
    </div>
  )
}
