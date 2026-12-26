import { useEffect, useState } from 'react'
import { apiRequest } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, beginSameEntityReload, type ActorScopedLoad } from '../actorScoped'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'
import { WorkflowActions } from './WorkflowActions'

type WorkDetail = {
  workId: string
  taskId?: string
  docId?: string
  dRev?: string
  gRev?: string
  state: string
  stateName?: string
  subFlags?: string[]
  activePRev?: string | null
  rRev?: string | null
  finalId?: string | null
  requiredProposition?: number
  submittedProposition?: number
  requiredRelation?: number
  submittedRelation?: number
  submissionDigest?: string | null
  relationSubmissionDigest?: string | null
  pRevHistory?: unknown[]
  revision?: number
  etag?: string
}

export const WORK_SECTIONS = [
  { suffix: 'input', title: '切分对齐', description: '切割校验与统一切割版' },
  { suffix: 'proposition', title: '命题标注', description: '提交命题草稿与裁定依据' },
  { suffix: 'compare', title: '比对裁定', description: '查看两轮差异并保存比对报告' },
  { suffix: 'relation', title: '关系标注', description: '编辑并提交关系草稿' },
  { suffix: 'relation-adjudication', title: '关系裁定与定稿', description: '逐条认定差异并完成定稿' },
  { suffix: 'graph', title: '正式图示', description: '查看正式论证图示' },
  { suffix: 'export', title: '导出', description: '导出多种格式文件' },
]

export function WorkDetailPage({ workId }: { workId: string }) {
  const actorId = useActorId()
  const [workState, setWorkState] = useState<ActorScopedLoad<WorkDetail | null>>({
    actorId: null,
    data: null,
    loading: false,
    error: null,
  })
  const [reloadToken, setReloadToken] = useState(0)

  useEffect(() => {
    let active = true
    const requestActor = actorId
    setWorkState((prev) =>
      beginSameEntityReload(prev, requestActor, (data) => data.workId === workId),
    )
    apiRequest<WorkDetail>(`annotation/works/${encodeURIComponent(workId)}`)
      .then((data) => {
        if (active) {
          setWorkState({ actorId: requestActor, data, loading: false, error: null })
        }
      })
      .catch((err: unknown) => {
        if (active) {
          setWorkState({ actorId: requestActor, data: null, loading: false, error: err })
        }
      })
    return () => {
      active = false
    }
  }, [workId, actorId, reloadToken])

  const view = actorScopedView(actorId, workState, null)
  const work = view.data
  const loading = view.loading
  const error = view.error

  const base = `/platform/works/${encodeURIComponent(workId)}`

  return (
    <div className="page">
      <PageHeader
        title={`工作项 ${workId}`}
        subtitle={
          <>
            {work?.taskId ? (
              <Link to={`/platform/tasks/${encodeURIComponent(work.taskId)}`} className="text-link">
                ← 返回所属任务 {work.taskId}
              </Link>
            ) : (
              <Link to="/platform/tasks" className="text-link">
                ← 返回任务列表
              </Link>
            )}
          </>
        }
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={loading}
            onClick={() => setReloadToken((value) => value + 1)}
          >
            刷新
          </button>
        }
      />

      <ErrorNotice error={error} />
      {loading && <LoadingLine />}

      {work && (
        <>
          <section className="panel">
            <div className="badge-row">
              <span className="badge badge-ok">{work.stateName || work.state}</span>
              {work.subFlags?.map((flag) => (
                <span key={flag} className="badge badge-warn">
                  {flag}
                </span>
              ))}
            </div>
            <dl className="meta-grid">
              <div>
                <dt>任务</dt>
                <dd>{work.taskId || '—'}</dd>
              </div>
              <div>
                <dt>文书</dt>
                <dd>
                  {work.docId || '—'} · 版本 {work.dRev || '—'}
                </dd>
              </div>
              <div>
                <dt>指南版本</dt>
                <dd>{work.gRev || '—'}</dd>
              </div>
              <div>
                <dt>版本记录</dt>
                <dd>
                  命题轮版本 {work.activePRev ?? '—'} · 关系轮版本 {work.rRev ?? '—'} · 定稿编号{' '}
                  {work.finalId ?? '—'}
                </dd>
              </div>
              <div>
                <dt>提交进度</dt>
                <dd>
                  命题 {work.submittedProposition ?? 0}/{work.requiredProposition ?? 0} · 关系{' '}
                  {work.submittedRelation ?? 0}/{work.requiredRelation ?? 0}
                </dd>
              </div>
              <div>
                <dt>数据版本</dt>
                <dd>{work.revision ?? '—'}</dd>
              </div>
            </dl>
            <details className="json-details">
              <summary>查看提交内容指纹</summary>
              <p className="hint">
                提交内容指纹：<code>{work.submissionDigest ?? '—'}</code>
                <br />
                关系内容指纹：<code>{work.relationSubmissionDigest ?? '—'}</code>
              </p>
            </details>
          </section>

          <WorkflowActions
            workId={work.workId}
            state={work.state}
            stateName={work.stateName}
            etag={work.etag}
            activePRev={work.activePRev}
            submissionDigest={work.submissionDigest}
            relationSubmissionDigest={work.relationSubmissionDigest}
            onChanged={() => setReloadToken((value) => value + 1)}
          />

          <section className="panel">
            <div className="section-head">
              <h2>阶段导航</h2>
              <span className="muted">按阶段进入对应页面</span>
            </div>
            <div className="entry-grid">
              {WORK_SECTIONS.map((section) => (
                <Link key={section.suffix} to={`${base}/${section.suffix}`} className="entry-card">
                  <h3>{section.title}</h3>
                  <p>{section.description}</p>
                </Link>
              ))}
            </div>
          </section>

          <JsonDetails value={work} label="查看技术详情" />
        </>
      )}
    </div>
  )
}
