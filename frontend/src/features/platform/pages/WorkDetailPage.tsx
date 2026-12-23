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
  { suffix: 'input', title: '切分对齐', owner: '输入域（乙）', status: '已接入真实页面' },
  { suffix: 'proposition', title: '命题标注', owner: '命题域（丙）', status: '部分接入（只读查看）' },
  { suffix: 'compare', title: '比对裁定', owner: '命题域（丙）', status: '已接入真实页面' },
  { suffix: 'relation', title: '关系标注', owner: '关系域（丁）', status: '部分接入（关系标注员）' },
  { suffix: 'relation-adjudication', title: '关系裁定与定稿', owner: '平台公共支撑（甲）', status: '已接入真实页面' },
  { suffix: 'graph', title: '正式图示', owner: '关系域（丁）', status: '已接入真实页面' },
  { suffix: 'export', title: '导出', owner: '关系域（丁）', status: '已接入真实页面' },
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
              <span className="badge badge-ok">
                {work.state}
                {work.stateName ? ` · ${work.stateName}` : ''}
              </span>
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
                <dt>文书 / 版本</dt>
                <dd>
                  {work.docId || '—'} / {work.dRev || '—'}
                </dd>
              </div>
              <div>
                <dt>指南版本</dt>
                <dd>{work.gRev || '—'}</dd>
              </div>
              <div>
                <dt>版本指针</dt>
                <dd>
                  <code>pRev={work.activePRev ?? '—'}</code> · <code>rRev={work.rRev ?? '—'}</code>{' '}
                  · <code>finalId={work.finalId ?? '—'}</code>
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
                <dt>修订 / ETag</dt>
                <dd>
                  <code>{work.revision ?? '—'}</code> / <code>{work.etag ?? '—'}</code>
                </dd>
              </div>
            </dl>
            <p className="hint">
              提交摘要：<code>{work.submissionDigest ?? '—'}</code>
              <br />
              关系提交摘要：<code>{work.relationSubmissionDigest ?? '—'}</code>
            </p>
          </section>

          <WorkflowActions
            workId={work.workId}
            state={work.state}
            etag={work.etag}
            activePRev={work.activePRev}
            submissionDigest={work.submissionDigest}
            relationSubmissionDigest={work.relationSubmissionDigest}
            onChanged={() => setReloadToken((value) => value + 1)}
          />

          <section className="panel">
            <div className="section-head">
              <h2>工作项页面入口</h2>
              <span className="muted">
                切分对齐、比对裁定、关系裁定与定稿、导出、正式图示已接入真实页面；命题标注部分接入（只读查看，写入待正式绑定）；关系标注部分接入（关系标注员草稿与提交已接入）
              </span>
            </div>
            <div className="entry-grid">
              {WORK_SECTIONS.map((section) => (
                <Link key={section.suffix} to={`${base}/${section.suffix}`} className="entry-card">
                  <h3>{section.title}</h3>
                  <p>
                    {section.owner} · {section.status}
                  </p>
                </Link>
              ))}
            </div>
          </section>

          <JsonDetails value={work} label="查看工作项原始响应" />
        </>
      )}
    </div>
  )
}
