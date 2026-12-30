import { useCallback, useEffect, useMemo, useState } from 'react'
import { apiRequest, authHeaders, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { useRouter } from '../../../router'
import { TeachingPracticePage } from '../../input/TeachingPracticePage'
import { LearningPage } from '../../relation-render/learning/LearningPage'
import { knowledgePointHref, learningJump, type Jump, type KnowledgePoint } from '../../relation-render/learning/knowledge'
import { TeachingResultsSection } from './TeachingResultsSection'
import {
  fetchKnowledgePointMap,
  toKnowledgePoint,
  type KnowledgePointMap,
} from './learningDirectory'
import {
  fetchLearningGrantFingerprint,
  LEARNING_GRANT_POLL_MS,
} from './learningGrantWatch'

type ReleaseLite = { releaseId?: string; gRev?: string }
type ClassLite = { groupId?: string; roleInClass?: string }

export function TeachingPage() {
  const actorId = useActorId()
  const { location } = useRouter()
  const [releases, setReleases] = useState<ReleaseLite[]>([])
  const [classesKey, setClassesKey] = useState('')
  const [refreshTick, setRefreshTick] = useState(0)
  const [manualTick, setManualTick] = useState(0)
  const [grantState, setGrantState] = useState<{ actorId: string; fingerprint: string } | null>(
    null,
  )
  const [directory, setDirectory] = useState<{ gRev: string; points: KnowledgePointMap } | null>(
    null,
  )

  useEffect(() => {
    if (!actorId) {
      setReleases([])
      setClassesKey('')
      setDirectory(null)
      return
    }
    let active = true
    const reqActor = actorId
    Promise.all([
      apiRequest<{ releases?: ReleaseLite[] }>('teaching/releases'),
      apiRequest<{ classes?: ClassLite[] }>('teaching/classes'),
    ])
      .then(([releaseRes, classRes]) => {
        if (!active || getActorId() !== reqActor) return
        setReleases(releaseRes.releases ?? [])
        const summary = (classRes.classes ?? [])
          .map((row) => `${row.groupId ?? ''}:${row.roleInClass ?? ''}`)
          .sort()
        setClassesKey(JSON.stringify(summary))
      })
      .catch(() => {
        if (!active || getActorId() !== reqActor) return
        setReleases([])
        setClassesKey('')
      })
    return () => {
      active = false
    }
  }, [actorId, refreshTick])

  useEffect(() => {
    if (typeof window === 'undefined') return
    const onFocus = () => setRefreshTick((value) => value + 1)
    window.addEventListener('focus', onFocus)
    return () => window.removeEventListener('focus', onFocus)
  }, [])

  const target: Jump | undefined = useMemo(() => learningJump(location.query), [location.query])
  const knownRevs = useMemo(() => {
    const values = new Set<string>()
    for (const release of releases) {
      if (release.gRev && release.gRev.trim()) values.add(release.gRev.trim())
    }
    return Array.from(values).sort()
  }, [releases])
  const gRev =
    target?.gRev && knownRevs.includes(target.gRev)
      ? target.gRev
      : (knownRevs[0] ?? 'gRev-v1.2')
  const grantFingerprint = grantState?.actorId === actorId ? grantState.fingerprint : ''
  const grantRevision = `${classesKey}#${grantFingerprint}#${manualTick}`

  useEffect(() => {
    if (!actorId) {
      setGrantState(null)
      return
    }
    if (typeof window === 'undefined') return
    let active = true
    let controller: AbortController | null = null
    const reqActor = actorId
    const check = () => {
      if (!active) return
      controller?.abort()
      const current = new AbortController()
      controller = current
      fetchLearningGrantFingerprint(gRev, reqActor, current.signal).then((fingerprint) => {
        if (
          !active ||
          current.signal.aborted ||
          getActorId() !== reqActor ||
          fingerprint === null
        ) {
          return
        }
        setGrantState((prev) =>
          prev && prev.actorId === reqActor && prev.fingerprint === fingerprint
            ? prev
            : { actorId: reqActor, fingerprint },
        )
      })
    }
    check()
    const timer = window.setInterval(check, LEARNING_GRANT_POLL_MS)
    const onVisibility = () => {
      if (document.visibilityState === 'visible') check()
    }
    if (typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', onVisibility)
    }
    return () => {
      active = false
      controller?.abort()
      window.clearInterval(timer)
      if (typeof document !== 'undefined') {
        document.removeEventListener('visibilitychange', onVisibility)
      }
    }
  }, [actorId, gRev, refreshTick])

  useEffect(() => {
    if (!actorId) {
      setDirectory(null)
      return
    }
    let active = true
    const controller = new AbortController()
    const reqActor = actorId
    fetchKnowledgePointMap(gRev, reqActor, controller.signal)
      .then((points) => {
        if (!active || getActorId() !== reqActor) return
        setDirectory(Object.keys(points).length > 0 ? { gRev, points } : null)
      })
      .catch(() => {
        if (!active || getActorId() !== reqActor) return
        setDirectory(null)
      })
    return () => {
      active = false
      controller.abort()
    }
  }, [actorId, gRev, grantRevision])

  const learningRequest = useCallback<typeof fetch>(
    async (input, init) => {
      const headers = new Headers(init?.headers)
      const auth = authHeaders(actorId)
      for (const [name, value] of Object.entries(auth)) {
        headers.set(name, value)
      }
      return fetch(input, { ...init, headers, cache: 'no-store' })
    },
    [actorId],
  )

  const resolvePoint = useCallback(
    async (jump: Jump, signal: AbortSignal): Promise<KnowledgePoint | null> => {
      if (!actorId || jump.gRev !== gRev) return null
      const points = await fetchKnowledgePointMap(jump.gRev, actorId, signal)
      return toKnowledgePoint(jump.knowledgePointId, jump.gRev, points)
    },
    [actorId, gRev],
  )

  const knowledgePointHrefFor = useCallback(
    (reportGRev: string, allowed: ReadonlySet<string>) => {
      if (!directory || directory.gRev !== reportGRev || reportGRev !== gRev) {
        return undefined
      }
      const authorized = new Set(
        Array.from(allowed).filter((knowledgePointId) => Boolean(directory.points[knowledgePointId])),
      )
      if (authorized.size === 0) return undefined
      return knowledgePointHref(reportGRev, authorized)
    },
    [directory, gRev],
  )

  return (
    <>
      <TeachingPracticePage
        renderResults={({ resultsRevision, ...selection }) => (
          <TeachingResultsSection
            key={resultsRevision}
            {...selection}
            actorId={actorId}
            knowledgePointHrefFor={knowledgePointHrefFor}
          />
        )}
      />
      <section
        className="panel tp-strip"
        data-teaching-section="f9-learning"
        tabIndex={-1}
        style={{ marginTop: 14 }}
      >
        <div className="tp-strip-head">
          <h2 className="tp-strip-title">
            <i className="tp-slash" aria-hidden="true" />
            学习中心
          </h2>
          <p className="tp-strip-note">
            查阅要素定义与关系图例，结合示例文书练习读图。
          </p>
          <button
            type="button"
            className="btn btn-secondary tp-strip-btn"
            onClick={() => {
              setRefreshTick((value) => value + 1)
              setManualTick((value) => value + 1)
            }}
          >
            刷新学习中心
          </button>
        </div>
        <div className="tp-strip-body">
          {!actorId ? (
            <p className="notice action-required">请先登录，再进入学习中心。</p>
          ) : (
            <LearningPage
              key={actorId}
              sessionKey={actorId}
              grantRevision={grantRevision}
              gRev={gRev}
              request={learningRequest}
              target={target}
              resolvePoint={resolvePoint}
            />
          )}
        </div>
      </section>
    </>
  )
}
