import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type AnchorHTMLAttributes,
  type ReactNode,
} from 'react'
import { confirmAction } from './features/platform/confirm'

export type RouteLocation = {
  path: string
  query: URLSearchParams
  raw: string
}

type LeaveGuard = () => boolean | Promise<boolean>

type RouterValue = {
  canLeave: LeaveGuard
  registerGuard: (guard: LeaveGuard) => () => void
  location: RouteLocation
  navigate: (to: string, options?: { replace?: boolean }) => void
}

const RouterContext = createContext<RouterValue | null>(null)

function normalizePath(path: string): string {
  if (!path || path === '/') {
    return '/'
  }
  const withSlash = path.startsWith('/') ? path : `/${path}`
  return withSlash.length > 1 ? withSlash.replace(/\/+$/, '') : withSlash
}

function parseLocation(): RouteLocation {
  const hash = window.location.hash.replace(/^#/, '')
  let raw = hash
  if (!raw) {
    raw = window.location.pathname
    if (raw === '/' || raw === '/index.html') {
      raw = '/platform'
    }
  }
  if (!raw.startsWith('/')) {
    raw = `/${raw}`
  }
  const queryIndex = raw.indexOf('?')
  const pathPart = queryIndex >= 0 ? raw.slice(0, queryIndex) : raw
  const queryPart = queryIndex >= 0 ? raw.slice(queryIndex + 1) : ''
  return {
    path: normalizePath(pathPart),
    query: new URLSearchParams(queryPart),
    raw,
  }
}

export function RouterProvider({ children }: { children: ReactNode }) {
  const [location, setLocation] = useState<RouteLocation>(() => parseLocation())
  const accepted = useRef(location)
  const guards = useRef(new Set<LeaveGuard>())
  const canLeave = useCallback(async () => {
    for (const check of Array.from(guards.current)) {
      if (!(await check())) return false
    }
    return true
  }, [])
  const registerGuard = useCallback((check: LeaveGuard) => {
    guards.current.add(check)
    return () => { guards.current.delete(check) }
  }, [])

  useEffect(() => {
    // Back/forward can emit both popstate and hashchange for one transition.
    let checkingHistory = false
    const sync = async () => {
      if (checkingHistory) return
      const next = parseLocation()
      if (next.raw === accepted.current.raw) return
      if (next.path !== accepted.current.path) {
        checkingHistory = true
        try {
          if (!(await canLeave())) {
            window.history.replaceState(window.history.state, '', '#' + accepted.current.raw)
            return
          }
        } finally {
          checkingHistory = false
        }
      }
      // The user may have traversed more history while the dialog was open.
      accepted.current = parseLocation()
      setLocation(accepted.current)
    }
    const handleSync = () => { void sync() }
    window.addEventListener('hashchange', handleSync)
    window.addEventListener('popstate', handleSync)
    return () => {
      window.removeEventListener('hashchange', handleSync)
      window.removeEventListener('popstate', handleSync)
    }
  }, [canLeave])

  const navigate = useCallback(async (to: string, options?: { replace?: boolean }) => {
    const previousPath = parseLocation().path
    const clean = to.startsWith('#') ? to.slice(1) : to
    const target = clean.startsWith('/') ? clean : `/${clean}`
    const changingPage = normalizePath(target.split('?')[0]) !== previousPath
    if (changingPage && !(await canLeave())) return
    if (options?.replace) {
      window.history.replaceState(null, '', `#${target}`)
    } else if (window.location.hash !== '#' + target) {
      // This navigation already passed the guard. Assigning location.hash
      // would synchronously re-enter the history listener in Chromium.
      window.history.pushState(null, '', '#' + target)
    }
    accepted.current = parseLocation()
    setLocation(accepted.current)
    // Keep in-page view changes in place, but start a new page at its heading.
    if (parseLocation().path !== previousPath) window.scrollTo(0, 0)
  }, [canLeave])

  const value = useMemo(() => ({ location, navigate, registerGuard, canLeave }), [location, navigate, registerGuard, canLeave])

  return <RouterContext.Provider value={value}>{children}</RouterContext.Provider>
}

export function useUnsavedChanges(dirty: boolean, message: string, isCurrent: () => boolean) {
  const registerGuard = useContext(RouterContext)?.registerGuard
  useEffect(() => {
    if (!dirty) return
    const unregister = registerGuard?.(() =>
      !isCurrent() ||
      confirmAction(message, {
        title: '有未保存的更改',
        confirmLabel: '放弃更改并离开',
        cancelLabel: '继续编辑',
        danger: true,
      }),
    )
    const beforeUnload = (event: BeforeUnloadEvent) => {
      if (!isCurrent()) return
      event.preventDefault()
      event.returnValue = true
    }
    window.addEventListener('beforeunload', beforeUnload)
    return () => {
      unregister?.()
      window.removeEventListener('beforeunload', beforeUnload)
    }
  }, [dirty, message, isCurrent, registerGuard])
}

export function useRouter(): RouterValue {
  const value = useContext(RouterContext)
  if (!value) {
    throw new Error('useRouter 必须在 RouterProvider 内使用')
  }
  return value
}

type LinkProps = Omit<AnchorHTMLAttributes<HTMLAnchorElement>, 'href'> & { to: string }

export function Link({ to, onClick, children, ...rest }: LinkProps) {
  const { navigate } = useRouter()
  return (
    <a
      href={`#${to}`}
      {...rest}
      onClick={(event) => {
        onClick?.(event)
        if (
          event.defaultPrevented ||
          event.button !== 0 ||
          event.metaKey ||
          event.ctrlKey ||
          event.shiftKey ||
          event.altKey
        ) {
          return
        }
        event.preventDefault()
        navigate(to)
      }}
    >
      {children}
    </a>
  )
}

export function Redirect({ to }: { to: string }) {
  const { navigate } = useRouter()
  useEffect(() => {
    navigate(to, { replace: true })
  }, [navigate, to])
  return null
}

export function matchRoute(pattern: string, path: string): Record<string, string> | null {
  const patternSegments = normalizePath(pattern).split('/').filter(Boolean)
  const pathSegments = normalizePath(path).split('/').filter(Boolean)
  const params: Record<string, string> = {}

  for (let i = 0; i < patternSegments.length; i += 1) {
    const segment = patternSegments[i]
    if (segment === '*') {
      params['*'] = pathSegments.slice(i).join('/')
      return params
    }
    const actual = pathSegments[i]
    if (actual === undefined) {
      return null
    }
    if (segment.startsWith(':')) {
      params[segment.slice(1)] = decodeURIComponent(actual)
    } else if (segment !== actual) {
      return null
    }
  }

  if (patternSegments.length !== pathSegments.length) {
    return null
  }
  return params
}
