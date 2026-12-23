import { useEffect, useState } from 'react'
import { apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import {
  loadCompareReports,
  submitCompareAction,
  type CompareRound,
} from '../compareActions'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'

type WorkSummary = {
  workId: string
  taskId?: string
  docId?: string
  dRev?: string
  gRev?: string
  state: string
  stateName?: string
  activePRev?: string | null
  submissionDigest?: string | null
  revision?: number
  etag?: string
}

type ElementView = {
  elementId?: string
  displayNo?: number
  typeCode?: string
  start16?: number
  end16?: number
  quoteHash?: string
  flags?: string[]
  reason?: string
  sourceRefs?: unknown
}

type PropositionVersion = {
  userId?: string
  draftId?: string
  revision?: number
  elements?: ElementView[]
}

type PropositionComparison = {
  leftUserId?: string
  leftDraftId?: string
  rightUserId?: string
  rightDraftId?: string
  matches?: Array<{
    left?: ElementView
    right?: ElementView
    overlap?: number
    differences?: string[]
  }>
  unmatchedLeft?: ElementView[]
  unmatchedRight?: ElementView[]
  unmatchedRate?: number
  warningCode?: string | null
  message?: string | null
  blocked?: boolean
}

type RelationSignature = {
  type?: string
  operands?: unknown[]
}

type RelationRow = {
  relationId?: string
  expression?: string
  signature?: RelationSignature
}

type RelationVersion = {
  userId?: string
  draftId?: string
  revision?: number
  relations?: RelationRow[]
}

type RelationComparison = {
  leftUserId?: string
  leftDraftId?: string
  rightUserId?: string
  rightDraftId?: string
  differences?: Array<{
    code?: string
    left?: RelationRow | null
    right?: RelationRow | null
  }>
}

type RelationPresence = {
  signature?: RelationSignature
  presentVersionIds?: string[]
  absentVersionIds?: string[]
  majorityPresent?: boolean | null
}

type AlignmentView = {
  basis?: string
  pRev?: string | null
  mapping?: Array<{ elementId?: string; displayNo?: number; typeCode?: string }>
}

type CompareReport = {
  reportId?: string
  workId?: string
  taskId?: string
  docId?: string
  dRev?: string
  gRev?: string
  cRev?: string
  pRev?: string | null
  round?: CompareRound
  algorithmVersion?: string
  parameters?: Record<string, unknown>
  versions?: Array<PropositionVersion & RelationVersion>
  comparisons?: Array<PropositionComparison & RelationComparison>
  presence?: RelationPresence[]
  alignment?: AlignmentView
  warningCode?: string | null
  message?: string | null
  blocked?: boolean
  submissionSetDigest?: string
  createdAt?: string
  createdBy?: string
  current?: boolean
}

type ReportListResponse = {
  workId?: string
  round?: CompareRound
  reports?: CompareReport[]
  total?: number
}

function formatRate(value: number | undefined): string {
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return '—'
  }
  return `${(value * 100).toFixed(2)}%`
}

function elementLabel(element: ElementView | undefined): string {
  if (!element) {
    return '—'
  }
  const no = typeof element.displayNo === 'number' ? `#${element.displayNo}` : '#?'
  const code = element.typeCode || '?'
  const id = element.elementId || '—'
  return `${no} ${code} · ${id}`
}

function differenceText(codes: string[] | undefined): string {
  return codes && codes.length > 0 ? codes.join('、') : '—'
}

function PropositionResult({ report }: { report: CompareReport }) {
  const versions = (report.versions ?? []).filter(
    (version) => Array.isArray(version.elements),
  ) as PropositionVersion[]
  const comparisons = (report.comparisons ?? []).filter((item) =>
    Array.isArray((item as PropositionComparison).matches),
  ) as PropositionComparison[]

  return (
    <>
      <h3 className="sub-heading">命题轮版本快照</h3>
      <div className="table-wrap">
        <table className="data-table">
          <thead>
            <tr>
              <th>标注员</th>
              <th>草稿</th>
              <th>修订</th>
              <th>要素数</th>
              <th>要素</th>
            </tr>
          </thead>
          <tbody>
            {versions.map((version) => (
              <tr key={`${version.userId}-${version.draftId}`}>
                <td>{version.userId || '—'}</td>
                <td>
                  <code>{version.draftId || '—'}</code>
                </td>
                <td>{version.revision ?? '—'}</td>
                <td>{version.elements?.length ?? 0}</td>
                <td>
                  {(version.elements ?? []).map((element) => (
                    <span key={element.elementId} className="badge badge-muted">
                      {elementLabel(element)}
                    </span>
                  ))}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <h3 className="sub-heading">两两差异</h3>
      {comparisons.length === 0 ? (
        <p className="muted">暂无两两比对结果</p>
      ) : (
        <div className="workflow-stack">
          {comparisons.map((comparison, index) => (
            <details
              key={`${comparison.leftUserId}-${comparison.rightUserId}-${index}`}
              className="json-details"
              open={comparisons.length <= 2}
            >
              <summary>
                {comparison.leftUserId} ↔ {comparison.rightUserId} · 匹配{' '}
                {(comparison.matches ?? []).length} · 未匹配率{' '}
                {formatRate(comparison.unmatchedRate)}
                {comparison.warningCode ? ` · ${comparison.warningCode}` : ''}
              </summary>
              {comparison.warningCode && (
                <div className="notice notice-warn">
                  <strong>{comparison.warningCode}</strong>
                  <p>{comparison.message || '存在上游切割差异提示'}</p>
                </div>
              )}
              {(comparison.matches ?? []).length > 0 && (
                <div className="table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>左侧要素</th>
                        <th>右侧要素</th>
                        <th>重叠分</th>
                        <th>差异</th>
                      </tr>
                    </thead>
                    <tbody>
                      {(comparison.matches ?? []).map((match, matchIndex) => (
                        <tr key={matchIndex}>
                          <td>{elementLabel(match.left)}</td>
                          <td>{elementLabel(match.right)}</td>
                          <td>{match.overlap ?? '—'}</td>
                          <td>{differenceText(match.differences)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
              <p className="hint">
                未匹配左侧：
                {(comparison.unmatchedLeft ?? []).length > 0
                  ? (comparison.unmatchedLeft ?? []).map(elementLabel).join('；')
                  : '无'}
                <br />
                未匹配右侧：
                {(comparison.unmatchedRight ?? []).length > 0
                  ? (comparison.unmatchedRight ?? []).map(elementLabel).join('；')
                  : '无'}
              </p>
            </details>
          ))}
        </div>
      )}
    </>
  )
}

function RelationResult({ report }: { report: CompareReport }) {
  const versions = (report.versions ?? []).filter(
    (version) => Array.isArray(version.relations),
  ) as RelationVersion[]
  const comparisons = (report.comparisons ?? []).filter((item) =>
    Array.isArray((item as RelationComparison).differences),
  ) as RelationComparison[]
  const presence = report.presence ?? []
  const mapping = report.alignment?.mapping ?? []

  return (
    <>
      <h3 className="sub-heading">关系轮版本快照</h3>
      <div className="table-wrap">
        <table className="data-table">
          <thead>
            <tr>
              <th>标注员</th>
              <th>草稿</th>
              <th>修订</th>
              <th>关系</th>
            </tr>
          </thead>
          <tbody>
            {versions.map((version) => (
              <tr key={`${version.userId}-${version.draftId}`}>
                <td>{version.userId || '—'}</td>
                <td>
                  <code>{version.draftId || '—'}</code>
                </td>
                <td>{version.revision ?? '—'}</td>
                <td>
                  {(version.relations ?? []).length > 0 ? (
                    <ul className="endpoint-list">
                      {(version.relations ?? []).map((relation) => (
                        <li key={relation.relationId}>
                          <code>{relation.relationId}</code> {relation.expression || '—'}
                        </li>
                      ))}
                    </ul>
                  ) : (
                    '—'
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <h3 className="sub-heading">两两差异</h3>
      {comparisons.length === 0 ? (
        <p className="muted">暂无两两比对差异</p>
      ) : (
        <div className="workflow-stack">
          {comparisons.map((comparison, index) => (
            <details
              key={`${comparison.leftUserId}-${comparison.rightUserId}-${index}`}
              className="json-details"
              open={comparisons.length <= 2}
            >
              <summary>
                {comparison.leftUserId} ↔ {comparison.rightUserId} · 差异{' '}
                {(comparison.differences ?? []).length} 项
              </summary>
              {(comparison.differences ?? []).length > 0 ? (
                <div className="table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>差异码</th>
                        <th>左侧</th>
                        <th>右侧</th>
                      </tr>
                    </thead>
                    <tbody>
                      {(comparison.differences ?? []).map((difference, diffIndex) => (
                        <tr key={diffIndex}>
                          <td>
                            <code>{difference.code || '—'}</code>
                          </td>
                          <td>{difference.left ? difference.left.expression || '—' : '—'}</td>
                          <td>
                            {difference.right ? difference.right.expression || '—' : '—'}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              ) : (
                <p className="hint">两版关系完全一致</p>
              )}
            </details>
          ))}
        </div>
      )}

      <h3 className="sub-heading">版本存在性（presence）</h3>
      {presence.length === 0 ? (
        <p className="muted">各版本关系签名一致，无需列出差异项</p>
      ) : (
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th>规范签名</th>
                <th>出现版本</th>
                <th>缺失版本</th>
                <th>严格多数</th>
              </tr>
            </thead>
            <tbody>
              {presence.map((item, index) => (
                <tr key={index}>
                  <td>
                    <code>{item.signature?.type || '—'}</code>{' '}
                    {JSON.stringify(item.signature?.operands ?? [])}
                  </td>
                  <td>{(item.presentVersionIds ?? []).join('、') || '—'}</td>
                  <td>{(item.absentVersionIds ?? []).join('、') || '—'}</td>
                  <td>
                    {item.majorityPresent === true
                      ? '是'
                      : item.majorityPresent === false
                        ? '否'
                        : '平票 / 未定'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {report.alignment && (
        <details className="json-details">
          <summary>
            对齐证据 alignment · basis {report.alignment.basis || '—'} · pRev{' '}
            {report.alignment.pRev ?? '—'} · {mapping.length} 项
          </summary>
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>elementId</th>
                  <th>displayNo</th>
                  <th>typeCode</th>
                </tr>
              </thead>
              <tbody>
                {mapping.map((row) => (
                  <tr key={row.elementId}>
                    <td>
                      <code>{row.elementId || '—'}</code>
                    </td>
                    <td>{row.displayNo ?? '—'}</td>
                    <td>{row.typeCode || '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </details>
      )}
    </>
  )
}

function ReportBody({ report }: { report: CompareReport }) {
  return (
    <>
      {report.warningCode && (
        <div className="notice notice-warn">
          <strong>{report.warningCode}</strong>
          <p>{report.message || '存在上游差异提示'}</p>
        </div>
      )}
      <dl className="meta-grid">
        {report.reportId && (
          <div>
            <dt>报告 ID</dt>
            <dd>
              <code>{report.reportId}</code>
            </dd>
          </div>
        )}
        <div>
          <dt>轮次</dt>
          <dd>{report.round || '—'}</dd>
        </div>
        <div>
          <dt>算法</dt>
          <dd>
            <code>{report.algorithmVersion || '—'}</code>
          </dd>
        </div>
        <div>
          <dt>版本标识</dt>
          <dd>
            dRev={report.dRev || '—'} · gRev={report.gRev || '—'} · cRev={report.cRev || '—'}{' '}
            · pRev={report.pRev ?? '—'}
          </dd>
        </div>
        {report.createdAt && (
          <div>
            <dt>创建</dt>
            <dd>
              {report.createdAt} · {report.createdBy || '—'}
            </dd>
          </div>
        )}
        {report.submissionSetDigest && (
          <div>
            <dt>提交集合摘要</dt>
            <dd>
              <code>{report.submissionSetDigest}</code>
            </dd>
          </div>
        )}
      </dl>
      {report.round === 'RELATION' ? (
        <RelationResult report={report} />
      ) : (
        <PropositionResult report={report} />
      )}
      <JsonDetails value={report} label="查看报告/比对原始 JSON" />
    </>
  )
}

export function CompareSectionPage({ workId }: { workId: string }) {
  const actorId = useActorId()
  const [round, setRound] = useState<CompareRound>('PROPOSITION')
  const [workState, setWorkState] = useState<ActorScopedLoad<WorkSummary | null>>({
    actorId: null,
    data: null,
    loading: false,
    error: null,
  })
  const [reloadToken, setReloadToken] = useState(0)
  const [busy, setBusy] = useState<string | null>(null)
  const [actionError, setActionError] = useState<unknown>(null)
  const [result, setResult] = useState<CompareReport | null>(null)
  const [reports, setReports] = useState<CompareReport[]>([])
  const [reportsTotal, setReportsTotal] = useState(0)
  const [reportsLoading, setReportsLoading] = useState(false)
  const [reportsError, setReportsError] = useState<unknown>(null)

  useEffect(() => {
    let active = true
    const requestActor = actorId
    setWorkState((prev) =>
      prev.actorId === requestActor && prev.data?.workId === workId
        ? { ...prev, loading: true, error: null }
        : { actorId: requestActor, data: null, loading: true, error: null },
    )
    apiRequest<WorkSummary>(`annotation/works/${encodeURIComponent(workId)}`)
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

  useEffect(() => {
    setBusy(null)
    setActionError(null)
    setResult(null)
    setReports([])
    setReportsTotal(0)
    setReportsLoading(false)
    setReportsError(null)
  }, [actorId, workId, round])

  const workView = actorScopedView(actorId, workState, null)
  const work = workView.data

  useEffect(() => {
    if (!work) {
      return
    }
    if (work.state === 'PENDING_RELATION_ADJUDICATION') {
      setRound('RELATION')
    } else if (work.state === 'PENDING_PROPOSITION_ADJUDICATION') {
      setRound('PROPOSITION')
    }
  }, [actorId, workId, work?.state])

  const runCompare = async (action: 'compare' | 'save-report') => {
    const requestActor = actorId
    setBusy(action)
    setActionError(null)
    try {
      const outcome = await submitCompareAction({ workId, round, action, requestActor })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setActionError(outcome.error)
        return
      }
      const data = outcome.data as CompareReport
      setResult(data)
      if (action === 'save-report') {
        setReportsLoading(true)
        setReportsError(null)
        try {
          const listOutcome = await loadCompareReports({ workId, round, requestActor })
          if (listOutcome.kind === 'stale') {
            return
          }
          if (listOutcome.kind === 'error') {
            setReportsError(listOutcome.error)
          } else {
            const list = listOutcome.data as ReportListResponse
            setReports(list.reports ?? [])
            setReportsTotal(list.total ?? list.reports?.length ?? 0)
          }
        } finally {
          if (requestActor === getActorId()) {
            setReportsLoading(false)
          }
        }
      }
    } finally {
      if (requestActor === getActorId()) {
        setBusy(null)
      }
    }
  }

  const loadReports = async () => {
    const requestActor = actorId
    setBusy('reports')
    setReportsLoading(true)
    setReportsError(null)
    try {
      const outcome = await loadCompareReports({ workId, round, requestActor })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setReportsError(outcome.error)
        return
      }
      const list = outcome.data as ReportListResponse
      setReports(list.reports ?? [])
      setReportsTotal(list.total ?? list.reports?.length ?? 0)
    } finally {
      if (requestActor === getActorId()) {
        setBusy(null)
        setReportsLoading(false)
      }
    }
  }

  const base = `/platform/works/${encodeURIComponent(workId)}`
  const disabled = busy !== null

  return (
    <div className="page">
      <PageHeader
        title={`比对裁定 · ${workId}`}
        subtitle={
          <>
            <Link to={base} className="text-link">
              ← 返回工作项概览
            </Link>
            {work?.taskId ? ` · 任务 ${work.taskId}` : ''}
          </>
        }
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={workView.loading}
            onClick={() => setReloadToken((value) => value + 1)}
          >
            刷新
          </button>
        }
      />

      <ErrorNotice error={workView.error} />
      {workView.loading && <LoadingLine />}

      {work && (
        <section className="panel">
          <div className="badge-row">
            <span className="badge badge-ok">
              {work.state}
              {work.stateName ? ` · ${work.stateName}` : ''}
            </span>
            {work.activePRev && <span className="badge badge-muted">pRev {work.activePRev}</span>}
          </div>
          <p className="hint">
            正式比对只读派生，不要求 If-Match 或 Idempotency-Key；仅待命题裁定 / 待关系裁定状态可运行。
            当前提交摘要：<code>{work.submissionDigest ?? '—'}</code>
          </p>
          <div className="form-actions">
            <button
              type="button"
              className={round === 'PROPOSITION' ? 'btn btn-primary' : 'btn btn-secondary'}
              onClick={() => setRound('PROPOSITION')}
              disabled={disabled}
            >
              命题轮比对
            </button>
            <button
              type="button"
              className={round === 'RELATION' ? 'btn btn-primary' : 'btn btn-secondary'}
              onClick={() => setRound('RELATION')}
              disabled={disabled}
            >
              关系轮比对
            </button>
          </div>
        </section>
      )}

      <section className="panel">
        <div className="section-head">
          <h2>正式比对与报告</h2>
          <span className="muted">
            {round === 'PROPOSITION' ? 'proposition-compare' : 'relation-compare'}
            {busy ? ` · ${busy}中…` : ''}
          </span>
        </div>
        <div className="form-actions">
          <button
            type="button"
            className="btn btn-primary"
            disabled={disabled}
            onClick={() => void runCompare('compare')}
          >
            {busy === 'compare' ? '比对中…' : '运行只读比对'}
          </button>
          <button
            type="button"
            className="btn btn-secondary"
            disabled={disabled}
            onClick={() => void runCompare('save-report')}
          >
            {busy === 'save-report' ? '保存中…' : '保存不可变比对报告'}
          </button>
          <span className="hint">
            保存报告自动生成 Idempotency-Key，写审计但不改工作项状态与版本。
          </span>
        </div>
        {actionError ? (
          <>
            <p className="hint">比对请求失败：</p>
            <ErrorNotice error={actionError} />
          </>
        ) : null}
        {result && (
          <div className="workflow-result">
            <div className="badge-row">
              <span className="badge badge-ok">{result.reportId ? '已保存的比对报告' : '只读比对结果'}</span>
              {result.current && <span className="badge badge-ok">current</span>}
            </div>
            <ReportBody report={result} />
          </div>
        )}
      </section>

      <section className="panel">
        <div className="section-head">
          <h2>历史比对报告</h2>
          <span className="muted">
            共 {reportsTotal} 份 · 仅当前有效裁定者可回读
          </span>
        </div>
        <div className="form-actions">
          <button
            type="button"
            className="btn btn-secondary"
            disabled={disabled}
            onClick={() => void loadReports()}
          >
            {busy === 'reports' ? '加载中…' : '加载历史报告'}
          </button>
          {reportsLoading && <span className="hint">读取报告列表…</span>}
        </div>
        {reportsError ? <ErrorNotice error={reportsError} /> : null}
        {reports.length === 0 ? (
          <p className="muted empty-line">暂无已保存报告</p>
        ) : (
          <div className="workflow-stack">
            {reports.map((report) => (
              <details key={report.reportId} className="json-details">
                <summary>
                  {report.reportId || '未命名报告'} · {report.round || '—'} ·{' '}
                  {report.current ? '当前有效' : '历史（current=false）'} ·{' '}
                  {report.createdAt || '—'}
                </summary>
                <ReportBody report={report} />
              </details>
            ))}
          </div>
        )}
      </section>
    </div>
  )
}
