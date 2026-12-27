import { useState, type FormEvent } from 'react'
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
  const [error, setError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    const trimmed = actorId.trim()
    if (!trimmed || !password) {
      setError('请输入账号与密码。')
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
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div className="login-shell">
      <form className="login-card" onSubmit={submit}>
        <div className="brand login-brand">
          <span className="brand-mark">LA</span>
          <span>
            <strong>法律论证标注与教学支持系统</strong>
            <small>统一身份认证</small>
          </span>
        </div>
        <h1>登录</h1>
        <p className="login-hint">
          请使用管理员分配的账号和密码登录。退出登录或重置密码后需要重新登录。
        </p>
        {error && (
          <div className="login-error" role="alert">
            {error}
          </div>
        )}
        <div className="login-field">
          <label htmlFor="login-actor-id">账号</label>
          <input
            required id="login-actor-id"
            value={actorId}
            onChange={(event) => setActorId(event.target.value)}
            autoComplete="username"
            autoFocus
          />
        </div>
        <div className="login-field">
          <label htmlFor="login-password">密码</label>
          <input
            required id="login-password"
            type="password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            autoComplete="current-password"
          />
        </div>
        <button type="submit" className="btn btn-primary" disabled={submitting}>
          {submitting ? '正在登录…' : '登录'}
        </button>
      </form>
    </div>
  )
}
