import { useEffect, useState } from 'react'
import { read, stillCurrent, type Snapshot } from '../relation-render/adjudication/read'
import { Board } from '../relation-render/adjudication/WorkAdjudicationPage'
import type { RelationImpactRanking } from '../proposition/relationImpact'
import { acceptRelationRanking } from './relationImpact'

export function RelationImpactBoard({ actorId, workId, ranking }: {
  actorId: string
  workId: string
  ranking: RelationImpactRanking | null
}) {
  return <Session
    key={JSON.stringify([
      actorId, workId, ranking?.reportId, ranking?.pRev, ranking?.submissionSetDigest,
    ])}
    actorId={actorId}
    workId={workId}
    ranking={ranking}
  />
}

function Session({ actorId, workId, ranking }: {
  actorId: string
  workId: string
  ranking: RelationImpactRanking | null
}) {
  const [data, setData] = useState<Snapshot>()
  const [message, setMessage] = useState('正在核对版本…')
  const [tick, retry] = useState(0)

  useEffect(() => {
    if (!data) return
    let cancelled = false
    const timer = window.setInterval(async () => {
      if (!await stillCurrent(actorId, data) && !cancelled) {
        setData(undefined)
        setMessage('权限或版本已变化，或连接中断。')
      }
    }, 30000)
    return () => {
      cancelled = true
      window.clearInterval(timer)
    }
  }, [actorId, data])

  useEffect(() => {
    let generation = 0
    function reload() {
      const id = ++generation
      setData(undefined)
      setMessage('正在核对版本…')
      if (document.hidden) return
      read(actorId, workId, () => generation === id).then((result) => {
        if (id === generation) setData(result)
      }).catch((error: unknown) => {
        if (id === generation) {
          setMessage('读取失败，请核对分配、阶段与版本。'
            + ((error as { code?: string } | null)?.code ?? ''))
        }
      })
    }
    reload()
    document.addEventListener('visibilitychange', reload)
    window.addEventListener('focus', reload)
    return () => {
      generation++
      document.removeEventListener('visibilitychange', reload)
      window.removeEventListener('focus', reload)
    }
  }, [actorId, workId, tick])

  if (!data) {
    return <div role="status">{message} <button type="button" onClick={() => retry(tick + 1)}>重新读取</button></div>
  }
  const accepted = acceptRelationRanking(data, ranking)
  return <div data-relation-impact-board data-ranking={accepted ? 'applied' : 'fallback'}>
    <p className="muted">{accepted
      ? '已按当前正式报告、命题轮版本与提交集合摘要应用影响度排名；差异超过 50 处时仅展开前 20 处。'
      : '未获得与当前报告、命题轮版本及提交集合摘要一致的完整影响度排名，按报告顺序显示；差异超过 50 处时仅展开前 20 处。'}</p>
    <Board data={data} ranking={accepted} />
  </div>
}
