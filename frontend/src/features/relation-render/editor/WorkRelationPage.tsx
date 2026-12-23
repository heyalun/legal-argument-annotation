import { useEffect, useState } from 'react'
import { useActorId } from '../../../api/useActor'
import { RelationEditor } from './Editor'
import { discover, openDraft } from './workflow'
import type { Scope } from './model'

export function WorkRelationPage({ workId }: { workId: string }) {
  const actor = useActorId()
  return actor && workId
    ? <Work key={JSON.stringify([actor, workId])} actor={actor} workId={workId}/>
    : <p>请先选择主体和工作项</p>
}

function Work({ actor, workId }: { actor: string; workId: string }) {
  const [scope, setScope] = useState<Scope>()
  const [attempt, retry] = useState(0)
  const [error, setError] = useState('')
  const [opening, setOpening] = useState(false)

  useEffect(() => {
    let active = true
    setError('')
    setScope(undefined)
    discover(actor, workId).then(
      value => { if (active) setScope(value) },
      err => { if (active) setError(String(err)) }
    )
    return () => { active = false }
  }, [actor, workId, attempt])

  async function open() {
    if (!scope || opening) return
    setOpening(true)
    try {
      await openDraft(scope)
      retry(n => n + 1)
    } catch (err) {
      setError(String(err))
    } finally {
      setOpening(false)
    }
  }

  if (scope?.draftId) return <RelationEditor scope={scope}/>
  return <section className="rr-editor">
    <h2>关系标注</h2>
    {error ? <><p role="alert">{error}</p><button onClick={() => retry(n => n + 1)}>重新加载</button></>
      : !scope ? <p>正在读取本人草稿…</p>
      : <><p>{actor} · {workId} · {scope.activePRev}　尚无本人关系草稿</p>
        <button disabled={opening} onClick={open}>开通本人草稿</button></>}
  </section>
}
