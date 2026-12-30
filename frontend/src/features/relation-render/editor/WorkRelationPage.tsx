import { useEffect, useState } from 'react'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { PageHeader } from '../../platform/ui'
import { FrozenChoices } from './FrozenChoices'
import { RelationEditor } from './Editor'
import { discover, openDraft } from './workflow'
import type { Scope } from './model'

export function WorkRelationPage({ workId }: { workId: string }) {
  const actor = useActorId()
  return actor && workId
    ? <Work key={JSON.stringify([actor, workId])} actor={actor} workId={workId}/>
    : <p className="notice action-required">请先选择主体和工作项</p>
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
  return <div className="page rr-work">
    <PageHeader title="关系标注" subtitle={<Link className="text-link" data-back to={'/platform/works/'+encodeURIComponent(workId)}>返回工作项概览</Link>} />
    {error ? <div className="notice notice-error"><p role="alert">{error}</p><button type="button" className="btn btn-secondary" onClick={() => retry(n => n + 1)}>重新加载</button></div>
      : !scope ? <p>正在读取冻结命题…</p>
      : <section className="pp-paper">
        <div className="pp-bar"><div className="pp-line"><h2>个人关系草稿</h2><span className="next-step-note">选取命题，保存关系，再核对图示。</span></div>
          <button className="btn btn-primary" disabled={opening} onClick={open}>{opening ? '打开中…' : '开始标注'}</button>
        </div>
        <FrozenChoices points={scope.frozen?.points ?? []} revision={scope.activePRev}/>
      </section>}
  </div>
}
