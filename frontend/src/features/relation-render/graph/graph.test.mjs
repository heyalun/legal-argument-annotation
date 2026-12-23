// 从 frontend 目录运行：node --test src/features/relation-render/graph/graph.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'

const sampleUrl = new URL('./__fixtures__/formal-graph.sample.json', import.meta.url)

function installWindow(hash = '#/platform/works/w_t_1_doc_001/graph', actor = '') {
  const previous = globalThis.window
  globalThis.window = {
    location: { hash, pathname: '/', search: '' },
    localStorage: {
      getItem: (key) => (key === 'la.actorId' ? actor : null),
      setItem: () => {},
      removeItem: () => {},
    },
    addEventListener: () => {},
    removeEventListener: () => {},
  }
  return previous
}

function restoreWindow(previous) {
  if (previous === undefined) delete globalThis.window
  else globalThis.window = previous
}

async function loadModules() {
  const server = await createServer({
    server: { middlewareMode: true },
    optimizeDeps: { noDiscovery: true },
  })
  try {
    const model = await server.ssrLoadModule(
      '/src/features/relation-render/graph/graphModel.ts',
    )
    const page = await server.ssrLoadModule(
      '/src/features/relation-render/graph/WorkGraphPage.tsx',
    )
    const router = await server.ssrLoadModule('/src/router.tsx')
    return { server, model, page, router }
  } catch (error) {
    await server.close()
    throw error
  }
}

function foldedVariant(input, layout) {
  const hiddenIds = layout.nodes
    .filter((node) => node.layer >= 3)
    .flatMap((node) => node.originNodeIds)
  const hiddenSet = new Set(hiddenIds)
  return {
    renderInput: input,
    layout: {
      ...layout,
      nodes: layout.nodes.map((node) => ({
        ...node,
        visible: !node.originNodeIds.some((id) => hiddenSet.has(id)),
      })),
      fold: {
        folded: true,
        hiddenNodeIds: hiddenIds,
        hints: [{ anchorNodeId: layout.rootId, hiddenNodeIds: hiddenIds, label: '展开全部' }],
      },
    },
  }
}

test('PORT-40 真实去敏正式响应：模型解析、顶点/边/折叠/路径语义与缺失字段口径', async () => {
  const { server, model } = await loadModules()
  try {
    const raw = JSON.parse(await readFile(sampleUrl, 'utf8'))
    const graph = model.readGraphResponse(raw, 'w_t_1_doc_001')
    assert.equal(graph.renderInput.schemaVersion, '1.0')
    assert.equal(graph.renderInput.view, 'FULL')
    assert.equal(graph.renderInput.meta.gRev, 'G-01')
    assert.equal(graph.renderInput.meta.pRev, 'pRev-PORT40-01')
    assert.equal(graph.renderInput.meta.rRev, 'R-01')
    assert.equal(graph.renderInput.meta.exportReady, true)
    assert.equal(graph.renderInput.meta.preview, false)
    assert.equal(graph.layout.algorithmVersion, '2.0')
    assert.equal(graph.layout.fold.folded, false)

    const input = graph.renderInput
    const layout = graph.layout
    const drawing = model.buildDrawing(input, layout, { respectFold: true })
    const byId = new Map(drawing.nodes.map((node) => [node.id, node]))

    // 命题框只放序号（pN），类型不进入命题框文字；类型/详情只在侧栏模型出现
    for (const node of drawing.nodes.filter((item) => item.kind === 'PROPOSITION')) {
      assert.match(node.label, /^p\d+$/, node.id)
      assert.deepEqual(Object.keys(model.TYPE_NAMES).filter((code) => node.label.includes(code)), [])
    }
    // 非命题浅灰虚线、不参与任何连线
    for (const id of ['p8', 'p9']) {
      const node = byId.get(id)
      assert.equal(node.kind, 'NON_PROPOSITION')
      assert.equal(node.style.category, 'NON_PROPOSITION')
      assert.equal(node.style.dashed, true)
      assert.equal(node.width, drawing.width - 48, '非命题浅灰行横向铺满内容宽度')
      assert.equal(drawing.routes.some((route) => route.edge.from === id || route.edge.to === id), false)
    }
    assert.equal(drawing.routes.some((route) => route.edge.relationNodeId === 'p8'), false)
    assert.equal(model.nodeDetail(input, layout, 'p8').typeText, 'IS · 争议焦点')

    // 嵌套合取/匹配共用一个 ⊕ 节点；支持箭头指向 p4；反对从侧面接入支持节点
    assert.deepEqual(byId.get('R-01').originNodeIds, ['R-01', 'R-02'])
    assert.equal(byId.get('R-01').style.category, 'MATCH')
    assert.equal(byId.get('R-01').style.shape, 'CIRCLE')
    assert.equal(byId.has('R-02'), false, '合并后的 M 不另建可视节点')
    const routes = new Map(drawing.routes.map((route) => [route.edge.id, route]))
    assert.equal(routes.get('e_1').head.length, 0)
    assert.equal(routes.get('e_2').head.length, 0)
    assert.deepEqual(routes.get('e_3').head[0], [124, 368], 'M 箭头自 ⊕ 指向 p3 下边界')
    assert.deepEqual(routes.get('e_5').head[0], [124, 192], 'S 箭头经 ● 指向 p4 下边界')
    const objectionRoutes = drawing.routes.filter((route) => route.edge.id === 'e_7')
    assert.equal(objectionRoutes.length, 2, '反对拆为 p5→○ 与 ○→● 两段绘制')
    const objectionLine = objectionRoutes[0]
    const objection = objectionRoutes[1]
    assert.equal(objection.edge.relationNodeId, 'R-04')
    assert.equal(objection.edge.to, 'R-03', '反对箭头指向支持关系节点而非 p3/p4')
    assert.deepEqual(objectionLine.points, [[380, 260], [324, 260]], '反对侧接自 p5 左边界出线至 ○')
    assert.equal(objectionLine.head.length, 0)
    assert.deepEqual(objection.points[0], [284, 260], '○ 左边界出线')
    assert.deepEqual(objection.head[0], [144, 260], '反对箭头停在支持节点 R-03 右边界')
    const support = byId.get('R-03')
    assert.equal(Math.abs(objection.head[0][0] - (support.x + support.width)), 0)
    const supportRoutes = drawing.routes.filter((route) => route.edge.id === 'e_5')
    assert.equal(supportRoutes.length, 2, '支持拆为 p3→● 与 ●→p4 两段绘制')

    // 同一关系合框：p6/p7 仅被 I 引用，合并为 p6/p7 框，不另画两个命题框与跨图连线
    assert.deepEqual([...drawing.absorbedMemberIds].sort(), ['p6', 'p7'])
    assert.equal(byId.has('p6'), false)
    assert.equal(byId.has('p7'), false)
    assert.equal(byId.get('R-05').label, 'p6/p7')
    assert.equal(byId.get('R-05').style.shape, 'IDENTITY_BOX')
    assert.equal(routes.get('e_9').points.length, 0)
    assert.equal(routes.get('e_10').points.length, 0)
    assert.equal(routes.get('e_9').head.length, 0)
    assert.equal(drawing.routes.filter((route) => route.head.length === 3).length, 3, 'S/M/A 三条有向箭头')

    // 关系表达式图例与颜色语义
    assert.deepEqual(
      drawing.legend.map((group) => `[${group.index}] ${group.name}`),
      ['[1] 组合与匹配', '[2] 支持', '[3] 反对', '[4] 同一'],
    )
    assert.deepEqual(
      drawing.legend[0].expressions.map((item) => item.text),
      ['J(p1,p2)', 'M(J(p1,p2),p3)'],
    )
    assert.equal(drawing.legend[1].expressions[0].text, 'S(M(J(p1,p2),p3),p4)')
    assert.equal(drawing.legend[2].expressions[0].text, 'A(p5,S(M(J(p1,p2),p3),p4))')
    assert.equal(drawing.legend[3].expressions[0].text, 'I(p6,p7)')
    assert.ok(drawing.captions.some((caption) => caption.text === '关系表达式'))
    assert.equal(model.CATEGORY_COLORS.SUPPORT, '#176749')
    assert.equal(model.CATEGORY_COLORS.OBJECTION, '#b33435')
    assert.equal(model.CATEGORY_COLORS.MATCH, '#175faf')
    assert.equal(model.CATEGORY_COLORS.IDENTITY, '#915309')

    // 节点详情：合并、操作数、类型名、缺失字段明确列出且不编造
    const merged = model.nodeDetail(input, layout, 'R-01')
    assert.equal(merged.merged, true)
    assert.match(merged.typeText, /J · 组合/)
    assert.match(merged.typeText, /M · 匹配/)
    assert.deepEqual(
      merged.operands.map((operand) => operand.from).sort(),
      ['R-01', 'p1', 'p2', 'p3'].sort(),
    )
    const proposition = model.nodeDetail(input, layout, 'p1')
    assert.equal(proposition.typeText, 'SF · 个别事实判断')
    assert.ok(proposition.missingFields.some((field) => field.includes('原文引文')))
    assert.ok(proposition.missingFields.some((field) => field.includes('裁定记录')))
    assert.equal(model.nodeDetail(input, layout, 'not-exist'), null)

    // 节点定位与稳定 ID → 视觉节点映射
    assert.equal(model.findVisualNodeId(input, layout, 'p6'), 'R-05')
    assert.equal(model.findVisualNodeId(input, layout, 'R-02'), 'R-01')
    assert.equal(model.findVisualNodeId(input, layout, 'ghost'), null)
    const options = model.locatorOptions(input, layout)
    assert.equal(options.some((option) => option.id === 'p6'), false, '已合并成员不重复列入定位')
    assert.equal(options.some((option) => option.id === 'R-02'), false)
    assert.ok(options.find((option) => option.id === 'R-01').label.includes('M(J(p1,p2),p3)'))
    assert.equal(options.find((option) => option.id === 'p1').detail, 'SF · 个别事实判断')
  } finally {
    await server.close()
  }
})

test('PORT-40 折叠（>60 节点）、本地折叠子结构与还原模型', async () => {
  const { server, model } = await loadModules()
  try {
    const raw = JSON.parse(await readFile(sampleUrl, 'utf8'))
    const graph = model.readGraphResponse(raw, 'w_t_1_doc_001')
    const folded = foldedVariant(graph.renderInput, graph.layout)
    const hiddenInput = model.readGraphResponse(folded, 'w_t_1_doc_001')

    const collapsed = model.buildDrawing(hiddenInput.renderInput, hiddenInput.layout, {
      respectFold: true,
    })
    const collapsedIds = collapsed.nodes.map((node) => node.id).sort()
    assert.deepEqual(collapsedIds, ['R-05', 'p3', 'p4', 'p8', 'p9'])
    assert.ok(collapsed.foldHidden.has('p5'))
    assert.ok(collapsed.foldHidden.has('R-03'), '隐藏操作数所属关系需传播隐藏')
    assert.ok(collapsed.foldHidden.has('R-04'))
    assert.equal(collapsed.routes.filter((route) => route.points.length > 0).length, 0)
    assert.equal(collapsed.foldHints.length, 1)
    assert.equal(collapsed.foldHints[0].anchorNodeId, 'p4')
    assert.match(collapsed.foldHints[0].text, /展开全部（5 节点）/, '合并节点的两个回查 ID 均计入折叠集合')
    const hint = collapsed.foldHints[0]
    assert.ok(hint.x >= 0 && hint.x + hint.width <= collapsed.width)
    assert.ok(hint.y + hint.height <= collapsed.height)
    const overlaps = (a, b) =>
      a.x < b.x + b.width && a.x + a.width > b.x && a.y < b.y + b.height && a.y + a.height > b.y
    for (const node of collapsed.nodes) {
      assert.equal(overlaps(hint, node), false, `折叠气泡不得遮挡节点 ${node.id}`)
    }
    for (const caption of collapsed.captions) {
      const rect = {
        x: caption.x - 2,
        y: caption.y - 14,
        width: model.estimateTextWidth(caption.text) + 4,
        height: 18,
      }
      assert.equal(overlaps(hint, rect), false, `折叠气泡不得遮挡图例 ${caption.text}`)
    }

    const expanded = model.buildDrawing(hiddenInput.renderInput, hiddenInput.layout, {
      respectFold: false,
    })
    assert.equal(expanded.nodes.length, 11)
    assert.equal(expanded.routes.filter((route) => route.head.length === 3).length, 3)
    assert.equal(expanded.foldHints.length, 0)
    const foldedOptions = model.locatorOptions(hiddenInput.renderInput, hiddenInput.layout)
    assert.equal(foldedOptions.find((option) => option.id === 'p5').hidden, true)
    assert.equal(foldedOptions.find((option) => option.id === 'p4').hidden, false)

    // 本地折叠嵌套子结构：S 节点 R-03 的独占子结构（6 节点）只影响视图
    assert.equal(model.collapseableNodeCount(graph.renderInput, graph.layout, 'R-03'), 6)
    assert.equal(model.collapseableNodeCount(graph.renderInput, graph.layout, 'R-01'), 3)
    const localCollapsed = model.buildDrawing(graph.renderInput, graph.layout, {
      collapsedRoots: new Set(['R-03']),
    })
    const remaining = localCollapsed.nodes.map((node) => node.id).sort()
    assert.deepEqual(remaining, ['R-04', 'R-05', 'p5', 'p8', 'p9', 'R-03'].sort())
    assert.ok(localCollapsed.collapseHidden.has('p4'))
    assert.ok(localCollapsed.collapseHidden.has('R-01'))
    assert.equal(localCollapsed.collapseBadges.length, 1)
    assert.equal(localCollapsed.collapseBadges[0].hiddenCount, 6)
    assert.equal(
      localCollapsed.routes.some((route) => route.edge.id === 'e_5'),
      false,
      '折叠隐藏节点的所属边不绘制',
    )
    // 另一条引用共享操作数时不得隐藏共享节点（避免外部关系断线）
    const sharedInput = {
      ...graph.renderInput,
      edges: [
        ...graph.renderInput.edges,
        { id: 'e_extra', from: 'p1', to: 'R-05', role: 'MEMBER', ordinal: 3 },
      ],
    }
    assert.equal(model.collapseableNodeCount(sharedInput, graph.layout, 'R-01'), 2)
    const sharedDrawing = model.buildDrawing(sharedInput, graph.layout, {
      collapsedRoots: new Set(['R-01']),
    })
    assert.equal(sharedDrawing.collapseHidden.has('p1'), false)
    assert.ok(sharedDrawing.nodes.some((node) => node.id === 'p1'))
  } finally {
    await server.close()
  }
})

test('PORT-40 响应字段校验与视图变换（缩放/平移/适应窗口/定位居中）', async () => {
  const { server, model } = await loadModules()
  try {
    const raw = JSON.parse(await readFile(sampleUrl, 'utf8'))
    assert.throws(
      () => model.readGraphResponse({}, 'w'),
      (error) =>
        error instanceof model.GraphResponseError &&
        error.missing.includes('renderInput') &&
        error.missing.includes('layout'),
    )
    const noMeta = structuredClone(raw)
    delete noMeta.renderInput.meta
    assert.throws(
      () => model.readGraphResponse(noMeta, 'w_t_1_doc_001'),
      (error) => error.missing.includes('renderInput.meta'),
    )
    const noNodes = structuredClone(raw)
    delete noNodes.layout.nodes
    assert.throws(
      () => model.readGraphResponse(noNodes, 'w_t_1_doc_001'),
      (error) => error.missing.includes('layout.nodes'),
    )
    const noFoldHidden = structuredClone(raw)
    delete noFoldHidden.layout.fold.hiddenNodeIds
    assert.throws(
      () => model.readGraphResponse(noFoldHidden, 'w_t_1_doc_001'),
      (error) => error.missing.includes('layout.fold.hiddenNodeIds'),
    )
    assert.throws(
      () => model.readGraphResponse(raw, 'w_other'),
      (error) =>
        error instanceof model.GraphResponseError && error.message.includes('workId'),
    )
    const compareView = structuredClone(raw)
    compareView.renderInput.view = 'COMPARISON'
    assert.throws(
      () => model.readGraphResponse(compareView, 'w_t_1_doc_001'),
      (error) => error.message.includes('FULL'),
    )
    assert.equal(model.graphQueryPath('w/a b'), 'annotation/works/w%2Fa%20b/graph?rev=formal')

    const fit = model.fitTransform(1000, 600, 500, 300)
    assert.ok(Math.abs(fit.scale - 1.25) < 1e-9)
    assert.ok(Math.abs(fit.tx - (1000 - 500 * 1.25) / 2) < 1e-9)
    assert.ok(Math.abs(fit.ty - (600 - 300 * 1.25) / 2) < 1e-9)

    const narrow = model.fitTransform(390, 320, 800, 600)
    assert.ok(narrow.scale >= model.MIN_SCALE && narrow.scale <= model.MAX_SCALE)
    assert.ok(narrow.tx >= 0 && narrow.ty >= 0)
    assert.ok(narrow.tx + 800 * narrow.scale <= 390 + 1e-6)
    assert.ok(narrow.ty + 600 * narrow.scale <= 320 + 1e-6)

    const deep = model.fitTransform(1000, 600, 900, 5368)
    assert.ok(deep.scale >= model.MIN_SCALE && deep.scale < 0.25, '超长链允许缩小到可整体适应窗口')
    assert.ok(deep.tx >= 0 && deep.tx + 900 * deep.scale <= 1000 + 1e-6)
    assert.ok(deep.ty >= 0 && deep.ty + 5368 * deep.scale <= 600 + 1e-6)

    const empty = model.fitTransform(800, 400, 0, 0)
    assert.equal(empty.scale, 1)

    const before = { scale: 1, tx: 20, ty: 10 }
    const screenX = 300
    const screenY = 220
    const world = model.screenToWorld(before, screenX, screenY)
    const zoomed = model.zoomAt(before, 1.5, screenX, screenY)
    assert.ok(Math.abs(zoomed.scale - 1.5) < 1e-9)
    const afterWorld = model.screenToWorld(zoomed, screenX, screenY)
    assert.ok(Math.abs(afterWorld.x - world.x) < 1e-9)
    assert.ok(Math.abs(afterWorld.y - world.y) < 1e-9)
    assert.equal(model.zoomAt({ scale: model.MAX_SCALE, tx: 0, ty: 0 }, 2, 0, 0).scale, model.MAX_SCALE)
    assert.equal(model.zoomAt({ scale: model.MIN_SCALE, tx: 0, ty: 0 }, 0.5, 0, 0).scale, model.MIN_SCALE)

    const centered = model.centerOnPoint({ scale: 1, tx: 0, ty: 0 }, 400, 300, 800, 600)
    assert.deepEqual(model.screenToWorld(centered, 400, 300), { x: 400, y: 300 })

    // 视图状态按用户/工作项/结构版本本地保存（SR-F8-03、SR-F8-05；不写业务数据）
    const store = new Map()
    const storage = {
      getItem: (key) => store.get(key) ?? null,
      setItem: (key, value) => {
        store.set(key, value)
      },
      removeItem: (key) => {
        store.delete(key)
      },
    }
    const storedGraph = model.readGraphResponse(raw, 'w_t_1_doc_001')
    const version = model.workGraphViewVersion(storedGraph)
    const savedView = {
      version,
      transform: { scale: 1.5, tx: 10, ty: 20 },
      foldExpanded: true,
      collapsedRoots: ['R-03'],
      nodeOffsets: { p4: { dx: 12, dy: -8 } },
    }
    model.writeStoredWorkGraphView(storage, 'u1', 'w_t_1_doc_001', savedView)
    assert.deepEqual(model.readStoredWorkGraphView(storage, 'u1', 'w_t_1_doc_001', version), savedView)
    assert.equal(model.readStoredWorkGraphView(storage, 'u2', 'w_t_1_doc_001', version), null, '按用户隔离')
    assert.equal(model.readStoredWorkGraphView(storage, 'u1', 'w_other', version), null, '按工作项隔离')
    assert.equal(model.readStoredWorkGraphView(storage, 'u1', 'w_t_1_doc_001', 'other-version'), null, '结构版本变化即失效')
    storage.setItem(
      model.workGraphStorageKey('u1', 'w_t_1_doc_001'),
      JSON.stringify({ ...savedView, transform: { scale: 999, tx: 0, ty: 0 } }),
    )
    assert.equal(model.readStoredWorkGraphView(storage, 'u1', 'w_t_1_doc_001', version), null, '非法变换拒绝恢复')
    storage.setItem(model.workGraphStorageKey('u1', 'w_t_1_doc_001'), '{broken')
    assert.equal(model.readStoredWorkGraphView(storage, 'u1', 'w_t_1_doc_001', version), null, '损坏 JSON 不抛错')
    model.clearStoredWorkGraphView(storage, 'u1', 'w_t_1_doc_001')
    assert.equal(model.readStoredWorkGraphView(storage, 'u1', 'w_t_1_doc_001', version), null)
  } finally {
    await server.close()
  }
})

test('PORT-40 页面命名导出、未设置主体态与只读零写入约束', async () => {
  const previous = installWindow('#/platform/works/w_t_1_doc_001/graph', '')
  const { server, page, router } = await loadModules()
  try {
    assert.equal(typeof page.WorkGraphPage, 'function')
    const html = renderToStaticMarkup(
      createElement(
        router.RouterProvider,
        null,
        createElement(page.WorkGraphPage, { workId: 'w_t_1_doc_001' }),
      ),
    )
    assert.ok(html.includes('data-graph-page="work"'))
    assert.ok(html.includes('data-work-id="w_t_1_doc_001"'))
    assert.ok(html.includes('data-graph-state="no-actor"'))
    assert.ok(html.includes('正式论证图示'))
    assert.ok(html.includes('请先选择登录主体'))
    assert.equal(html.includes('data-graph-svg="true"'), false)

    const source = await readFile(
      new URL('./WorkGraphPage.tsx', import.meta.url),
      'utf8',
    )
    assert.ok(source.includes('export function WorkGraphPage({ workId }'))
    assert.ok(source.includes('图示为只读视图，修改请进入裁定流程'))
    assert.doesNotMatch(source, /method\s*:\s*['"](POST|PUT|PATCH|DELETE)['"]/)
    assert.doesNotMatch(source, /\bfetch\s*\(/)
    assert.doesNotMatch(source, /sessionStorage/)
    assert.ok(source.includes('readStoredWorkGraphView'))
    assert.ok(source.includes('writeStoredWorkGraphView'))
    assert.doesNotMatch(source, /localStorage\.(setItem|removeItem)/, '本地视图保存只经 graphModel 视图键助手')
    const modelSource = await readFile(
      new URL('./graphModel.ts', import.meta.url),
      'utf8',
    )
    assert.ok(modelSource.includes('annotation/works/${encodeURIComponent(workId)}/graph?rev=formal'))
    assert.ok(modelSource.includes('relation-render/graph/WorkGraphPage.tsx') || modelSource.includes('PORT-40'))
    assert.doesNotMatch(modelSource, /method\s*:\s*['"](POST|PUT|PATCH|DELETE)['"]/)
    assert.doesNotMatch(modelSource, /\bfetch\s*\(/)
  } finally {
    await server.close()
    restoreWindow(previous)
  }
})
