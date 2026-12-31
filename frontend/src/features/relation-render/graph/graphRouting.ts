import type { LayoutNode, LayoutResult, NodeOffset, Point } from './graphModel'

// A wide row of unrelated conclusions can leave a lone premise and its symbol
// at the far left. Centre the pair for display only. Saved drag offsets win.
export function columnOffsets(layout: LayoutResult): Record<string, NodeOffset> {
  const offsets: Record<string, NodeOffset> = {}
  if (layout.cycle || !layout.edges.length) return offsets
  const nodes = new Map(layout.nodes.map((node) => [node.id, node]))
  const counts = new Map<number, number>()
  for (const { y } of layout.nodes) counts.set(y, (counts.get(y) ?? 0) + 1)
  const uses = new Map<string, number>()
  for (const e of layout.edges) {
    for (const id of [e.from, e.to, e.relationNodeId]) uses.set(id, (uses.get(id) ?? 0) + 1)
  }
  for (const edge of layout.edges) {
    const a = nodes.get(edge.from), b = nodes.get(edge.to), via = nodes.get(edge.relationNodeId)
    if (!edge.arrow || a?.kind !== 'PROPOSITION' || b?.kind !== 'PROPOSITION' || !via ||
        uses.get(a.id) !== 1 || uses.get(via.id) !== 1 || uses.get(b.id) !== 1 ||
        a.y <= via.y || via.y <= b.y || counts.get(a.y) !== 1 || counts.get(via.y) !== 1) continue
    const cx = a.x + a.width / 2
    const dx = b.x + b.width / 2 - cx
    if (dx && cx === via.x + via.width / 2) {
      offsets[a.id] = offsets[via.id] = { dx, dy: 0 }
    }
  }
  return offsets
}

type Box = { left: number; right: number; top: number; bottom: number }

// Work in a vertical frame. For a side connection swap the axes, including the obstacles.
function bounds(n: LayoutNode, sideways: boolean): Box {
  return sideways
    ? { left: n.y, right: n.y + n.height, top: n.x, bottom: n.x + n.width }
    : { left: n.x, right: n.x + n.width, top: n.y, bottom: n.y + n.height }
}

function clear(path: Point[], boxes: Box[]): boolean {
  for (let i = 1; i < path.length; i++) {
    const [x, y] = path[i - 1]
    const [u, v] = path[i]
    const left = Math.min(x, u), right = Math.max(x, u)
    const top = Math.min(y, v), bottom = Math.max(y, v)
    if (boxes.some((box) => left < box.right && right > box.left &&
      top < box.bottom && bottom > box.top)) return false
  }
  return true
}

/** Mirrors GraphRouting in the SVG/PNG renderer. Only visible nodes can block a segment. */
export function routeBetween(
  a: LayoutNode, b: LayoutNode, arrow: boolean, visible: Iterable<LayoutNode>, graphTop: number,
): Point[] {
  const gapY = Math.max(a.y, b.y) - Math.min(a.y + a.height, b.y + b.height)
  const gapX = Math.max(a.x, b.x) - Math.min(a.x + a.width, b.x + b.width)
  const sideways = gapY < 12 && gapX > gapY
  if (Math.max(gapX, gapY) <= 0) return [] // Dragged over each other: no visible gap.
  const from = bounds(a, sideways), to = bounds(b, sideways)
  let x = (from.left + from.right) / 2, u = (to.left + to.right) / 2
  const down = from.top < to.top
  const start = down ? from.bottom : from.top
  const end = down ? to.top : to.bottom
  const fromY = (from.top + from.bottom) / 2, toY = (to.top + to.bottom) / 2
  const boxes: Box[] = []
  for (const node of visible) {
    if (node === a || node === b) continue
    const r = bounds(node, sideways)
    if (r.top > Math.max(fromY, toY) + 8 || r.bottom < Math.min(fromY, toY) - 8) continue
    boxes.push({ left: r.left - 8, right: r.right + 8, top: r.top - 8, bottom: r.bottom + 8 })
  }
  const finish = (path: Point[]): Point[] => sideways ? path.map(([p, q]) => [q, p]) : path

  // Dragging at low zoom can leave a sub-pixel jog. Slide only the rectangular port.
  if (Math.abs(x - u) <= 6) {
    if (a.style.shape !== 'CIRCLE') x = u
    else if (b.style.shape !== 'CIRCLE') u = x
  }
  const first: Point = [x, start], last: Point = [u, end]
  if (x !== u && !sideways && !arrow && b.style.shape === 'CIRCLE' &&
      (x < to.left - 8 || x > to.right + 8)) {
    // The arms of a joint premise enter the circle from the sides.
    const elbow: Point[] = [first, [x, toY], [x < u ? to.left : to.right, toY]]
    if (clear(elbow, boxes)) return elbow
  }
  const bridge = (y: number): Point[] => x === u ? [first, last] : [first, [x, y], [u, y], last]
  const middle = bridge((start + end) / 2)
  if (clear(middle, boxes)) return finish(middle)

  // Try the two inter-row gaps, then the nearest free side of a blocking box.
  // Extreme lanes are considered only after local gaps, independent of canvas width.
  const mid = (x + u) / 2
  const limit = sideways ? graphTop - 12 : 12
  const lanes = [...new Set([from.left - 12, from.right + 12, to.left - 12, to.right + 12,
    ...boxes.flatMap((r) => [r.left - 4, r.right + 4])])]
    .filter((p) => p >= limit)
    .sort((p, q) => Math.abs(p - mid) - Math.abs(q - mid) || p - q)
  const gaps = [24, 12].map((space) => {
    const inset = (down ? 1 : -1) * Math.min(space, Math.abs(end - start) / 3)
    return [start + inset, end - inset]
  })
  if (x !== u) {
    for (const y of gaps.flat()) {
      const path = bridge(y)
      if (clear(path, boxes)) return finish(path)
    }
  }
  for (const lane of lanes) {
    if (lane === x || lane === u) continue
    for (const [near, far] of gaps) {
      const path: Point[] = [first, [x, near], [lane, near], [lane, far], [u, far], last]
      if (clear(path, boxes)) return finish(path)
    }
    // A neighbour can sit too close for the normal arrowhead. Use side ports.
    if ((lane > from.left - 12 && lane < from.right + 12) ||
        (lane > to.left - 12 && lane < to.right + 12)) continue
    const exit = lane < x ? from.left : from.right
    const enter = lane < u ? to.left : to.right
    const side: Point[] = [[exit, fromY], [lane, fromY], [lane, toY], [enter, toY]]
    if (clear(side, boxes)) return finish(side)
  }
  // Overlapping dragged neighbours can cover every available port.
  return finish(middle)
}
