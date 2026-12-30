import { lazy, useContext, useEffect, useState } from 'react'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import type { AuthorizedComparison } from '../../relation-render/graph/projectReport'
import { canReadAuthorizedComparison, loadAuthorizedComparison } from '../authorizedComparison'
import { PageHeader } from '../ui'
import { WorkContext } from '../workNavigation'

const WorkCutPage = lazy(() => import('../../input/WorkCutPage').then(m => ({ default: m.WorkCutPage })))
const WorkPropositionPage = lazy(() => import('../../proposition/WorkPropositionPage').then(m => ({ default: m.WorkPropositionPage })))
const WorkRelationPage = lazy(() => import('../../relation-render/editor/WorkRelationPage').then(m => ({ default: m.WorkRelationPage })))
const WorkGraphPage = lazy(() => import('../../relation-render/graph/WorkGraphPage').then(m => ({ default: m.WorkGraphPage })))
const CompareSectionPage = lazy(() => import('./CompareSectionPage').then(m => ({ default: m.CompareSectionPage })))
const ExportSectionPage = lazy(() => import('./ExportSectionPage').then(m => ({ default: m.ExportSectionPage })))
const RelationAdjudicationPage = lazy(() => import('./RelationAdjudicationPage').then(m => ({ default: m.RelationAdjudicationPage })))

function AuthorizedGraphPage({ workId }: { workId: string }) {
  const actorId = useActorId()
  const navigation = useContext(WorkContext)
  const canReadComparison = canReadAuthorizedComparison(navigation?.rights)
  const [refreshTick, setRefreshTick] = useState(0)
  const [authorizedComparison, setAuthorizedComparison] = useState<AuthorizedComparison | null>(
    null,
  )

  useEffect(() => {
    const refresh = () => setRefreshTick((value) => value + 1)
    window.addEventListener('focus', refresh)
    document.addEventListener('visibilitychange', refresh)
    const timer = window.setInterval(refresh, 30000)
    return () => {
      window.removeEventListener('focus', refresh)
      document.removeEventListener('visibilitychange', refresh)
      window.clearInterval(timer)
    }
  }, [])

  useEffect(() => {
    // 主体/工作项/刷新变化先清空旧对照，撤权、报告失效或切换在途回包一律不保留旧图。
    setAuthorizedComparison(null)
    if (!actorId || !canReadComparison) return
    let active = true
    loadAuthorizedComparison({ workId, requestActor: actorId }).then((outcome) => {
      if (!active) return
      setAuthorizedComparison(outcome.kind === 'ready' ? outcome.comparison : null)
    })
    return () => {
      active = false
    }
  }, [actorId, workId, refreshTick, canReadComparison])

  return (
    <WorkGraphPage
      workId={workId}
      authorizedComparison={authorizedComparison ?? undefined}
    />
  )
}

export function WorkSectionPage({ workId, section }: { workId: string; section: string }) {
  if (section === 'input') {
    return <WorkCutPage workId={workId} />
  }
  if (section === 'proposition') {
    return <WorkPropositionPage workId={workId} />
  }
  if (section === 'compare') {
    return <CompareSectionPage workId={workId} />
  }
  if (section === 'relation') {
    return <WorkRelationPage workId={workId} />
  }
  if (section === 'relation-adjudication') {
    return <RelationAdjudicationPage workId={workId} />
  }
  if (section === 'graph') {
    return <AuthorizedGraphPage workId={workId} />
  }
  if (section === 'export') {
    return <ExportSectionPage workId={workId} />
  }
  const workBase = `/platform/works/${encodeURIComponent(workId)}`
  return (
    <div className="page">
      <PageHeader title="未知工作项页面" subtitle={`section=${section}`} />
      <div className="panel">
        <p>该工作项子路由尚未定义。</p>
        <Link to={workBase} className="text-link" data-back>
          返回工作项概览
        </Link>
      </div>
    </div>
  )
}
