import { useContext } from 'react'
import { Link } from '../../../router'
import { WorkContext } from '../workNavigation'
import { stages, flagLabel, shortWorkId } from '../stages'
import { stageRail, stageResponsible } from '../workNext'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'
import { WorkflowActions, relationStaffGap } from './WorkflowActions'

const phaseTitles = ['个人切分', '切分校验', '切分对齐', '命题标注', '命题裁定', '关系标注', '关系裁定', '成果定稿']
export const WORK_SECTIONS = [
  { suffix: 'input', title: '切分对齐', description: '核对分句与统一版本' },
  { suffix: 'proposition', title: '命题标注', description: '查看分句与要素标签' },
  { suffix: 'compare', title: '比对裁定', description: '核对差异与比对报告' },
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
  const canAdvance = !archived && rights.manual && (
    (step === 3 && rights.pa && !!work?.requiredProposition && work.submittedProposition === work.requiredProposition) ||
    (step === 5 && rights.ra && !!work?.requiredRelation && work.submittedRelation === work.requiredRelation)
  )
  const checked = work?.receipt === 'submitted' || work?.receipt === 'unknown'
  const responsible = !checked && step >= 0 && stageResponsible(step, rights)
  const rail = step >= 0 ? stageRail(step, rights, archived) : []
  if (checked && rail[step]?.status === 'current') {
    rail[step].status = 'waiting'
    rail[step].statusLabel = work?.receipt === 'submitted' ? '本人已提交' : '待核实'
  }
  if (canAdvance) {
    rail[step].status = 'current'
    rail[step].statusLabel = '待确认推进'
  }
  const propRound = work?.assignment?.current?.proposition
  const relRound = work?.assignment?.current?.relation
  const relShortage = !archived && rights.owner && (step === 3 || step === 4)
    ? relationStaffGap(relRound) : ''
  const sections = WORK_SECTIONS.filter(section => visible(section.suffix))
  const currentSuffix = step === 7 ? 'graph' : stage?.[2]
  const inRound = step === 3 || step === 5
  const submitted = step === 5 ? work?.submittedRelation : work?.submittedProposition
  const required = step === 5 ? work?.requiredRelation : work?.requiredProposition
  const count = '已提交 ' + (submitted ?? 0) + ' / ' + (required ?? 0) + ' 份'
  const showAction = !archived && !!work?.assignment?.current && responsible && !canAdvance
  const editing = work?.receipt === 'editing'
  const primaryLabel = step === 3 ? (editing ? '继续命题标注' : '前往命题标注')
    : step === 5 ? (editing ? '继续关系标注' : '前往关系标注')
    : step === 4 ? '比对命题' : step === 6 ? '前往关系裁定' : stage?.[3]
  const summary = archived ? '任务已归档' : !work?.assignment?.current ? '暂时无法确认分工'
    : relShortage && !responsible ? '请补齐关系轮人员' : canAdvance ? '本轮提交已收齐' : work?.receipt === 'submitted' ? '本人已提交'
    : work?.receipt === 'unknown' ? '暂时无法核对提交状态'
    : step === 7 ? '工作项已定稿' : responsible ? [
      '核对个人切分', '审核切分结果', '处理切分差异', '标注命题要素',
      '比对并裁定命题', '标注论证关系', '裁定关系并核图',
    ][step] : inRound ? (step === 3 ? '命题标注进行中' : '关系标注进行中') : '等待当前负责人处理'
  const instruction = archived ? '已保存的内容仅供查阅。'
    : !work?.assignment?.current ? '请刷新工作项后重试。'
    : relShortage && !responsible ? '冻结命题前还缺 ' + relShortage + '。请在下方的关系轮补齐并提交人员分配。'
    : work.receipt === 'unknown' ? '请刷新工作项后重试。'
    : canAdvance ? count + '，确认后将进入' + (step === 3 ? '命题裁定。' : '关系裁定。')
    : work.receipt === 'submitted' ? count + '，等待本轮推进。'
    : step === 7 ? '可查看最终命题和关系图示。'
    : !responsible ? inRound ? count + '，等待标注员完成提交。' : '可通过下方阶段导航查阅已有结果。'
    : [
        '检查分句边界，必要时拆分或合并，再提交个人版。',
        '对照各份提交，确定统一切分后放行。',
        '对照分歧位置，核对边界后重新校验。',
        '逐句选择要素类型，保存草稿并确认提交。' + count,
        '先核对比对报告，再保存统一裁定稿和差异认定，最后冻结命题。',
        '选择命题和关系类型，核对图示后提交。' + count,
        '先核对比对报告，再保存最终关系草稿并确认图示。',
      ][step]
  const taskName = work?.assignment?.taskName
  const documentName = work?.assignment?.docCaseNo || work?.assignment?.docTitle

  const base = `/platform/works/${encodeURIComponent(workId)}`

  return (
    <div className="page work-detail">
      <PageHeader
        title="工作项概览"
        subtitle={
          <>
            {work?.taskId ? (
              <Link to={`/platform/tasks/${encodeURIComponent(work.taskId)}`} className="text-link task-back" data-back>
                返回所属任务
              </Link>
            ) : (
              <Link to="/platform/tasks" className="text-link task-back" data-back>
                返回任务列表
              </Link>
            )}
            <span className="work-heading-meta">
              {taskName && taskName !== documentName && <span>任务 {taskName}</span>}
              <span title={workId}>{documentName || '工作项 ' + shortWorkId(workId)}</span>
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
          <section className="panel flow-core">
            <div className="section-head">
              <h2>流程操作</h2>
              <span className={archived ? 'badge badge-locked' : 'muted'}>{archived ? '已归档 · 只读' : work.stateName || stage?.[1] || work.state}</span>
            </div>
            {stage && <div className="stage-track">
              <ol aria-label="工作项进度" className="stage-rail">
                {rail.map((item, i) => (
                  <li key={item.code} aria-current={i === step ? 'step' : undefined}
                    className={`stage-rail-item stage-${item.status}`}>
                    <span className="stage-rail-title">{phaseTitles[i] ?? item.title}</span>
                    <span className="stage-rail-status">{i === 2 && step > 2 ? '已通过' : i === 2 && step < 2 ? '按需处理' : item.statusLabel}</span>
                  </li>
                ))}
              </ol>
              <div className="next-step-banner">
                <div>
                  <strong>{summary}</strong>
                  {work.subFlags?.map(flag => <span key={flag} className="badge badge-warn flow-flag">{flagLabel(flag)}</span>)}
                  <p>{instruction}</p>
                </div>
                <div className="btn-row">
                  {showAction && <>
                    {step === 6 && <Link to={base+'/compare'} className="btn btn-secondary">比对关系</Link>}
                    <Link className="btn btn-primary" to={base+'/'+stage[2]}>{primaryLabel} →</Link>
                    {step === 4 && <Link to={base+'/proposition'} className="btn btn-secondary">填写裁定稿</Link>}
                  </>}
                  {step === 7 && <Link className="btn btn-primary" to={base+'/graph'}>查看正式图示 →</Link>}
                  {step === 7 && rights.canExport && <Link className="btn btn-secondary" to={base+'/export'}>导出成果</Link>}
                </div>
              </div>
            </div>}
            {rights.writable && <WorkflowActions key={workId}
              canAdvance={canAdvance} rights={rights} workId={work.workId} state={work.state}
              etag={work.etag} submissionDigest={work.submissionDigest}
              relationSubmissionDigest={work.relationSubmissionDigest}
              assignment={work.assignment?.current} onChanged={refresh}
            />}
          </section>

          {sections.length > 0 && <section className="panel flow-navigation">
            <div className="section-head"><h2>阶段导航</h2></div>
            <div className="flow-links">
              {sections.map((section,i) => (
                <Link key={section.suffix} to={base+'/'+section.suffix}
                  className="flow-link" aria-current={section.suffix === currentSuffix ? 'step' : undefined}>
                  <span className="flow-number">{String(i+1).padStart(2,'0')}</span>
                  <span><strong>{section.title}</strong>
                    <small>{checked && section.suffix === currentSuffix ? '查看本人标注' : section.description}</small></span>
                  <span aria-hidden="true">→</span>
                </Link>
              ))}
            </div>
          </section>}

          <section className="panel flow-info">
            <div className="section-head"><h2>任务与分工</h2></div>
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
                  {documentName || work.docId || '—'}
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

          <JsonDetails value={{...work, assignment: undefined}} label="查看技术详情" />
        </>
      )}
    </div>
  )
}
