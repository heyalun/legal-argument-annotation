import { useContext } from 'react'
import { Link } from '../../../router'
import { WorkContext } from '../workNavigation'
import { stages, flagLabel, shortWorkId, workLabel } from '../stages'
import { stageRail, stageResponsible } from '../workNext'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'
import { WorkflowActions } from './WorkflowActions'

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
  const navigation = useContext(WorkContext)
  if (!navigation) return <LoadingLine />
  const {work, rights, step, visible, loading, error, refresh} = navigation
  const stage = stages[step]
  const archived = !!work?.assignment?.archived
  const responsible = step >= 0 && stageResponsible(step, rights)
  const rail = step >= 0 ? stageRail(step, rights, archived) : []
  const propRound = work?.assignment?.current?.proposition
  const relRound = work?.assignment?.current?.relation
  const sections = WORK_SECTIONS.filter(section => visible(section.suffix))
  const currentSuffix = step === 7 ? 'graph' : stage?.[2]
  const orderedSections = step === 7
    ? [
        ...sections.filter(section => section.suffix === 'graph'),
        ...sections.filter(section => section.suffix === 'export'),
        ...sections.filter(section => section.suffix !== 'graph' && section.suffix !== 'export'),
      ]
    : [
        ...sections.filter(section => section.suffix === currentSuffix),
        ...sections.filter(section => section.suffix !== currentSuffix),
      ]
  const readableName = workLabel(work?.assignment)

  const base = `/platform/works/${encodeURIComponent(workId)}`

  return (
    <div className="page">
      <PageHeader
        title="工作项概览"
        subtitle={
          <>
            {work?.taskId ? (
              <Link to={`/platform/tasks/${encodeURIComponent(work.taskId)}`} className="text-link">
                ← 返回所属任务
              </Link>
            ) : (
              <Link to="/platform/tasks" className="text-link">
                ← 返回任务列表
              </Link>
            )}
            <span className="work-heading-meta">
              {readableName && <span>{readableName}</span>}
              <span title={workId}>工作项 {shortWorkId(workId)}</span>
            </span>
          </>
        }
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={loading}
            onClick={refresh}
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
            {stage && <div className="stage-track">
              <ol aria-label="工作项进度" className="stage-rail">
                {rail.map((item, i) => (
                  <li
                    key={item.code}
                    aria-current={i === step ? 'step' : undefined}
                    className={`stage-rail-item stage-${item.status}`}
                  >
                    <span className="stage-rail-title">{item.title}</span>
                    <span className="stage-rail-status">{item.statusLabel}</span>
                  </li>
                ))}
              </ol>
              <div className="next-step-banner">
                <div>
                  <strong>第 {step+1} / {stages.length} 阶段 · {stage[1]}</strong>
                  {archived ? <p>任务已归档，仅供查阅。</p> :
                    !work.assignment?.current ? <p>无法确认当前分工，请刷新重试。</p> :
                    responsible ? <p>当前阶段由你负责：{stage[3]}。完成后按流程推进到下一阶段。</p> :
                    <p>等待本阶段负责人处理，可在下方查看进度。</p>}
                </div>
                <div className="btn-row">
                  {!archived && work.assignment?.current && responsible && (
                    <Link className="btn btn-primary" to={base+'/'+stage[2]}>{stage[3]} →</Link>
                  )}
                  {step === 7 && rights.canExport && <Link className="btn btn-secondary" to={base+'/export'}>导出成果</Link>}
                </div>
              </div>
            </div>}
            {(!stage || !!work.subFlags?.length) && <div className="badge-row">
              {!stage && <span className="badge badge-ok">{work.stateName || work.state}</span>}
              {work.subFlags?.map((flag) => (
                <span key={flag} className="badge badge-warn">
                  {flagLabel(flag)}
                </span>
              ))}
            </div>}
            <dl className="meta-grid">
              <div>
                <dt>任务</dt>
                <dd>
                  {work.assignment?.taskName ? `${work.assignment.taskName} · ` : ''}
                  {work.taskId || '—'}
                </dd>
              </div>
              <div>
                <dt>文书</dt>
                <dd>
                  {work.assignment?.docTitle ? `${work.assignment.docTitle} · ` : ''}
                  {work.docId || '—'} · 版本 {work.dRev || '—'}
                </dd>
              </div>
              <div>
                <dt>指南版本</dt>
                <dd>{work.gRev || '—'}</dd>
              </div>
              <div>
                <dt>提交进度</dt>
                <dd>
                  命题 {work.submittedProposition ?? 0}/{work.requiredProposition ?? 0} · 关系{' '}
                  {work.submittedRelation ?? 0}/{work.requiredRelation ?? 0}
                </dd>
              </div>
            </dl>
            {(propRound || relRound) && (
              <div className="assignment-summary">
                <h3 className="sub-heading">当前分工</h3>
                <dl className="meta-grid">
                  <div>
                    <dt>命题轮标注员</dt>
                    <dd>{propRound?.annotatorIds?.join('、') || '待分配'}</dd>
                  </div>
                  <div>
                    <dt>命题轮裁定者</dt>
                    <dd>{propRound?.adjudicatorId || '待分配'}</dd>
                  </div>
                  <div>
                    <dt>关系轮标注员</dt>
                    <dd>{relRound?.annotatorIds?.join('、') || '待分配'}</dd>
                  </div>
                  <div>
                    <dt>关系轮裁定者</dt>
                    <dd>{relRound?.adjudicatorId || '待分配'}</dd>
                  </div>
                </dl>
              </div>
            )}
          </section>

          {rights.writable && <WorkflowActions
            rights={rights}
            workId={work.workId}
            state={work.state}
            stateName={work.stateName}
            etag={work.etag}
            submissionDigest={work.submissionDigest}
            relationSubmissionDigest={work.relationSubmissionDigest}
            assignment={work.assignment?.current}
            onChanged={refresh}
          />}

          {sections.length > 0 && <section className="panel">
            <div className="section-head">
              <h2>阶段导航</h2>
              <span className="muted">按阶段进入对应页面</span>
            </div>
            <div className="entry-grid">
              {orderedSections.map((section) => (
                <Link key={section.suffix} to={`${base}/${section.suffix}`} className="entry-card">
                  <h3>{section.title}</h3>
                  <p>{section.description}</p>
                </Link>
              ))}
            </div>
          </section>}

          <JsonDetails value={{...work, assignment: undefined}} label="查看技术详情" />
        </>
      )}
    </div>
  )
}
