import { useEffect, useState } from 'react'
import { read, stillCurrent, type Snapshot } from '../relation-render/adjudication/read'
import { Board, type ReviewActions } from '../relation-render/adjudication/WorkAdjudicationPage'
import type { RelationImpactRanking } from '../proposition/relationImpact'
import { acceptRelationRanking } from './relationImpact'

type Props = {
  actorId: string
  workId: string
  ranking: RelationImpactRanking | null
  reportId?: string
  review?: ReviewActions
}

export function RelationImpactBoard({ actorId, workId, ranking, reportId, review }: Props) {
  return <Session
    key={JSON.stringify([
      actorId, workId, reportId, ranking?.reportId, ranking?.pRev, ranking?.submissionSetDigest,
    ])}
    actorId={actorId}
    workId={workId}
    ranking={ranking} reportId={reportId}
    review={review}
  />
}

function Session({ actorId, workId, ranking, reportId, review }: Props) {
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
      read(actorId, workId, () => generation === id, reportId).then((result) => {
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
  }, [actorId, workId, tick, reportId])

  if (!data) {
    return <div role="status">{message} <button type="button" onClick={() => retry(tick + 1)}>重新读取</button></div>
  }
  const accepted = acceptRelationRanking(data, ranking)
  return <div data-relation-impact-board data-ranking={accepted ? 'applied' : 'fallback'}>
    {data.rows.length > 1 && data.rows.length <= 50 && <p className="muted">
      {accepted ? '按影响范围排序' : '按报告顺序显示'}
    </p>}
    <Board data={data} ranking={accepted} review={reportId && data.reportId === reportId ? review : undefined} />
  </div>
}
