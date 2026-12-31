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

test('图示布线按可见障碍避让，拖动或远处的孤立节点不应触发全图绕行', async () => {
  const { server, model } = await loadModules()
  try {
    const { renderInput, layout } = model.readGraphResponse(
      JSON.parse(await readFile(sampleUrl, 'utf8')), 'w_t_1_doc_001',
    )
    const edge = layout.edges.find((e) => e.id === 'e_5')
    const original = (id) => layout.nodes.find((n) => n.id === id)
    const nodes = [original('p3'), original('R-03'), original('p4'), { ...original('p5'), x: 1800 }]
    const draw = (more = [], offsets = {}) => model.buildDrawing(
      renderInput, { ...layout, nodes: [...nodes, ...more], edges: [edge] },
      { nodeOffsets: { p3: { dx: 0, dy: 160 }, 'R-03': { dx: 2.5, dy: 60 }, ...offsets } },
    )

    const straight = draw()
    assert.deepEqual(straight.routes.map((r) => r.points), [
      [[126.5, 488], [126.5, 340]], [[126.5, 300], [126.5, 192]],
    ])
    assert.deepEqual(straight.routes[0].head, [])
    assert.deepEqual(straight.routes[1].head[0], [126.5, 192])
    const offset = draw([], { p4: { dx: 130, dy: 0 } }).routes[1]
    assert.equal(offset.points.length, 4)
    assert.ok(offset.points.every(([x]) => x >= 126.5 && x <= 254))

    const blocker = { ...original('p1'), x: 88, y: 226 }
    const detour = draw([blocker]).routes[1]
    assert.ok(detour.points.some(([x]) => x < 88 || x > 160))
    assert.ok(detour.points.every(([x]) => x > 0 && x < 220))
    assert.deepEqual(detour.head[0], [126.5, 192])
    for (const [i, [x, y]] of detour.points.entries()) {
      if (!i) continue
      const [u, v] = detour.points[i - 1]
      assert.ok((x === u) !== (y === v), '每段非零且正交')
      assert.ok(Math.max(x, u) < 88 || Math.min(x, u) > 160 ||
        Math.max(y, v) < 226 || Math.min(y, v) > 266, '连线不得穿过遮挡命题')
    }
    assert.deepEqual(draw([blocker], { p1: { dx: 300, dy: 0 } }).routes, straight.routes)

    // An obstacle ten pixels below the target leaves no room for a normal arrow.
    const tight = draw([{ ...blocker, y: 202 }]).routes[1]
    const [tipX, tipY] = tight.head[0]
    assert.equal(tipY, 172)
    assert.ok(tipX === 88 || tipX === 160)
    assert.ok(tight.points.every(([x]) => x < 220))

    // A lone source and relation initially sit below an unrelated leftmost node.
    const sparse = { ...layout, edges: [edge], nodes: [
      original('p3'), original('R-03'), { ...original('p4'), x: 856 }, { ...original('p5'), y: 152 },
    ] }
    const aligned = model.buildDrawing(renderInput, sparse)
    assert.ok(aligned.routes.every((r) => r.points.length === 2 && r.points.every(([x]) => x === 892)))
    const saved = { p3: { dx: 779, dy: 12 } }
    const moved = model.buildDrawing(renderInput, sparse, { nodeOffsets: saved })
    assert.equal(moved.nodeById.get('p3').x, 867, '手动位置覆盖默认对齐，不能叠加')
    assert.equal(moved.displayOffsets.p3.dx, 779)
    assert.equal(sparse.nodes[0].x, 88, '显示时不改写服务端布局')
  } finally {
    await server.close()
  }
})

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

const frozenUrl = new URL('./__fixtures__/frozen-propositions.sample.json', import.meta.url)
const contextUrl = new URL('./__fixtures__/reasoning-context.sample.json', import.meta.url)
const comparisonUrl = new URL('./__fixtures__/comparison.sample.json', import.meta.url)

async function loadFixtures() {
  const [formal, frozen, context, comparison] = await Promise.all([
    readFile(sampleUrl, 'utf8').then((raw) => JSON.parse(raw)),
    readFile(frozenUrl, 'utf8').then((raw) => JSON.parse(raw)),
    readFile(contextUrl, 'utf8').then((raw) => JSON.parse(raw)),
    readFile(comparisonUrl, 'utf8').then((raw) => JSON.parse(raw)),
  ])
  return { formal, frozen, context, comparison }
}

test('F8 命题轮视图：仅冻结命题与类型分布、无关系无正式版本、FULL 投影保持默认', async () => {
  const server = await createServer({ server: { middlewareMode: true }, optimizeDeps: { noDiscovery: true } })
  try {
    const model = await server.ssrLoadModule('/src/features/relation-render/graph/graphModel.ts')
    const { formal, frozen, context } = await loadFixtures()
    const full = model.readGraphResponse(formal, 'w_t_1_doc_001')
    assert.equal(full.renderInput.view, 'FULL')
    assert.equal(full.layout.exportReady, true)

    const expected = { workId: 'w_t_1_doc_001', pRev: 'pRev-PORT40-01', gRev: 'G-01', dRev: 'D-01' }
    assert.equal(model.frozenPropositionsQueryPath('w/a b', 'p/1'), 'annotation/works/w%2Fa%20b/frozen-propositions?rev=p%2F1')
    assert.equal(model.reasoningContextQueryPath('w/a b'), 'annotation/works/w%2Fa%20b/reasoning-context')
    const parsedFrozen = model.readFrozenPropositions(frozen, expected)
    assert.equal(parsedFrozen.status, 'ACTIVE')
    assert.equal(parsedFrozen.elements.length, 9)

    const round = model.buildPropositionRoundResponse(full, parsedFrozen)
    assert.equal(round.renderInput.view, 'PROPOSITION_ROUND')
    assert.equal(round.renderInput.schemaVersion, '1.0')
    assert.deepEqual(round.renderInput.nodes.map((n) => n.id), ['p1', 'p2', 'p3', 'p4', 'p5', 'p6', 'p7'])
    assert.deepEqual(round.renderInput.nodes.map((n) => n.label), ['p1', 'p2', 'p3', 'p4', 'p5', 'p6', 'p7'])
    assert.deepEqual(round.renderInput.nodes.map((n) => n.kind), Array(7).fill('PROPOSITION'))
    assert.equal(round.renderInput.nodes.some((n) => n.id === 'p8' || n.id === 'p9'), false, '六类非命题不进入命题轮视图')
    assert.deepEqual(round.renderInput.edges, [], '命题轮视图不得输出关系连线')
    assert.equal(round.renderInput.cycle, null)
    assert.equal(round.renderInput.meta.pRev, 'pRev-PORT40-01')
    assert.equal(round.renderInput.meta.rRev, null, '命题轮视图不带正式关系版本')
    assert.equal(round.renderInput.meta.finalId, null, '命题轮视图不带定稿快照标识')
    assert.equal(round.renderInput.meta.exportReady, false)
    assert.equal(round.renderInput.meta.preview, false)
    assert.equal(round.layout.exportReady, false)
    assert.equal(round.layout.edges.length, 0)
    assert.equal(round.layout.fold.folded, false)

    // 与后端 ArgumentGraphLayout.propositionRoundLayout 一致的确定性网格
    assert.equal(round.layout.nodes.length, 7)
    for (const [index, node] of round.layout.nodes.entries()) {
      assert.equal(node.x, 24 + index * (72 + 24))
      assert.equal(node.y, 24)
      assert.equal(node.width, 72)
      assert.equal(node.height, 40)
      assert.equal(node.layer, 0)
      assert.deepEqual(node.style, { category: 'PROPOSITION', shape: 'RECTANGLE', dashed: false, translucent: false })
    }
    assert.equal(round.layout.canvasWidth, 1280)
    assert.equal(round.layout.canvasHeight, 720)

    const distribution = model.propositionTypeDistribution(round.renderInput.nodes)
    assert.deepEqual(
      distribution.map((row) => [row.typeCode, row.name, row.count, Math.round(row.ratio * 1000) / 1000]),
      [['SF', '个别事实判断', 5, 0.714], ['GF', '一般事实判断', 1, 0.143], ['SM-C', '合同及合同解释', 1, 0.143]],
    )
    assert.equal(distribution.reduce((sum, row) => sum + row.count, 0), 7)
    assert.equal(distribution.some((row) => ['IS', 'AS'].includes(row.typeCode)), false)

    // 直接受影响下游：buildDrawing / 定位 / 节点详情复用 FULL 模型
    const drawing = model.buildDrawing(round.renderInput, round.layout, { respectFold: true })
    assert.deepEqual(drawing.nodes.map((node) => node.id), ['p1', 'p2', 'p3', 'p4', 'p5', 'p6', 'p7'])
    assert.equal(drawing.routes.length, 0)
    assert.equal(drawing.captions.length, 0)
    const locator = model.locatorOptions(round.renderInput, round.layout)
    assert.equal(locator.find((option) => option.id === 'p5').detail, 'SM-C · 合同及合同解释')
    const detail = model.nodeDetail(round.renderInput, round.layout, 'p5')
    assert.equal(detail.typeText, 'SM-C · 合同及合同解释')
    assert.equal(model.findVisualNodeId(round.renderInput, round.layout, 'p5'), 'p5')

    // 引文校验：REASONING_LOCAL UTF-16 半开区间 + SHA-256 小写十六进制
    const parsedContext = model.readReasoningContext(context, parsedFrozen)
    for (const field of ['docId', 'cRev']) {
      const mismatch = { ...context, [field]: 'different' }
      assert.throws(() => model.readReasoningContext(mismatch, parsedFrozen), /不一致/)
      await assert.rejects(model.verifyPropositionQuotes(parsedFrozen, mismatch), /不一致/)
    }
    const checks = await model.verifyPropositionQuotes(parsedFrozen, parsedContext)
    assert.equal(checks.length, 9)
    assert.ok(checks.every((check) => check.verified && check.quote && check.reason === null))
    assert.equal(checks.find((check) => check.elementId === 'p5').quote,
      '合同第五条约定，卖方逾期交付的，每逾期一日按合同总价款的千分之一支付违约金。')
    assert.deepEqual(
      { start16: checks[0].start16, end16: checks[0].end16 },
      { start16: frozen.elements[0].start16, end16: frozen.elements[0].end16 },
    )

    // 篡改原文或哈希：逐项校验失败时不返回引文内容（不补造、不显示未通过校验引文）
    const tampered = { ...parsedContext, reasoningText: parsedContext.reasoningText.replace('千分之一', '百分之一') }
    const tamperedChecks = await model.verifyPropositionQuotes(parsedFrozen, tampered)
    const failed = tamperedChecks.find((check) => check.elementId === 'p5')
    assert.equal(failed.verified, false)
    assert.equal(failed.quote, null)
    assert.match(failed.reason, /不一致/)
    const badHash = structuredClone(parsedFrozen)
    badHash.elements[0].quoteHash = 'sha256:bad'
    const badHashChecks = await model.verifyPropositionQuotes(badHash, parsedContext)
    assert.equal(badHashChecks[0].verified, false)
    assert.equal(badHashChecks[0].quote, null)
    assert.match(badHashChecks[0].reason, /quoteHash/)

    // 缺少授权数据 / 版本不一致 / 越权旧版本：安全拒绝或明确不可用
    assert.throws(() => model.readFrozenPropositions(frozen, { ...expected, pRev: 'pRev-OLD' }), /版本/)
    assert.throws(() => model.readFrozenPropositions({ ...frozen, status: 'ARCHIVED' }, expected), /ACTIVE/)
    assert.throws(() => model.readFrozenPropositions({ ...frozen, coordinateBasis: 'DOCUMENT' }, expected), /REASONING_LOCAL/)
    assert.throws(() => model.readFrozenPropositions({ ...frozen, elements: [{ ...frozen.elements[0], typeCode: 'GM-C' }] }, expected), /不合法/)
    assert.throws(() => model.readFrozenPropositions({ ...frozen, elements: [{ ...frozen.elements[0], displayNo: 1 }, { ...frozen.elements[0], displayNo: 2 }] }, expected), /重复/)
    assert.throws(() => model.readFrozenPropositions({ ...frozen, elements: undefined }, expected), /缺少字段/)
    assert.throws(() => model.readReasoningContext({ ...context, gRev: 'G-OLD' }, parsedFrozen), /不一致/)
    assert.throws(() => model.readReasoningContext({ ...context, workId: 'w_other' }, parsedFrozen), /workId/)
    assert.throws(() => model.readReasoningContext({ ...context, coordinateBasis: 'DOCUMENT' }, parsedFrozen), /REASONING_LOCAL/)
    await assert.rejects(
      () => model.verifyPropositionQuotes(parsedFrozen, { ...parsedContext, gRev: 'G-OLD' }),
      /不一致/,
    )
    assert.throws(() => model.buildPropositionRoundResponse(full, { ...parsedFrozen, pRev: 'pRev-OLD' }), /不一致/)
    const comparisonAsFull = structuredClone(full)
    comparisonAsFull.renderInput.view = 'COMPARISON'
    assert.throws(() => model.buildPropositionRoundResponse(comparisonAsFull, parsedFrozen), /FULL/)
  } finally {
    await server.close()
  }
})

test('F8 标注对照视图：授权多版本与差异叠加校验、拒绝伪造差异与跨版本混拼', async () => {
  const server = await createServer({ server: { middlewareMode: true }, optimizeDeps: { noDiscovery: true } })
  try {
    const model = await server.ssrLoadModule('/src/features/relation-render/graph/graphModel.ts')
    const { comparison: raw } = await loadFixtures()
    const comparison = model.readComparisonResponse(raw, 'w_t_1_doc_001')
    assert.equal(comparison.exportReady, false)
    assert.equal(comparison.preview, false)
    assert.deepEqual(comparison.lanes.map((lane) => lane.versionId), ['u_a', 'u_b'])
    for (const lane of comparison.lanes) {
      assert.equal(lane.renderInput.view, 'COMPARISON')
      assert.equal(lane.renderInput.meta.rRev, null)
      assert.equal(lane.renderInput.meta.finalId, null)
      assert.equal(lane.renderInput.meta.exportReady, false)
      assert.equal(lane.layout.exportReady, false)
      const diffRelations = new Set(lane.diffRelationIds)
      assert.deepEqual(
        lane.diffEdgeIds,
        lane.layout.edges.filter((edge) => edge.relationIds.some((id) => diffRelations.has(id))).map((edge) => edge.id),
      )
    }
    assert.deepEqual(comparison.lanes[0].differences, [
      { relationId: 'R-02', codes: ['DIRECTION_OR_TARGET_MISMATCH'] },
      { relationId: 'R-04', codes: ['RELATION_TYPE_MISMATCH'] },
    ])
    assert.deepEqual(comparison.lanes[1].differences, [
      { relationId: 'R-02', codes: ['DIRECTION_OR_TARGET_MISMATCH'] },
      { relationId: 'R-04', codes: ['RELATION_TYPE_MISMATCH'] },
      { relationId: 'R-05', codes: ['RELATION_MISSING_OR_EXTRA'] },
    ])
    assert.equal(model.relationDiffLabel('RELATION_TYPE_MISMATCH'), '关系类型不一致')
    assert.equal(model.relationDiffLabel('DIRECTION_OR_TARGET_MISMATCH'), '关系指向或方向不一致')
    assert.equal(model.relationDiffLabel('RELATION_MISSING_OR_EXTRA'), '关系缺失或多余')

    const oneLane = structuredClone(raw)
    oneLane.lanes = [oneLane.lanes[0]]
    assert.throws(() => model.readComparisonResponse(oneLane, 'w_t_1_doc_001'), /2~5/)
    const sixLanes = structuredClone(raw)
    sixLanes.lanes = Array.from({ length: 6 }, (_, i) => ({ ...structuredClone(raw.lanes[0]), versionId: `u_${i}` }))
    assert.throws(() => model.readComparisonResponse(sixLanes, 'w_t_1_doc_001'), /2~5/)
    const dupLane = structuredClone(raw)
    dupLane.lanes[1].versionId = dupLane.lanes[0].versionId
    assert.throws(() => model.readComparisonResponse(dupLane, 'w_t_1_doc_001'), /重复/)
    const formalLane = structuredClone(raw)
    formalLane.lanes[0].renderInput.view = 'FULL'
    assert.throws(() => model.readComparisonResponse(formalLane, 'w_t_1_doc_001'), /COMPARISON/)
    const withFormalVersion = structuredClone(raw)
    withFormalVersion.lanes[0].renderInput.meta.rRev = 'R-01'
    assert.throws(() => model.readComparisonResponse(withFormalVersion, 'w_t_1_doc_001'), /rRev|finalId/)
    const exportable = structuredClone(raw)
    exportable.exportReady = true
    assert.throws(() => model.readComparisonResponse(exportable, 'w_t_1_doc_001'), /exportReady/)
    const missingDiffs = structuredClone(raw)
    delete missingDiffs.lanes[0].differences
    assert.throws(() => model.readComparisonResponse(missingDiffs, 'w_t_1_doc_001'), /differences/)
    const forgedCode = structuredClone(raw)
    forgedCode.lanes[0].differences[0].codes = ['GM-O_DIFF']
    assert.throws(() => model.readComparisonResponse(forgedCode, 'w_t_1_doc_001'), /差异码/)
    const forgedRelation = structuredClone(raw)
    forgedRelation.lanes[0].differences[0].relationId = 'R-99'
    forgedRelation.lanes[0].diffRelationIds[0] = 'R-99'
    assert.throws(() => model.readComparisonResponse(forgedRelation, 'w_t_1_doc_001'), /未知关系/)
    const forgedEdges = structuredClone(raw)
    forgedEdges.lanes[0].diffEdgeIds = ['e_1']
    assert.throws(() => model.readComparisonResponse(forgedEdges, 'w_t_1_doc_001'), /差异边/)
    const crossVersion = structuredClone(raw)
    crossVersion.lanes[1].renderInput.meta.pRev = 'pRev-OLD'
    assert.throws(() => model.readComparisonResponse(crossVersion, 'w_t_1_doc_001'), /不一致/)
    const crossWork = structuredClone(raw)
    crossWork.lanes[1].renderInput.meta.workId = 'w_other'
    assert.throws(() => model.readComparisonResponse(crossWork, 'w_t_1_doc_001'), /workId/)
    const missingBase = structuredClone(raw)
    missingBase.lanes[1].renderInput.nodes = missingBase.lanes[1].renderInput.nodes.filter((node) => node.id !== 'p8')
    delete missingBase.lanes[1].layout.nodes.find((node) => node.id === 'p8')
    assert.throws(() => model.readComparisonResponse(missingBase, 'w_t_1_doc_001'), /不一致/)
  } finally {
    await server.close()
  }
})

test('F8 对照视图组件：并排通道、红色虚线差异边、环高亮与明确不可用面板', async () => {
  const server = await createServer({ server: { middlewareMode: true }, optimizeDeps: { noDiscovery: true } })
  try {
    const model = await server.ssrLoadModule('/src/features/relation-render/graph/graphModel.ts')
    const viewModule = await server.ssrLoadModule('/src/features/relation-render/graph/ComparisonView.tsx')
    const { comparison: raw } = await loadFixtures()
    const comparison = model.readComparisonResponse(raw, 'w_t_1_doc_001')
    const html = renderToStaticMarkup(
      createElement(viewModule.ComparisonView, {
        comparison,
        banner: '去敏夹具预览 · 未连接业务服务',
      }),
    )
    assert.ok(html.includes('data-comparison-view="true"'))
    assert.ok(html.includes('data-comparison-banner="true"'))
    assert.ok(html.includes('去敏夹具预览'))
    assert.ok(html.includes('data-comparison-lane="u_a"'))
    assert.ok(html.includes('data-comparison-lane="u_b"'))
    assert.ok(html.includes('data-diff-edge="true"'), '授权差异边须标出红色虚线')
    assert.ok(html.includes('stroke-dasharray="7 4"'))
    assert.ok(html.includes('#b33435'))
    assert.ok(html.includes('data-diff-node="true"'))
    assert.ok(html.includes('关系类型不一致'))
    assert.ok(html.includes('关系指向或方向不一致'))
    assert.ok(html.includes('关系缺失或多余'))
    assert.ok(html.includes('data-diff-item="u_b:R-05"'))
    assert.equal(html.includes('GM-C'), false)
    assert.equal(html.includes('data-cycle-warning="true"'), false)

    const cycleComparison = structuredClone(comparison)
    cycleComparison.lanes[1].renderInput.cycle = ['R-01', 'R-02']
    cycleComparison.lanes[1].layout.cycle = { nodeIds: ['R-01', 'R-02'], linkIds: ['e_1'] }
    const cycleHtml = renderToStaticMarkup(createElement(viewModule.ComparisonView, { comparison: cycleComparison }))
    assert.ok(cycleHtml.includes('data-cycle-warning="true"'))
    assert.ok(cycleHtml.includes('结构存在循环，请检查关系方向'))
    assert.ok(cycleHtml.includes('data-cycle="true"'))

    const unavailable = renderToStaticMarkup(createElement(viewModule.ComparisonUnavailable, { workId: 'w_t_1_doc_001' }))
    assert.ok(unavailable.includes('data-comparison-unavailable="true"'))
    assert.ok(unavailable.includes('未取得当前有效的授权对照报告'))
    assert.equal(unavailable.includes('缺少甲侧授权对照接口'), false)
    assert.ok(unavailable.includes('RELATION_TYPE_MISMATCH'))
    assert.ok(unavailable.includes('lanes[].differences'))
    assert.ok(unavailable.includes('不补造差异'))
  } finally {
    await server.close()
  }
})

test('F8 页面视图切换与不可用状态：默认 FULL、对照视图明确不可用且不渲染替代画布', async () => {
  const previous = installWindow('#/platform/works/w_t_1_doc_001/graph', '')
  const { server, page, router } = await loadModules()
  try {
    const fullHtml = renderToStaticMarkup(
      createElement(router.RouterProvider, null, createElement(page.WorkGraphPage, { workId: 'w_t_1_doc_001' })),
    )
    assert.ok(fullHtml.includes('data-active-view="FULL"'), '默认视图必须为 FULL')
    assert.ok(fullHtml.includes('data-view-tabs="true"'))
    assert.ok(fullHtml.includes('data-view-tab="FULL"'))
    assert.ok(fullHtml.includes('aria-selected="true"'))
    assert.ok(fullHtml.includes('data-view-tab="COMPARISON"'))
    assert.ok(fullHtml.includes('data-view-tab="PROPOSITION_ROUND"'))
    assert.ok(fullHtml.includes('完整视图'))
    assert.ok(fullHtml.includes('标注对照'))
    assert.ok(fullHtml.includes('命题轮视图'))
    assert.equal(fullHtml.includes('data-comparison-unavailable="true"'), false)
    assert.equal(fullHtml.includes('data-graph-svg="true"'), false)

    installWindow('#/platform/works/w_t_1_doc_001/graph?view=COMPARISON', '')
    const compareHtml = renderToStaticMarkup(
      createElement(router.RouterProvider, null, createElement(page.WorkGraphPage, { workId: 'w_t_1_doc_001' })),
    )
    assert.ok(compareHtml.includes('data-active-view="COMPARISON"'))
    assert.ok(compareHtml.includes('data-comparison-unavailable="true"'))
    assert.ok(compareHtml.includes('不补造差异'))
    assert.equal(compareHtml.includes('data-graph-svg="true"'), false, '无授权对照数据时不渲染画布')

    installWindow('#/platform/works/w_t_1_doc_001/graph?view=PROPOSITION_ROUND', '')
    const roundHtml = renderToStaticMarkup(
      createElement(router.RouterProvider, null, createElement(page.WorkGraphPage, { workId: 'w_t_1_doc_001' })),
    )
    assert.ok(roundHtml.includes('data-active-view="PROPOSITION_ROUND"'))
    assert.equal(roundHtml.includes('data-graph-svg="true"'), false, '未读取授权冻结命题前不渲染命题轮画布')
  } finally {
    await server.close()
    restoreWindow(previous)
  }
})

test('F8 直接受影响下游：草稿预览 GraphPreview 在 layout.cycle 时高亮环节点/边', async () => {
  const server = await createServer({ server: { middlewareMode: true }, optimizeDeps: { noDiscovery: true } })
  try {
    const previewModule = await server.ssrLoadModule('/src/features/relation-render/editor/GraphPreview.tsx')
    const layout = {
      preview: true,
      cycle: { nodeIds: ['P1', 'R1'], linkIds: ['e1'] },
      nodes: [
        { id: 'P1', label: 'p1', visible: true, style: { category: 'PROPOSITION', shape: 'RECTANGLE', dashed: false }, x: 24, y: 100, width: 72, height: 40 },
        { id: 'P2', label: 'p2', visible: true, style: { category: 'PROPOSITION', shape: 'RECTANGLE', dashed: false }, x: 24, y: 24, width: 72, height: 40 },
        { id: 'R1', label: 'S(p1,p2)', visible: true, style: { category: 'SUPPORT', shape: 'CIRCLE', dashed: false }, x: 40, y: 62, width: 40, height: 40 },
      ],
      edges: [{ id: 'e1', from: 'P1', to: 'P2', relationNodeId: 'R1', arrow: true, style: { category: 'SUPPORT', dashed: false } }],
      fold: { folded: false },
    }
    const html = renderToStaticMarkup(createElement(previewModule.GraphPreview, { layout }))
    assert.ok(html.includes('data-cycle-warning="true"'))
    assert.ok(html.includes('结构存在循环，请检查关系方向'))
    assert.ok(html.includes('data-node="P1" data-cycle="true"'))
    assert.ok(html.includes('data-edge="e1" data-cycle="true"'))
    assert.ok(html.includes('#b45309'))
  } finally {
    await server.close()
  }
})

test('授权报告按提交定位三类差异，同名关系隔离，平票保留，错版拒绝', async () => {
  const previous = installWindow('#/platform/works/w_t_1_doc_001/graph?view=COMPARISON','actor')
  const { server, page, router } = await loadModules()
  try {
    const { projectReport } = await server.ssrLoadModule('/src/features/relation-render/graph/projectReport.ts')
    const raw = JSON.parse(await readFile(new URL('./__fixtures__/comparison.sample.json', import.meta.url),'utf8'))
    const binding = {...raw.lanes[0].renderInput.meta, docId:'doc', taskId:'task', cRev:'c',
      submissionSetDigest:'digest', reportId:'report'}
    const lanes = raw.lanes.map((l,i)=>({...l, userId:'ann'+i, draftId:'d'+i, revision:1,
      submissionId:'s'+i, docId:'doc', cRev:'c'}))
    const versions = lanes.map(({userId,draftId,revision,submissionId,renderInput})=>({
      userId,draftId,revision,submissionId,relations:renderInput.nodes.filter(n=>n.kind==='RELATION')
        .map(n=>({relationId:n.id,expression:n.expression,signature:{type:n.expression[0],operands:[n.expression]}}))
    }))
    const [a,b] = versions.map(v=>v.relations)
    const comparisons = [{leftUserId:'ann0',rightUserId:'ann1',leftDraftId:'d0',rightDraftId:'d1', differences:[
      {code:'DIRECTION_OR_TARGET_MISMATCH',left:a[1],right:b[1]},
      {code:'RELATION_TYPE_MISMATCH',left:a[3],right:b[3]},
      {code:'RELATION_MISSING_OR_EXTRA',left:null,right:b[4]}
    ]}]
    const presence = [{signature:b[4].signature,presentVersionIds:['ann1'],absentVersionIds:['ann0'],majorityPresent:null}]
    const report = {...binding,round:'RELATION',current:true,versions,comparisons,presence}
    const input = {actorId:'actor',binding,report,lanes,algorithmVersion:raw.algorithmVersion}
    const project = value=>projectReport(value,'actor',binding.workId)
    const render = authorizedComparison => renderToStaticMarkup(createElement(router.RouterProvider, null,
      createElement(page.WorkGraphPage, {workId:binding.workId, authorizedComparison})))
    assert.equal(render(input).match(/data-comparison-svg=/g)?.length,2)
    assert.ok(render({...input,actorId:'other'}).includes('data-comparison-unavailable="true"'))
    const out = project(input)
    assert.deepEqual(out.comparison.lanes.map(l=>l.diffRelationIds),[['R-02','R-04'],['R-02','R-04','R-05']])
    assert.deepEqual(out.presence[0].presentVersionIds,[lanes[1].versionId])
    assert.equal(out.presence[0].majorityPresent,null)
    for (const mutate of [v=>v.actorId='other', v=>v.binding.submissionSetDigest='old', v=>v.report.current=false,
      v=>v.report.versions[0].relations[0].expression='S(p9,p8)',
      v=>v.lanes[0].draftId='d1', v=>v.lanes[1].cRev='old', v=>v.lanes[0].revision++,
      v=>v.report.presence[0].majorityPresent=false, v=>v.lanes[0].submissionId='s1']) {
      const bad = structuredClone(input)
      mutate(bad)
      assert.throws(()=>project(bad))
    }
  } finally { restoreWindow(previous); await server.close() }
})
