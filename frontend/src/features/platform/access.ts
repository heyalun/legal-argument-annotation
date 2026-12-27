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

// Task detail has assignments but only the visible task list identifies the owner.
export function useTaskOwner(taskId: string | undefined, me: MeView | null) {
  const actor = useActorId()
  const creator = hasRole(me, 'TASK_CREATOR')
  const [owner, setOwner] = useState<{actor: string; taskId: string}>()
  useEffect(() => {
    let active = true
    setOwner(undefined)
    if (!creator || !taskId) return
    apiRequest<{ tasks: {taskId: string; createdBy: string}[] }>('annotation/tasks')
      .then(data => {
        if (active && data.tasks.some(t => t.taskId === taskId && t.createdBy === actor))
          setOwner({actor, taskId})
      }).catch(() => { if (active) setOwner(undefined) })
    return () => { active = false }
  }, [actor, taskId, creator])
  return creator && owner?.actor === actor && owner.taskId === taskId
}
