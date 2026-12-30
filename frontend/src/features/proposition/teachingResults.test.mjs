import assert from 'node:assert/strict'
import test from 'node:test'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'

test('教学报告保留原配置权重、区分不可比，并只呈现传入的已发布讲解', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const { TeachingReportPanel } = await server.ssrLoadModule('/src/features/proposition/TeachingResults.tsx')
    const value = { elementId: 's1', displayNo: 1, range: { start16: 0, end16: 2 }, typeCode: 'SF', text: '事实' }
    const row = { standard: value, answer: { ...value, elementId: 'a1', typeCode: 'SM' }, differences: ['TYPE_DIFF'] }
    const report = {
      overview: {
        reportId: 'r1', standardSetId: 'set1', sRev: 's1', algorithmVersion: 'consistency-v1.2',
        weights: { element: 0, relation: 1 }, overallRate: 0,
        dimensions: [
          { dimension: 'element', comparable: 1, consistent: 0, score: 0, excluded: 0 },
          { dimension: 'relation', comparable: 0, consistent: 0, score: null, excluded: 1 },
        ],
      },
      questionId: 'q1', dRev: 'd1', gRev: 'g1', elements: [row], relationDifferences: [],
      excludedRelations: [{ side: 'ANSWER', relationId: 'r1', expression: 'S(p1,p2)', reason: '上游未对齐',
        unmatchedElementIds: ['p2'], excludedChildIds: [] }],
    }
    const without = renderToStaticMarkup(createElement(TeachingReportPanel, { report }))
    assert.ok(without.includes('总一致率 0.00%'))
    assert.ok(without.includes('配置权重：要素 0.00% / 关系 100.00%'))
    assert.ok(without.includes('题目 q1'))
    assert.ok(without.includes('本报告仅要素可比，有效权重为 100%'))
    assert.match(without, /没有可比关系/)
    assert.match(without, /上游未对齐/)
    assert.doesNotMatch(without, /差异讲解/)

    const elementsOnly = renderToStaticMarkup(createElement(TeachingReportPanel, {
      teacher: true, elementsOnly: true,
      report: { ...report, excludedRelations: [], overview: { ...report.overview,
        dimensions: report.overview.dimensions.map(row => ({ ...row, excluded: 0 })) } },
    }))
    assert.ok(elementsOnly.includes('学生作答'))
    assert.ok(elementsOnly.includes('0 / 1'))
    assert.ok(elementsOnly.includes('本报告仅要素可比，有效权重为 100%'))
    assert.doesNotMatch(elementsOnly, /关系差异|没有可比关系/)
    assert.match(renderToStaticMarkup(createElement(TeachingReportPanel, { report, elementsOnly: true })), /上游未对齐/)

    const withExplanation = renderToStaticMarkup(createElement(TeachingReportPanel, {
      report,
      explanations: [{ element: row, relation: null, criterionRange: value.range, criterionText: '事实',
        guideLocator: '第一节', guideQuote: '指南原文 <保留>', knowledgePointId: 'k1',
        suggestion: '复核事实认定', disputed: false }],
      knowledgePointHref: id => '#/learning/' + id,
    }))
    assert.ok(withExplanation.includes('<mark>事实</mark>'))
    assert.ok(withExplanation.includes('指南原文 &lt;保留&gt;'))
    assert.ok(withExplanation.includes('href="#/learning/k1"'))
  } finally {
    await server.close()
  }
})

test('班级学情展示真实分母，把无可比数据与零区分开', async () => {
  const server = await createServer({ server: { middlewareMode: true, hmr: false } })
  try {
    const { TeachingLearningPanel } = await server.ssrLoadModule('/src/features/proposition/TeachingResults.tsx')
    const summary = {
      cohort: { questionId: 'q1', standardSetId: 'set1', sRev: 's1', algorithmVersion: 'consistency-v1.2',
        weights: { element: 0.6, relation: 0.4 } },
      attemptPolicy: 'MULTI_LATEST',
      assigned: 4, submitted: 2, reported: 1, comparable: 0,
      submittedWithoutReport: 1, reportedWithoutComparableResult: 1,
      submissionRate: 0.5, averageConsistency: null, smallSample: true,
      elementDifferences: [], relationDifferences: [],
    }
    const markup = renderToStaticMarkup(createElement(TeachingLearningPanel, { summary }))
    assert.ok(markup.includes('提交人数及提交率</dt><dd>2 · 50.00%'))
    assert.ok(markup.includes('已取得报告 / 纳入当前一致率</dt><dd>1 / 0</dd>'))
    assert.ok(markup.includes('平均一致率</dt><dd>无可比数据'))
    assert.ok(markup.includes('题目 q1 · 多次取最后一次'))
    assert.ok(markup.includes('样本过小'))
    assert.doesNotMatch(markup, /待比对人数/)

    const pending = renderToStaticMarkup(createElement(TeachingLearningPanel, {
      summary: { ...summary, attemptPolicy: 'MULTI_BEST', pendingComparison: 1 },
    }))
    assert.match(pending, /已提交但无报告 \/ 有报告但未纳入<\/dt><dd>1 \/ 1/)
    assert.match(pending, /待比对人数<\/dt><dd>1/)
  } finally {
    await server.close()
  }
})
