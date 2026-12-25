import { useActorId } from '../../../api/useActor'
import { TeachingPracticePage } from '../../input/TeachingPracticePage'
import { TeachingResultsSection } from './TeachingResultsSection'

export function TeachingPage() {
  const actorId = useActorId()
  return (
    <>
      <TeachingPracticePage />
      <TeachingResultsSection key={actorId || '__anon__'} actorId={actorId} />
    </>
  )
}
