import { useSyncExternalStore } from 'react'
import { getActorId, subscribeActor } from './client'

export function useActorId(): string {
  return useSyncExternalStore(subscribeActor, getActorId, getActorId)
}
