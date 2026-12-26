import { useSyncExternalStore } from 'react'
import { getActorId, getSessionToken, subscribeActor } from './client'

export function useActorId(): string {
  return useSyncExternalStore(subscribeActor, getActorId, getActorId)
}

export function useSessionToken(): string {
  return useSyncExternalStore(subscribeActor, getSessionToken, getSessionToken)
}
