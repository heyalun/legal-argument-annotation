import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type AnchorHTMLAttributes,
  type ReactNode,
} from 'react'

export type RouteLocation = {
  path: string
  query: URLSearchParams
  raw: string
}

type RouterValue = {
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

  useEffect(() => {
    const sync = () => setLocation(parseLocation())
    window.addEventListener('hashchange', sync)
    window.addEventListener('popstate', sync)
    return () => {
      window.removeEventListener('hashchange', sync)
      window.removeEventListener('popstate', sync)
    }
  }, [])

  const navigate = useCallback((to: string, options?: { replace?: boolean }) => {
    const clean = to.startsWith('#') ? to.slice(1) : to
    const target = clean.startsWith('/') ? clean : `/${clean}`
    if (options?.replace) {
      window.history.replaceState(null, '', `#${target}`)
      setLocation(parseLocation())
    } else {
      window.location.hash = target
    }
  }, [])

  const value = useMemo(() => ({ location, navigate }), [location, navigate])

  return <RouterContext.Provider value={value}>{children}</RouterContext.Provider>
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
