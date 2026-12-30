import { elementGroup } from '../../elementGroup'
import { useState } from 'react'

type Interval = { start16: number; end16: number }
type Weights = { element: number; relation: number }
type Dimension = 'element' | 'relation'
type ElementDifference = 'TYPE_DIFF' | 'BOUNDARY_DIFF' | 'MISSING_ELEMENT' | 'EXTRA_ELEMENT'
type RelationDifference = 'RELATION_TYPE_WRONG' | 'DIRECTION_REVERSED' | 'RELATION_MISSING' | 'RELATION_EXTRA'

type ElementValue = { elementId: string; displayNo: number; range: Interval; typeCode: string; text: string }
type ElementRow = { standard: ElementValue | null; answer: ElementValue | null; differences: ElementDifference[] }
type RelationValue = { relationId: string; expression: string }
type RelationRow = { standard: RelationValue | null; answer: RelationValue | null; difference: RelationDifference }
type ReportVersion = { standardSetId: string; sRev: string; algorithmVersion: string; weights: Weights }

export type TeachingComparisonReport = {
  overview: ReportVersion & {
    reportId: string
    overallRate: number | null
    dimensions: { dimension: Dimension; comparable: number; consistent: number; score: number | null; excluded: number }[]
  }
  questionId: string
  dRev: string
  gRev: string
  elements: ElementRow[]
  relationDifferences: RelationRow[]
  excludedRelations: {
    side: 'STANDARD' | 'ANSWER'
    relationId: string
    expression: string | null
    reason: string
    unmatchedElementIds: string[]
    excludedChildIds: string[]
  }[]
}

export type TeachingExplanation = {
  element: ElementRow | null
  relation: RelationRow | null
  criterionRange: Interval
  criterionText: string
  guideLocator: string | null
  guideQuote: string | null
  knowledgePointId: string
  suggestion: string
  disputed: boolean
}

export type TeachingClassSummary = {
  cohort: ReportVersion & { questionId: string }
  attemptPolicy: 'SINGLE' | 'MULTI_BEST' | 'MULTI_LATEST'
  assigned: number
  submitted: number
  reported: number
  comparable: number
  submittedWithoutReport: number
  reportedWithoutComparableResult: number
  pendingComparison?: number
  submissionRate: number | null
  averageConsistency: number | null
  smallSample: boolean
  elementDifferences: { difference: ElementDifference; standardType: string | null; answerType: string | null; count: number }[]
  relationDifferences: { difference: RelationDifference; count: number }[]
}

const elementNames: Record<ElementDifference, string> = {
  TYPE_DIFF: '类型差异',
  BOUNDARY_DIFF: '边界差异',
  MISSING_ELEMENT: '漏标要素',
  EXTRA_ELEMENT: '多标要素',
}
const relationNames: Record<RelationDifference, string> = {
  RELATION_TYPE_WRONG: '关系类型误判',
  DIRECTION_REVERSED: '方向或指向差异',
  RELATION_MISSING: '漏标关系',
  RELATION_EXTRA: '多标关系',
}
const dimensionNames: Record<Dimension, string> = { element: '要素', relation: '关系' }
const attemptPolicyNames: Record<TeachingClassSummary['attemptPolicy'], string> = {
  SINGLE: '单次提交',
  MULTI_BEST: '多次取最高',
  MULTI_LATEST: '多次取最后一次',
}
const percentFormat = new Intl.NumberFormat('zh-CN', { style: 'percent', minimumFractionDigits: 2 })

function percent(value: number | null) {
  return value === null ? '无可比数据' : percentFormat.format(value)
}

function range(value: Interval) {
  return '[' + value.start16 + ', ' + value.end16 + ')'
}

function elementValue(value: ElementValue | null) {
  return value ? <><strong className="tp-result-type" data-element={elementGroup(value.typeCode)}>
    {value.typeCode}</strong> <small>{range(value.range)}</small> {value.text}</> : '—'
}

function elementKey(row: ElementRow) {
  return JSON.stringify([row.standard?.elementId, row.answer?.elementId])
}

/** Host applications only pass a report after verifying standard publication and object access. */
export function TeachingReportPanel({ report, explanations = [], knowledgePointHref, teacher = false, elementsOnly, attemptId, paramsDigest }: {
  report: TeachingComparisonReport
  teacher?: boolean
  elementsOnly?: boolean
  attemptId?: string
  paramsDigest?: string
  explanations?: TeachingExplanation[]
  knowledgePointHref?: (knowledgePointId: string) => string | undefined
}) {
  const overview = report.overview
  const comparable = overview.dimensions.filter(row => row.comparable > 0)
  const hasComparableRelations = comparable.some(row => row.dimension === 'relation')
  const omitRelations = elementsOnly && !hasComparableRelations && !report.excludedRelations.length &&
    !report.relationDifferences.length && !overview.dimensions.some(row => row.dimension === 'relation' && row.excluded)
  const dimensions = omitRelations ? overview.dimensions.filter(row => row.dimension === 'element') : overview.dimensions
  const weights = <>配置权重：要素 {percent(overview.weights.element)} / 关系 {percent(overview.weights.relation)}</>
  return <>
    <section className="panel" aria-label="一致率概览">
      <h2>作答与标准比对</h2>
      <p>总一致率 {percent(overview.overallRate)}</p>
      {comparable.length !== 1 && <p>{weights}</p>}
      {comparable.length === 1 &&
        <p>本报告仅{dimensionNames[comparable[0].dimension]}可比，有效权重为 100%。</p>}
      <details className="tp-report-meta"><summary>比对依据与版本</summary>
        {comparable.length === 1 && <div>{weights}</div>}
        题目 {report.questionId} · 文书 {report.dRev} · 指南 {report.gRev} · 标准集 {overview.standardSetId} · 标准版 {overview.sRev}
        {' · 算法 '}{overview.algorithmVersion}
        <div>{attemptId && <>作答 {attemptId} · </>}报告 {overview.reportId}{paramsDigest && <> · 参数摘要 {paramsDigest}</>}</div>
      </details>
      <div className="table-wrap">
        <table className="data-table">
          <caption>各维度一致率</caption>
          <thead><tr><th scope="col">维度</th><th scope="col">一致 / 可比</th>
            <th scope="col">一致率</th><th scope="col">排除数</th></tr></thead>
          <tbody>{dimensions.map(row => <tr key={row.dimension}>
            <th scope="row">{dimensionNames[row.dimension]}</th><td>{row.consistent} / {row.comparable}</td>
            <td>{row.score === null ? '不适用' : percent(row.score)}</td><td>{row.excluded}</td>
          </tr>)}</tbody>
        </table>
      </div>
    </section>
    {explanations.length > 0 && <ExplanationPanel key={overview.reportId} rows={explanations}
      knowledgePointHref={knowledgePointHref} />}
    <section className="panel">
      <h2>逐要素对照</h2>
      <div className="table-wrap">
        <table className="data-table">
          <thead><tr><th scope="col">标准</th><th scope="col">{teacher ? '学生作答' : '本人作答'}</th><th scope="col">差异</th></tr></thead>
          <tbody>{report.elements.map(row => <tr key={elementKey(row)} data-different={row.differences.length > 0 || undefined}>
            <td>{elementValue(row.standard)}</td><td>{elementValue(row.answer)}</td>
            <td>{row.differences.length ? row.differences.map(code => elementNames[code]).join('、') : '一致'}</td>
          </tr>)}</tbody>
        </table>
      </div>
      {!report.elements.length && <p className="muted">没有可列出的要素。</p>}
    </section>
    {!omitRelations && <section className="panel">
      <h2>关系差异</h2>
      {report.relationDifferences.length === 0 ? <p className="muted">
        {hasComparableRelations ? '可比关系未发现差异。' : '没有可比关系。'}
      </p> :
        <div className="table-wrap">
          <table className="data-table">
            <thead><tr><th scope="col">差异</th><th scope="col">标准</th><th scope="col">{teacher ? '学生作答' : '本人作答'}</th></tr></thead>
            <tbody>{report.relationDifferences.map(row => <tr
              key={JSON.stringify([row.standard?.relationId, row.answer?.relationId])}>
              <td className="tp-result-diff">{relationNames[row.difference]}</td><td>{row.standard?.expression ?? '—'}</td>
              <td>{row.answer?.expression ?? '—'}</td>
            </tr>)}</tbody>
          </table>
        </div>}
      {report.excludedRelations.length > 0 && <>
        <h3>不可比关系</h3>
        <ul>{report.excludedRelations.map(row => <li key={JSON.stringify([row.side, row.relationId])}>
          {row.side === 'STANDARD' ? '标准' : '作答'} · {row.expression ?? row.relationId} · {row.reason}
          {row.unmatchedElementIds.length > 0 && <> · 未对齐要素 {row.unmatchedElementIds.join('、')}</>}
          {row.excludedChildIds.length > 0 && <> · 不可比子关系 {row.excludedChildIds.join('、')}</>}
        </li>)}</ul>
      </>}
    </section>}
  </>
}

function ExplanationPanel({ rows, knowledgePointHref }: {
  rows: TeachingExplanation[]
  knowledgePointHref?: (knowledgePointId: string) => string | undefined
}) {
  const [position, setPosition] = useState(0)
  const index = Math.min(position, rows.length - 1)
  const row = rows[index]
  const href = knowledgePointHref?.(row.knowledgePointId)
  const heading = row.element?.differences.map(code => elementNames[code]).join('、')
    ?? (row.relation && relationNames[row.relation.difference])
  return <section className="panel" aria-label="已发布的差异讲解">
    <h2>差异讲解</h2>
    <div className="form-actions">
      <button type="button" className="btn btn-secondary" disabled={index === 0}
        onClick={() => setPosition(index - 1)}>上一条</button>
      <span aria-live="polite">{index + 1} / {rows.length}</span>
      <button type="button" className="btn btn-secondary" disabled={index === rows.length - 1}
        onClick={() => setPosition(index + 1)}>下一条</button>
    </div>
    <details key={index} open>
      <summary>{heading}</summary>
      {row.disputed && <p>该处存在学理争议。</p>}
      <p>原文判据 {range(row.criterionRange)} · <mark>{row.criterionText}</mark></p>
      <p>标准：{row.element ? elementValue(row.element.standard) : row.relation?.standard?.expression ?? '—'}</p>
      <p>作答：{row.element ? elementValue(row.element.answer) : row.relation?.answer?.expression ?? '—'}</p>
      {row.guideQuote && <>
        <p>指南依据 {row.guideLocator}</p>
        <blockquote>{row.guideQuote}</blockquote>
      </>}
      <p>复习建议：{row.suggestion}</p>
      {href && <a href={href}>前往对应知识点</a>}
    </details>
  </section>
}

/** Display only the authorized aggregate. Learner drill-down is gated by the teaching host. */
export function TeachingLearningPanel({ summary }: { summary: TeachingClassSummary }) {
  return <>
    <section className="panel" aria-label="班级学情概览">
      <h2>班级学情</h2>
      <dl className="tp-result-summary">
        <div><dt>平均一致率</dt><dd>{percent(summary.averageConsistency)}</dd></div>
        <div><dt>提交人数及提交率</dt><dd>{summary.submitted} · {percent(summary.submissionRate)}</dd></div>
        <div><dt>已取得报告 / 纳入当前一致率</dt><dd>{summary.reported} / {summary.comparable}</dd></div>
        <div><dt>布置人数</dt><dd>{summary.assigned}</dd></div>
        {summary.pendingComparison != null && <div><dt>待比对人数</dt><dd>{summary.pendingComparison}</dd></div>}
        <div><dt>已提交但无报告 / 有报告但未纳入</dt><dd>{summary.submittedWithoutReport} / {summary.reportedWithoutComparableResult}</dd></div>
      </dl>
      <details className="tp-report-meta">
        <summary>统计口径与版本</summary>
        题目 {summary.cohort.questionId} · {attemptPolicyNames[summary.attemptPolicy]}
        {' · 标准集 '}{summary.cohort.standardSetId} · 标准版 {summary.cohort.sRev} · 算法 {summary.cohort.algorithmVersion}
        {' · 配置权重 '}{percent(summary.cohort.weights.element)} / {percent(summary.cohort.weights.relation)}
      </details>
      {summary.smallSample && <p className="notice notice-warn">样本过小，统计结论仅供参考。</p>}
    </section>
    <section className="panel">
      <h2>要素差异分布</h2>
      {summary.elementDifferences.length === 0 ? <p className="muted">没有可列出的要素差异。</p> :
        <div className="table-wrap">
          <table className="data-table">
            <thead><tr><th scope="col">差异</th><th scope="col">标准类型</th>
              <th scope="col">作答类型</th><th scope="col">次数</th></tr></thead>
            <tbody>{summary.elementDifferences.map(row => <tr
              key={JSON.stringify([row.difference, row.standardType, row.answerType])}>
              <td>{elementNames[row.difference]}</td><td>{row.standardType ?? '—'}</td>
              <td>{row.answerType ?? '—'}</td><td>{row.count}</td>
            </tr>)}</tbody>
          </table>
        </div>}
      <h2>关系差异分布</h2>
      {summary.relationDifferences.length === 0 ? <p className="muted">没有可列出的关系差异。</p> :
        <ul>{summary.relationDifferences.map(row => <li key={row.difference}>
          {relationNames[row.difference]} · {row.count}
        </li>)}</ul>}
    </section>
  </>
}
