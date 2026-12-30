import { createContext, useContext, useEffect, useState } from 'react'
import { apiRequest } from '../../api/client'
import { useActorId } from '../../api/useActor'

export type MeView = { userId: string; roles?: string[]; systemPermissions?: string[] }
export const AccountContext = createContext<MeView | null>(null)
export function useAccount() {
  return useContext(AccountContext)
}

export function hasRole(me: MeView | null, ...roles: string[]) {
  return !!me?.roles?.some(role => roles.includes(role))
}

// Navigation hints only. Object grants and every write remain server-authorized.
export function showEntry(me: MeView | null, path: string) {
  const permissions = me?.systemPermissions ?? []
  switch (path) {
    case '/platform/accounts': return permissions.includes('ACCOUNT_MANAGE')
    case '/platform/backup': return permissions.includes('BACKUP_RESTORE')
    case '/platform/audit': return permissions.includes('AUDIT_READ')
    case '/platform/input': return hasRole(me, 'TASK_CREATOR')
    case '/platform/tasks': return hasRole(me, 'TASK_CREATOR', 'PROPOSITION_ANNOTATOR',
      'PROPOSITION_ADJUDICATOR', 'RELATION_ANNOTATOR', 'RELATION_ADJUDICATOR')
    case '/teaching': return hasRole(me, 'TEACHER', 'STUDENT')
    default: return true
  }
}

type OwnedTaskSummary = {
  taskId: string
  createdBy: string
  etag?: string
  missingForPublish?: string[]
}

// The list supplies both ownership and the server's checks for a saved draft.
export function useOwnedTaskSummary(taskId: string | undefined, me: MeView | null, reloadToken = 0) {
  const actor = useActorId()
  const creator = hasRole(me, 'TASK_CREATOR')
  const [owned, setOwned] = useState<OwnedTaskSummary>()
  useEffect(() => {
    let active = true
    if (!creator || !taskId || !actor) {
      setOwned(undefined)
      return
    }
    apiRequest<{ tasks: OwnedTaskSummary[] }>('annotation/tasks')
      .then(data => {
        if (active) setOwned(data.tasks.find(t => t.taskId === taskId && t.createdBy === actor))
      }).catch(() => { if (active) setOwned(undefined) })
    return () => { active = false }
  }, [actor, taskId, creator, reloadToken])
  return creator && owned?.createdBy === actor && owned.taskId === taskId ? owned : undefined
}

export function useTaskOwner(taskId: string | undefined, me: MeView | null) {
  return !!useOwnedTaskSummary(taskId, me)
}
