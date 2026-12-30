import { readReceipt, type Receipt } from './receipt'
import { createContext, useEffect, useState } from 'react'
import { apiRequest } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { actorScopedView, beginSameEntityReload, type ActorScopedLoad } from './actorScoped'
import { useTaskOwner, type MeView } from './access'
import { loadAssignment, stages, workRights } from './stages'

type WorkDetail = {
  receipt?: Receipt
  workId: string
  taskId?: string
  docId?: string
  dRev?: string
  gRev?: string
  state: string
  stateName?: string
  subFlags?: string[]
  activePRev?: string | null
  rRev?: string | null
  finalId?: string | null
  requiredProposition?: number
  submittedProposition?: number
  requiredRelation?: number
  submittedRelation?: number
  submissionDigest?: string | null
  relationSubmissionDigest?: string | null
  pRevHistory?: unknown[]
  revision?: number
  etag?: string
  assignment?: Awaited<ReturnType<typeof loadAssignment>>
}

export function useWorkNavigation(workId: string | null, me: MeView | null, overview: boolean) {
  const actorId = useActorId()
  const [workState, setWorkState] = useState<ActorScopedLoad<WorkDetail | null>>({
    actorId: null,
    data: null,
    loading: false,
    error: null,
  })
  const [reloadToken, setReloadToken] = useState(0)

  useEffect(() => {
    if (!workId || !actorId) {
      setWorkState({actorId:null,data:null,loading:false,error:null})
      return
    }
    let active = true
    const requestActor = actorId
    setWorkState((prev) =>
      beginSameEntityReload(prev, requestActor, (data) => data.workId === workId),
    )
    apiRequest<WorkDetail>(`annotation/works/${encodeURIComponent(workId)}`)
      .then(async data => {
        const assignment = active && data.taskId ? await loadAssignment(data.taskId, data.workId).catch(() => undefined) : undefined
        const receipt = overview && active ? await readReceipt(requestActor, data.workId, data.state, apiRequest) : undefined
        return { ...data, assignment, receipt }
      })
      .then((data) => {
        if (active) {
          setWorkState({ actorId: requestActor, data, loading: false, error: null })
        }
      })
      .catch((err: unknown) => {
        if (active) {
          setWorkState({ actorId: requestActor, data: null, loading: false, error: err })
        }
      })
    return () => {
      active = false
    }
  }, [workId, actorId, reloadToken, overview])

  const view = actorScopedView(actorId, workState, null)
  const work = view.data?.workId === workId ? view.data : null
  const rights = workRights(me, useTaskOwner(work?.taskId, me), work?.assignment)
  const step = stages.findIndex(row => row[0] === work?.state)
  function visible(section: string) {
    if (!section) return true
    if (!work || !me) return false
    switch (section) {
      case 'export': return rights.canExport && work.state === 'FINALIZED'
      case 'relation-adjudication': return rights.ra && step >= 5
      case 'relation': return rights.annotateR && step >= 5
      case 'input': return rights.pa || rights.annotateP
      case 'compare': return (rights.pa && step >= 3) || (rights.ra && step >= 5)
      case 'proposition': return step >= 3
      case 'graph': return work.state === 'FINALIZED'
      default: return false
    }
  }
  return {work, step, rights, visible, loading:view.loading, error:view.error,
    refresh: () => setReloadToken(value => value + 1)}
}

export const WorkContext = createContext<ReturnType<typeof useWorkNavigation> | null>(null)
