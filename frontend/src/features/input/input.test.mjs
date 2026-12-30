// 从 frontend 目录运行：node --test src/features/input/input.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createServer } from 'vite'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'

test('输入域纯前端逻辑与唯一 15 码字典、初切、编辑预警及一致性门禁完全对齐契约', async () => {
  const dict = JSON.parse(readFileSync('../contracts/input/label-dictionary.json', 'utf8'))
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const logic = await server.ssrLoadModule('/src/features/input/inputLogic.ts')

    const range = (start, end, auto = { start16: 63, end16: 326 }) =>
      logic.resolveReasoningRange('文'.repeat(360), auto, start, end).range
    assert.deepEqual(range('', ''), { start16: 63, end16: 326 })
    assert.deepEqual(range('100', ''), { start16: 100, end16: 326 })
    assert.deepEqual(range('', '300'), { start16: 63, end16: 300 })
    assert.deepEqual(range('100', '326'), { start16: 100, end16: 326 })
    assert.equal(range('100', '', null), null)
    for (const bad of ['-1', '3.2', '1e2', '330', 'abc']) assert.equal(range(bad, ''), null)
    assert.equal(logic.resolveReasoningRange('甲😀乙', undefined, '2', '4').range, null)

    // 1. 标签字典闭集（15 码，无 GM-C / Non）
    assert.deepEqual(
      [...logic.VALID_LABEL_CODES].sort(),
      dict.labels.map((l) => l.code).sort(),
    )
    assert.equal(logic.VALID_LABEL_CODES.length, 15)
    assert.equal(logic.VALID_LABEL_CODES.includes('GM-C'), false)
    assert.equal(logic.VALID_LABEL_CODES.includes('Non'), false)

    // 2. 指南解析：正常、GM-C 阻断、编码冲突不阻断
    const okGuide = logic.analyzeGuideInput({
      extractionMode: 'PARSED',
      coverText: '标注指南 v1.2',
      bodyText: logic.DEMO_GUIDE_SAMPLE,
    })
    assert.equal(okGuide.bindingBlocked, false)
    assert.equal(okGuide.gRev, 'gRev-v1.2')
    assert.equal(okGuide.extractedCodes.length, 15)

    const gmcGuide = logic.analyzeGuideInput({
      extractionMode: 'PARSED',
      coverText: '标注指南 v1.2',
      bodyText: logic.DEMO_GUIDE_SAMPLE.replace('SM-C 合同及合同解释', 'GM-C 合同及合同解释'),
    })
    assert.equal(gmcGuide.bindingBlocked, true)
    assert.ok(gmcGuide.reportItems.some((i) => i.category === 'SEMANTIC_CONFLICT' && i.code === 'GM-C'))

    const conflictGuide = logic.analyzeGuideInput({
      extractionMode: 'PARSED',
      coverText: '标注指南 v1.2',
      bodyText: logic.DEMO_GUIDE_SAMPLE.replace(
        'SM-C 合同及合同解释',
        '合同及合同解释（归入一般规范判断 GM 类）',
      ),
    })
    assert.equal(conflictGuide.bindingBlocked, false)
    assert.equal(conflictGuide.hasCodeConflict, true)
    assert.equal(conflictGuide.autoRewriteGuide, false)

    // 3. 三类文书自动定位与 caseNo 校验
    const loc1 = logic.locateDocumentReasoning('ORDINARY_JUDGMENT', logic.DEMO_ORDINARY_JUDGMENT)
    assert.equal(loc1.status, 'LOCATED')
    assert.equal(loc1.candidates.length, 1)
    assert.equal(
      logic.extractCaseNo('ORDINARY_JUDGMENT', logic.DEMO_ORDINARY_JUDGMENT),
      '(2026)苏0106民初9001号',
    )

    const loc2 = logic.locateDocumentReasoning('REFERENCE_CASE', logic.DEMO_REFERENCE_CASE)
    assert.equal(loc2.status, 'LOCATED')
    assert.equal(
      logic.extractCaseNo('REFERENCE_CASE', logic.DEMO_REFERENCE_CASE),
      '2026-07-2-109-001',
    )

    assert.ok(
      logic.validateDocumentMetadata({ documentType: 'ORDINARY_JUDGMENT', caseNo: '' }).length >= 4,
    )

    // 4. 初切（双引号不切 + 分号切）与编辑拆分/合并/TOO_SHORT 预警
    const r2 = logic.DEMO_REFERENCE_CASE.slice(loc2.candidates[0].start16, loc2.candidates[0].end16)
    const initUnits2 = logic.initialCut(r2)
    assert.equal(initUnits2.length, 6)
    assert.ok(initUnits2[1].text.includes('“租赁期限不得超过二十年。超过二十年的，超过部分无效。”'))
    assert.ok(initUnits2[2].text.endsWith('；'))

    const splitUnits = logic.splitCutUnit(initUnits2, r2, 1, initUnits2[0].start16 + 4)
    assert.equal(splitUnits.length, 7)
    const warnings = logic.inspectCutWarnings(splitUnits)
    assert.ok(warnings.some((w) => w.ordinal === 1 && w.code === 'TOO_SHORT' && w.requiresReason))

    const withReason = logic.attachCutReason(splitUnits, 1, '保留短句测试')
    assert.ok(
      logic
        .inspectCutWarnings(withReason)
        .some((w) => w.ordinal === 1 && w.code === 'TOO_SHORT' && !w.requiresReason),
    )

    const mergedBack = logic.mergeCutUnits(splitUnits, r2, 1, 2, '合并还原')
    assert.equal(mergedBack.length, 6)

    // 5. 一致性计算：PASS / FAIL_ALIGNING / m=0 / 单份例外 / P-06 门槛
    const passRep = logic.evaluateCutPair('r1', [10, 20, 30], [10, 21, 30], 2, 0.1)
    assert.equal(passRep.outcome, 'PASS')
    assert.equal(passRep.recommendedRoute, 'PASS_DIFF_RATE')
    assert.equal(passRep.diffRate, 0)

    const failRep1 = logic.evaluateCutPair('r-fail-1', [10, 20, 30], [10], 2, 0.1)
    const failRep2 = logic.evaluateCutPair('r-fail-2', [10, 20, 30], [10], 2, 0.1)
    assert.equal(failRep1.outcome, 'FAIL_ALIGNING')
    assert.equal(logic.canEscalateProportionDispute([failRep1, failRep1], true), false)
    assert.equal(logic.canEscalateProportionDispute([failRep1, failRep2], false), false)
    assert.equal(logic.canEscalateProportionDispute([failRep1, failRep2], true), true)

    const m0Rep = logic.evaluateCutPair('r-m0', [], [], 2, 0.1)
    assert.equal(m0Rep.medianBoundaryCount, 0)
    assert.equal(m0Rep.diffRate, null)
    assert.equal(m0Rep.note, logic.ZERO_DENOMINATOR_NOTE)
    assert.equal(logic.canEscalateProportionDispute([failRep1, m0Rep], true), false)

    const singleRep = logic.evaluateSingleCut('r-single', [10, 20], 0.1)
    assert.equal(singleRep.outcome, 'PASS')
    assert.equal(singleRep.recommendedRoute, 'PASS_SINGLE_RESULT')

    // 6. WorkCutPage 访问与阶段守卫（NOT_VISIBLE / 加载失败 / 已过切割阶段）
    assert.deepEqual(
      logic.resolveWorkCutAccess({
        standalonePreview: false,
        actorId: 'u_teacher',
        loading: false,
        hasError: true,
        workLoaded: false,
      }),
      { visible: false, editable: false, readOnlyReason: null },
    )
    assert.deepEqual(
      logic.resolveWorkCutAccess({
        standalonePreview: false,
        actorId: '',
        loading: false,
        hasError: false,
        workLoaded: false,
      }),
      { visible: false, editable: false, readOnlyReason: null },
    )
    assert.deepEqual(
      logic.resolveWorkCutAccess({
        standalonePreview: false,
        actorId: 'u_prop_ann_01',
        loading: false,
        hasError: false,
        workLoaded: true,
        workState: 'PENDING_CUT',
      }),
      { visible: true, editable: true, readOnlyReason: null },
    )
    const closedStage = logic.resolveWorkCutAccess({
      standalonePreview: false,
      actorId: 'u_prop_ann_01',
      loading: false,
      hasError: false,
      workLoaded: true,
      workState: 'FINALIZED',
    })
    assert.equal(closedStage.visible, true)
    assert.equal(closedStage.editable, false)
    assert.ok(closedStage.readOnlyReason.includes('FINALIZED'))
  } finally {
    await server.close()
  }
})

test('InputPrepPage 与 WorkCutPage SSR 渲染结构完整且无运行时错误', async () => {
  const prevWindow = globalThis.window
  globalThis.window = {
    location: { hash: '#/platform/input' },
    localStorage: {
      getItem: () => '',
      setItem: () => {},
      removeItem: () => {},
    },
    addEventListener: () => {},
    removeEventListener: () => {},
  }
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { RouterProvider } = await server.ssrLoadModule('/src/router.tsx')
    const { InputPrepPage } = await server.ssrLoadModule('/src/features/input/InputPrepPage.tsx')
    const { WorkCutPage } = await server.ssrLoadModule('/src/features/input/WorkCutPage.tsx')

    const prepHtml = renderToStaticMarkup(
      createElement(RouterProvider, null, createElement(InputPrepPage)),
    )
    assert.ok(prepHtml.includes('data-input-page="prep"'))
    assert.ok(prepHtml.includes('输入准备 · 指南与文书导入'))
    assert.ok(prepHtml.includes('提交指南导入'))
    assert.ok(prepHtml.includes('gRev-v1.2'))

    // 未鉴权/未加载成功工作项时不得渲染编辑区与可点击提交/重置按钮（PR #58 走查修复）
    const lockedCutHtml = renderToStaticMarkup(
      createElement(RouterProvider, null, createElement(WorkCutPage, { workId: 'w_demo_01' })),
    )
    assert.ok(lockedCutHtml.includes('data-input-page="work-cut"'))
    assert.ok(lockedCutHtml.includes('data-work-id="w_demo_01"'))
    assert.equal(lockedCutHtml.includes('data-panel="cut-editor"'), false)
    assert.equal(lockedCutHtml.includes('重置为初切 U 单元'), false)
    assert.equal(lockedCutHtml.includes('提交个人切割版'), false)

    // 独立预览模式仍可完整渲染编辑与一致性面板
    const cutHtml = renderToStaticMarkup(
      createElement(
        RouterProvider,
        null,
        createElement(WorkCutPage, { workId: 'w_demo_01', standalonePreview: true }),
      ),
    )
    assert.ok(cutHtml.includes('data-input-page="work-cut"'))
    assert.ok(cutHtml.includes('data-work-id="w_demo_01"'))
    assert.ok(cutHtml.includes('data-panel="cut-editor"'))
    assert.ok(cutHtml.includes('切分对齐'))
    assert.ok(cutHtml.includes('差异率阈值'))
    assert.ok(cutHtml.includes('3. 确认切割并进入命题标注'))
  } finally {
    await server.close()
    if (prevWindow === undefined) {
      delete globalThis.window
    } else {
      globalThis.window = prevWindow
    }
  }
})

test('WorkCutPage 切割写请求统一携带工作项 ETag 的 If-Match 与 Idempotency-Key', async () => {
  const prevWindow = globalThis.window
  const prevFetch = globalThis.fetch
  const captured = []
  globalThis.window = {
    location: { hash: '#/platform/works/w_demo_01/cut' },
    localStorage: {
      getItem: () => 'u_prop_ann_01',
      setItem: () => {},
      removeItem: () => {},
    },
    addEventListener: () => {},
    removeEventListener: () => {},
  }
  globalThis.fetch = async (url, init) => {
    captured.push({ url, init })
    return new Response(JSON.stringify({ ok: true }), {
      status: 200,
      headers: { 'content-type': 'application/json' },
    })
  }
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const { buildCutWriteRequestOptions } = await server.ssrLoadModule(
      '/src/features/input/WorkCutPage.tsx',
    )
    const { apiRequest } = await server.ssrLoadModule('/src/api/client.ts')

    const opts = buildCutWriteRequestOptions({ ordinal: 1, splitOffset16: 12 }, '"7"')
    assert.equal(opts.method, 'POST')
    assert.equal(opts.autoIdempotency, true)
    assert.equal(opts.ifMatch, '"7"')

    await apiRequest('annotation/works/w_demo_01/cuts/cRev-1/split', opts)
    await apiRequest(
      'annotation/works/w_demo_01/cuts/verify',
      buildCutWriteRequestOptions({ toleranceChars: 2, diffThreshold: 0.1 }, '"7"'),
    )
    await apiRequest(
      'annotation/works/w_demo_01/cuts/unified',
      buildCutWriteRequestOptions({ baseCutCRev: 'cRev-1', mode: 'NORMAL_PASS' }, '"8"'),
    )

    assert.equal(captured.length, 3)
    assert.equal(captured[0].init.headers['If-Match'], '"7"')
    assert.ok(captured[0].init.headers['Idempotency-Key'])
    assert.equal(captured[1].init.headers['If-Match'], '"7"')
    assert.equal(captured[2].init.headers['If-Match'], '"8"')
  } finally {
    await server.close()
    globalThis.fetch = prevFetch
    if (prevWindow === undefined) {
      delete globalThis.window
    } else {
      globalThis.window = prevWindow
    }
  }
})
