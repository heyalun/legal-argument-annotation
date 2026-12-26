import { useEffect, useState } from 'react'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { WorkCutPage } from '../../input'
import { WorkPropositionPage } from '../../proposition'
import { WorkRelationPage } from '../../relation-render/editor/WorkRelationPage'
import { WorkGraphPage } from '../../relation-render/graph/WorkGraphPage'
import type { AuthorizedComparison } from '../../relation-render/graph/projectReport'
import { loadAuthorizedComparison } from '../authorizedComparison'
import { PageHeader } from '../ui'
import { CompareSectionPage } from './CompareSectionPage'
import { ExportSectionPage } from './ExportSectionPage'
import { RelationAdjudicationPage } from './RelationAdjudicationPage'

type SectionInfo = {
  title: string
  owner: string
  domainDir: string
  summary: string
  endpoints: string[]
}

const SECTION_INFO: Record<string, SectionInfo> = {
  proposition: {
    title: '命题标注',
    owner: '命题域（丙）',
    domainDir: 'frontend/src/features/proposition/',
    summary: '命题标注员在工作项内编辑并提交个人草稿，裁定者保存统一裁定草稿与理由；冻结后命题集只读，仅可解冻生成新 pRev。',
    endpoints: [
      'GET /api/v1/annotation/works/{w}/drafts/{d}',
      'PUT /api/v1/annotation/works/{w}/drafts/{d}',
      'POST /api/v1/annotation/works/{w}/submissions',
      'POST /api/v1/annotation/works/{w}/freeze',
      'POST /api/v1/annotation/works/{w}/reopen-requests',
    ],
  },
  compare: {
    title: '比对裁定',
    owner: '命题域（丙）',
    domainDir: 'frontend/src/features/proposition/',
    summary: '裁定者查看两两差异、按判定原则裁定，并保存不可变比对报告。',
    endpoints: [
      'POST /api/v1/annotation/works/{w}/proposition-compare',
      'POST /api/v1/annotation/works/{w}/proposition-compare-reports',
      'GET /api/v1/annotation/works/{w}/proposition-compare-reports',
    ],
  },
  relation: {
    title: '关系标注',
    owner: '关系域（丁）',
    domainDir: 'frontend/src/features/relation-render/',
    summary: '冻结命题集就绪后进行关系标注、关系比对裁定与定稿；定稿后关系集只读。',
    endpoints: [
      'POST /api/v1/annotation/works/{w}/drafts/{d}/relations',
      'POST /api/v1/annotation/works/{w}/relation-compare',
      'POST /api/v1/annotation/works/{w}/finalize',
      'GET /api/v1/annotation/works/{w}/history',
    ],
  },
  graph: {
    title: '正式图示',
    owner: '关系域（丁）',
    domainDir: 'frontend/src/features/relation-render/',
    summary: '仅已定稿工作项可读取正式图示（SVG / PNG 共用结构布局与内容边界）。',
    endpoints: ['GET /api/v1/annotation/works/{w}/graph?rev=formal'],
  },
  export: {
    title: '导出',
    owner: '关系域（丁）',
    domainDir: 'frontend/src/features/relation-render/',
    summary: '定稿后创建导出作业，按分卷清单下载制品并支持中断恢复与 Range 续传。',
    endpoints: [
      'POST /api/v1/annotation/exports',
      'GET /api/v1/annotation/exports/{jobId}/files/{part}',
    ],
  },
}

function AuthorizedGraphPage({ workId }: { workId: string }) {
  const actorId = useActorId()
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
    if (!actorId) return
    let active = true
    loadAuthorizedComparison({ workId, requestActor: actorId }).then((outcome) => {
      if (!active) return
      setAuthorizedComparison(outcome.kind === 'ready' ? outcome.comparison : null)
    })
    return () => {
      active = false
    }
  }, [actorId, workId, refreshTick])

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
  const info = SECTION_INFO[section]
  const workBase = `/platform/works/${encodeURIComponent(workId)}`

  if (!info) {
    return (
      <div className="page">
        <PageHeader title="未知工作项页面" subtitle={`section=${section}`} />
        <div className="panel">
          <p>该工作项子路由尚未定义。</p>
          <Link to={workBase} className="text-link">
            ← 返回工作项概览
          </Link>
        </div>
      </div>
    )
  }

  return (
    <div className="page">
      <PageHeader
        title={`${info.title} · ${workId}`}
        subtitle={
          <>
            <Link to={workBase} className="text-link">
              ← 返回工作项概览
            </Link>
          </>
        }
      />

      <section className="panel placeholder-panel">
        <div className="badge-row">
          <span className="badge badge-warn">页面占位</span>
          <span className="badge badge-muted">归属：{info.owner}</span>
        </div>
        <p className="lead">{info.summary}</p>
        <p>
          该页面由 <strong>{info.owner}</strong> 在 <code>{info.domainDir}</code> 下实现；平台已预留路由{' '}
          <code>#/platform/works/:workId/{section}</code>，后续可直接替换占位组件。
        </p>

        <h3 className="sub-heading">可接入的平台后端路由</h3>
        <ul className="endpoint-list">
          {info.endpoints.map((endpoint) => (
            <li key={endpoint}>
              <code>{endpoint}</code>
            </li>
          ))}
        </ul>

        <div className="placeholder-actions">
          <Link to={workBase} className="btn btn-secondary">
            查看工作项概览
          </Link>
          <Link to="/platform/tasks" className="btn btn-ghost">
            返回任务列表
          </Link>
        </div>
      </section>
    </div>
  )
}
