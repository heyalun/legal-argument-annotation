import { useEffect, useMemo, useRef, useState, type Dispatch, type ReactNode, type SetStateAction } from 'react'
import { elementGroup } from '../../elementGroup'
import { confirmAction } from '../platform/confirm'
import { ActionHint } from '../platform/ActionHint'
import { choices, eligible, keyOf, type Endpoint } from '../relation-render/editor/model'
import { PracticeGraph } from './PracticeGraph'
import { LABEL_DICTIONARY } from './inputLogic'
import { elementQuote, relationHint, relationReadable, splitReasoningUnits, truncateQuote, typeLabel } from './teachingPracticeLogic'

export type PracticeElement = {
  elementId: string
  displayNo: number
  start16: number
  end16: number
  typeCode: string
  quoteHash?: string
  quote?: string
  reason?: string | null
}

type PracticeOperand = {
  role: 'SOURCE' | 'TARGET' | 'MEMBER'
  kind: 'PROPOSITION' | 'RELATION'
  id: string
  ordinal: number
}

export type PracticeRelation = {
  relationId: string
  kind: 'S' | 'A' | 'J' | 'M' | 'I'
  seq: number
  expression?: string
  operands: PracticeOperand[]
}

const NON_PROP_CODES = new Set(
  LABEL_DICTIONARY.labels.filter((l) => l.kind === 'NON_PROPOSITION').map((l) => l.code),
)

const typeGroups = [
  ['other', '非命题要素'],
  ['fact', '事实判断'],
  ['specific', '个别规范判断'],
  ['general', '一般规范判断'],
].map(([id, title]) => ({
  id, title, labels: LABEL_DICTIONARY.labels.filter(label => elementGroup(label.code) === id),
}))

export function overlappingElements(draftElements: PracticeElement[]) {
  const ids = new Set<string>()
  const ordered = [...draftElements].sort((a, b) => a.start16 - b.start16)
  let furthest = ordered[0]
  for (const el of ordered.slice(1)) {
    if (el.start16 < furthest.end16) {
      ids.add(furthest.elementId)
      ids.add(el.elementId)
    }
    if (el.end16 > furthest.end16) furthest = el
  }
  return ids
}

type EditorProps = {
  reasoningText: string
  scope?: 'ELEMENTS_ONLY' | 'ELEMENTS_AND_RELATIONS'
  status: 'editing' | 'locked' | 'preview' | 'expired'
  submitting: boolean
  standard?: boolean
  claimed?: boolean
  draftDirty?: boolean
  draftElements: PracticeElement[]
  draftRelations: PracticeRelation[]
  setDraftElements: Dispatch<SetStateAction<PracticeElement[]>>
  setDraftRelations: Dispatch<SetStateAction<PracticeRelation[]>>
  onEdited: () => void
  saveAction?: ReactNode
}

// The parent owns the teacher's standard or the student's private answer.
// Remount on a different exercise, attempt or source to discard selection state only.
export function PracticeAnnotationEditor({
  reasoningText, scope, status, standard, claimed, submitting, draftDirty,
  draftElements, draftRelations, setDraftElements, setDraftRelations, onEdited, saveAction,
}: EditorProps) {
  const canShowAnswer = status !== 'preview'
  const [newStart16, setNewStart16] = useState<string>('')
  const [newEnd16, setNewEnd16] = useState<string>('')
  const [newTypeCode, setNewTypeCode] = useState<string>('IS')
  const [relationError, setRelationError] = useState('')
  const [newRelKind, setNewRelKind] = useState<'S' | 'A' | 'J' | 'M' | 'I'>('S')
  const [newRelSrc, setNewRelSrc] = useState<string>('')
  const [newRelDst, setNewRelDst] = useState<string>('')
  const reasoningUnits = useMemo(() => splitReasoningUnits(reasoningText), [reasoningText])
  const selectedStart = newStart16.trim() ? Number(newStart16) : NaN
  const selectedEnd = newEnd16.trim() ? Number(newEnd16) : NaN
  const selectedQuote =
    Number.isInteger(selectedStart) && Number.isInteger(selectedEnd) &&
    selectedStart >= 0 && selectedEnd > selectedStart && selectedEnd <= reasoningText.length
      ? reasoningText.slice(selectedStart, selectedEnd)
      : ''
  const selectedUnit = selectedQuote
    ? reasoningUnits.find((unit) => unit.start16 === selectedStart && unit.end16 === selectedEnd)
    : undefined

  function findElement(start: number, end: number) {
    return draftElements.find(el => el.start16 === start && el.end16 === end)
  }

  const editing = selectedQuote ? findElement(selectedStart, selectedEnd) : undefined
  // Half-open UTF-16 intervals may touch, but cannot share any text.
  const overlaps = selectedQuote ? draftElements.filter(el =>
    el !== editing && el.start16 < selectedEnd && selectedStart < el.end16
  ) : []
  const overlappingIds = useMemo(() => overlappingElements(draftElements), [draftElements])
  const hasOverlaps = overlappingIds.size > 0
  const unchanged = editing?.typeCode === newTypeCode

  function selectRange(start: string, end: string) {
    setJump(null)
    setNewStart16(start)
    setNewEnd16(end)
    const existing = findElement(start.trim() ? Number(start) : NaN, end.trim() ? Number(end) : NaN)
    if (existing) setNewTypeCode(existing.typeCode)
  }

  const longPassage = reasoningUnits.length > 8 || reasoningText.length > 480
  const [search, setSearch] = useState('')
  const [jump, setJump] = useState<string | null>(null)
  const term = search.trim()
  const hits = useMemo(() => term ? reasoningUnits.filter(unit => unit.text.includes(term)) : reasoningUnits,
    [term, reasoningUnits])
  const activeIndex = selectedQuote
    ? reasoningUnits.findIndex(unit => unit.end16 > selectedStart) + 1 : 0
  const hitIndex = hits.findIndex(unit => unit.index === activeIndex)
  const jumpInvalid = jump !== null && (!/^[0-9]+$/.test(jump) || Number(jump) < 1 || Number(jump) > reasoningUnits.length)

  function stepSentence(direction: 1 | -1) {
    if (!hits.length) return
    const index = hitIndex < 0 ? (direction === 1 ? 0 : hits.length - 1)
      : (hitIndex + direction + hits.length) % hits.length
    selectUnit(hits[index])
  }

  function jumpToSentence() {
    if (jumpInvalid) return
    setSearch('')
    selectUnit(reasoningUnits[Number(jump ?? (activeIndex || 1)) - 1])
  }

  const passage = useRef<HTMLParagraphElement>(null)
  const typeSelect = useRef<HTMLSelectElement>(null)
  const canAnnotate = status === 'editing'
  const locked = status === 'locked' || status === 'expired'
  const elementsOnly = scope === 'ELEMENTS_ONLY'
  const propositionDraftElements = draftElements.filter((e) => !NON_PROP_CODES.has(e.typeCode))

  // A single text node preserves the original UTF-16 offsets, including whitespace.
  useEffect(() => {
    if (!canAnnotate) return
    function readSelection() {
      const selection = window.getSelection()
      const text = passage.current?.firstChild
      if (!text || !selection?.rangeCount || selection.isCollapsed) return
      const range = selection.getRangeAt(0)
      if (range.startContainer !== text || range.endContainer !== text) return
      selectRange(String(range.startOffset), String(range.endOffset))
    }
    document.addEventListener('selectionchange', readSelection)
    return () => document.removeEventListener('selectionchange', readSelection)
  }, [canAnnotate, draftElements, reasoningText])

  useEffect(() => {
    const text = passage.current?.firstChild
    if (!text || !('highlights' in CSS)) return
    const makeRange = (start: number, end: number) => {
      const range = new Range()
      range.setStart(text, start)
      range.setEnd(text, end)
      return range
    }
    const marked = draftElements.filter(el => el.start16 >= 0 && el.end16 <= reasoningText.length)
    CSS.highlights.set('practice-marked', new Highlight(...marked.map(el => makeRange(el.start16, el.end16))))
    if (selectedQuote) CSS.highlights.set('practice-active', new Highlight(makeRange(selectedStart, selectedEnd)))
    return () => {
      CSS.highlights.delete('practice-active')
      CSS.highlights.delete('practice-marked')
    }
  }, [reasoningText, draftElements, selectedStart, selectedEnd, selectedQuote, canAnnotate])

  function pickSentence() {
    const selection = window.getSelection()
    if (!canAnnotate || !selection?.isCollapsed || selection.focusNode !== passage.current?.firstChild) return
    const offset = Math.min(selection.focusOffset, reasoningText.length - 1)
    const unit = reasoningUnits.find(item => item.start16 <= offset && offset < item.end16)
    if (unit) selectRange(String(unit.start16), String(unit.end16))
  }

  function selectUnit(unit: { start16: number; end16: number }) {
    window.getSelection()?.removeAllRanges()
    selectRange(String(unit.start16), String(unit.end16))
    const box = passage.current
    if (!box?.firstChild || box.scrollHeight <= box.clientHeight || unit.start16 < 0 || unit.start16 >= reasoningText.length) return
    const point = new Range()
    point.setStart(box.firstChild, unit.start16)
    point.collapse(true)
    const rect = point.getBoundingClientRect()
    box.scrollTop += rect.top - box.getBoundingClientRect().top - (box.clientHeight - rect.height) / 2
  }

  // 匹配关系的来源也可以是组合；组合中的命题同样要满足来源类型要求。
  const conflict = editing && !unchanged && draftRelations.find(relation =>
    relation.operands.some(operand => {
      const point = { id: editing.elementId, seq: editing.displayNo, type: newTypeCode, text: selectedQuote }
      if (operand.kind === 'PROPOSITION') {
        return operand.id === point.id && !eligible(point, relation.kind, operand.role === 'TARGET')
      }
      if (relation.kind !== 'M' || operand.role !== 'SOURCE') return false
      const group = draftRelations.find(r => r.relationId === operand.id && r.kind === 'J')
      return group?.operands.some(member => member.kind === 'PROPOSITION' && member.id === point.id)
        && !eligible(point, 'M', false)
    })
  )

  function markAnswerChanged() {
    setRelationError('')
    onEdited()
  }

  function handleApplyElement() {
    if (!canAnnotate || submitting || !selectedQuote || overlaps.length > 0 || unchanged || conflict) return
    markAnswerChanged()
    if (editing) {
      setDraftElements(prev => prev.map(el =>
        el.elementId === editing.elementId ? { ...el, typeCode: newTypeCode } : el
      ))
      return
    }
    const nextNo = draftElements.reduce((max, el) => Math.max(max, el.displayNo), 0) + 1
    setDraftElements((prev) => [
      ...prev,
      {
        elementId: `p_${nextNo}`,
        displayNo: nextNo,
        start16: selectedStart,
        end16: selectedEnd,
        typeCode: newTypeCode,
        quote: selectedQuote,
      },
    ])
  }

  async function handleRemoveDraftElement(elementId: string) {
    if (!canAnnotate || submitting) return
    const element = draftElements.find(el => el.elementId === elementId)
    if (!element) return
    const removedRelations = new Set<string>()
    for (let changed = true; changed; ) {
      changed = false
      for (const relation of draftRelations) {
        if (removedRelations.has(relation.relationId)) continue
        const hitsElement = relation.operands.some(
          (operand) => operand.kind === 'PROPOSITION' && operand.id === elementId,
        )
        const hitsRelation = relation.operands.some(
          (operand) => operand.kind === 'RELATION' && removedRelations.has(operand.id),
        )
        if (hitsElement || hitsRelation) {
          removedRelations.add(relation.relationId)
          changed = true
        }
      }
    }
    if (removedRelations.size && !(await confirmAction(
      '删除 p' + element.displayNo + ' 将同时删除 ' + removedRelations.size + ' 条关联关系。确定继续吗？',
      { title: '删除标注要素', confirmLabel: '确认删除', cancelLabel: '取消', danger: true },
    ))) return
    markAnswerChanged()
    setDraftElements((prev) => prev.filter((el) => el.elementId !== elementId))
    if (removedRelations.size > 0) {
      setDraftRelations((prev) => prev.filter((rel) => !removedRelations.has(rel.relationId)))
    }
    setNewRelSrc(''); setNewRelDst('')
  }

  async function handleRemoveDraftRelation(relationId: string) {
    if (!canAnnotate || submitting) return
    const removed = new Set<string>([relationId])
    for (let changed = true; changed; ) {
      changed = false
      for (const relation of draftRelations) {
        if (removed.has(relation.relationId)) continue
        if (relation.operands.some((operand) => operand.kind === 'RELATION' && removed.has(operand.id))) {
          removed.add(relation.relationId)
          changed = true
        }
      }
    }
    if (removed.size > 1 && !(await confirmAction(
      '删除此关系还将移除引用它的 ' + (removed.size - 1) + ' 条关系。确定继续吗？',
      { title: '删除嵌套关系', confirmLabel: '确认删除', cancelLabel: '取消', danger: true },
    ))) return
    setDraftRelations((prev) => prev.filter((rel) => !removed.has(rel.relationId)))
    setNewRelSrc(''); setNewRelDst('')
    markAnswerChanged()
  }

  const points = draftElements.map((e) => ({
    id: e.elementId,
    seq: e.displayNo,
    type: e.typeCode,
    text: elementQuote(e, reasoningText),
  }))
  const choicePoints = points.map(p => ({ ...p, text: truncateQuote(p.text, 36) }))
  const rows = draftRelations.map(r => ({ ...r, expression: r.expression || '#' + r.seq }))
  const sources = choices(choicePoints, rows, newRelKind, false)
  const targets = choices(choicePoints, rows, newRelKind, true)

  function endpointColor(o?: Endpoint) {
    if (!o) return {}
    if (o.kind === 'RELATION') return { 'data-relation': rows.find(r => r.relationId === o.id)?.kind }
    const point = points.find(p => p.id === o.id)
    return point ? { 'data-element': elementGroup(point.type) } : {}
  }

  function notation(endpoint: Endpoint) {
    if (endpoint.kind === 'RELATION') {
      return rows.find(r => r.relationId === endpoint.id)?.expression || `#${endpoint.id}`
    }
    return 'p' + (points.find(p => p.id === endpoint.id)?.seq ?? endpoint.id)
  }

  function handleAddDraftRelation() {
    if (!canAnnotate || submitting) return
    const src = sources.find(o => keyOf(o) === newRelSrc)
    const dst = targets.find(o => keyOf(o) === newRelDst)
    if (!src || !dst || newRelSrc === newRelDst) {
      setRelationError('请选择两个不同的有效端点。')
      return
    }
    const expression = `${newRelKind}(${notation(src)}, ${notation(dst)})`
    if (draftRelations.some((relation) => relation.expression === expression)) {
      setRelationError(`关系 ${expression} 已存在，请勿重复添加。`)
      return
    }
    const nextSeq = draftRelations.reduce((max, relation) => Math.max(max, relation.seq), 0) + 1
    markAnswerChanged()
    setNewRelSrc('')
    setNewRelDst('')
    const roles: ['SOURCE' | 'MEMBER', 'TARGET' | 'MEMBER'] =
      newRelKind === 'J' || newRelKind === 'I' ? ['MEMBER', 'MEMBER'] : ['SOURCE', 'TARGET']
    setDraftRelations((prev) => [
      ...prev,
      {
        relationId: `r_${nextSeq}`,
        kind: newRelKind,
        seq: nextSeq,
        expression,
        operands: [
          { role: roles[0], kind: src.kind, id: src.id, ordinal: 1 },
          { role: roles[1], kind: dst.kind, id: dst.id, ordinal: 2 },
        ],
      },
    ])
  }

  return <>
    <div className="tp-work-grid">
      <div className="tp-passage">
        <div className="tp-passage-head">
          <div>
            <h3>裁判理由原文</h3>
            {canAnnotate && <p className="tp-hint">点击原文选整句，拖选文字可精确到字或跨句。</p>}
          </div>
          <span className="tp-count">
            原文 <b>{reasoningUnits.length}</b> 个分句 · 已标{' '}
            <b>{draftElements.length}</b> 个要素{!elementsOnly && <> · <b>{draftRelations.length}</b> 条关系</>}
          </span>
        </div>
        {longPassage && canAnnotate && (
          <div className="tp-finder" role="group" aria-label="分句定位">
            <div className="tp-find-text">
              <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
                <circle cx="10" cy="10" r="7"/><path d="m15 15 6 6"/>
              </svg>
              <input type="search" aria-label="查找原文分句" placeholder="搜索原文，回车定位"
                value={search} onChange={event => setSearch(event.target.value)}
                onKeyDown={event => {
                  if (event.nativeEvent.isComposing) return
                  if (event.key === 'Enter') {
                    event.preventDefault()
                    stepSentence(event.shiftKey ? -1 : 1)
                  }
                }}/>
              {term && <span role="status">{hits.length ? (hitIndex < 0 ? hits.length + ' 句' : (hitIndex + 1) + ' / ' + hits.length) : '无匹配'}</span>}
            </div>
            <div className="tp-find-actions">
              {([-1, 1] as const).map(dir => {
                const label = (dir === -1 ? '上一' : '下一') + (term ? '匹配句' : '句')
                return <button key={dir} type="button" title={label} aria-label={label}
                  disabled={!hits.length} onClick={() => stepSentence(dir)}>
                  <svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
                    <path d={dir === -1 ? 'M11 3 6 8l5 5' : 'm5 3 5 5-5 5'}/>
                  </svg>
                </button>
              })}
            </div>
            <div className="tp-find-position">
              <span>分句</span>
              <input aria-label="分句编号" inputMode="numeric" value={jump ?? (activeIndex || '')}
                placeholder="—" onFocus={event => event.target.select()}
                aria-invalid={jumpInvalid} onChange={event => setJump(event.target.value)}
                onKeyDown={event => {
                  if (event.key === 'Escape') setJump(null)
                  if (event.key === 'Enter') { event.preventDefault(); jumpToSentence() }
                }}/>
              <span>/ {reasoningUnits.length}</span>
              <button type="button" disabled={jumpInvalid} onClick={jumpToSentence}>跳转</button>
              <input type="range" min={1} max={reasoningUnits.length} value={activeIndex || 1}
                aria-label="快速定位分句" aria-valuetext={'分句 ' + (activeIndex || 1)}
                onChange={event => {
                  setSearch('')
                  selectUnit(reasoningUnits[Number(event.target.value) - 1])
                }}/>
            </div>
            {jumpInvalid && <span role="status" className="lock-warning">请输入 1 至 {reasoningUnits.length} 之间的分句编号。</span>}
          </div>
        )}
        <p ref={passage} className={longPassage ? 'tp-original tp-scroll-text' : 'tp-original'}
          onMouseDown={event => {
            // Start a new selection even inside the previous browser highlight.
            if (canAnnotate && event.button === 0 && !event.shiftKey) window.getSelection()?.removeAllRanges()
          }}
          onClick={pickSentence}>{reasoningText}</p>
        {canAnnotate && !longPassage && (
          <div className="tp-shortcuts" role="group" aria-label="整句快选">
            <span>整句快选</span>
            {reasoningUnits.map(unit => (
              <button key={unit.index} type="button" className="tp-quick"
                aria-pressed={selectedUnit === unit} title={unit.text}
                onClick={() => selectUnit(unit)}>分句 {unit.index}</button>
            ))}
          </div>
        )}
        {draftElements.length > 0 && (
          <div className="tp-shortcuts" role="group" aria-label="已标要素">
            <span>已标要素</span>
            {draftElements.map(el => (
              <div className="tp-tag-wrap" key={el.elementId}>
                <button type="button" className="tp-tag"
                  title={elementQuote(el, reasoningText)} data-element={elementGroup(el.typeCode)}
                  aria-pressed={editing === el} disabled={!canAnnotate}
                  onClick={() => selectUnit(el)}>
                  p{el.displayNo} · {typeLabel(el.typeCode, LABEL_DICTIONARY.labels)}
                  <span>{truncateQuote(elementQuote(el, reasoningText), 16)}</span>
                </button>
                {canAnnotate && (
                  <button type="button" className="tp-tag-delete"
                    aria-label={'删除要素 p' + el.displayNo} title={'删除要素 p' + el.displayNo}
                    disabled={submitting} onClick={() => void handleRemoveDraftElement(el.elementId)}>
                    <svg width="12" height="12" viewBox="0 0 12 12" aria-hidden="true">
                      <path d="m3 3 6 6m0-6-6 6" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round"/>
                    </svg>
                  </button>
                )}
              </div>
            ))}
          </div>
        )}
      </div>

      <div className="tp-builder">
        <div className="tp-builder-head">
          <h3>标注面板</h3>
          {canAnnotate && (
            <span>选择原文后，添加或修改要素。</span>
          )}
        </div>

        {!canShowAnswer ? (
          <ActionHint state="info">
            {claimed ? '点击下方「开始作答」，即可选择原文并标注。' : '请先领取练习并开始作答，再点选或拖选原文。'}
          </ActionHint>
        ) : locked ? (
          <ActionHint state="readonly">
            {status === 'expired' ? '练习已截止，当前内容只读，无法继续保存或提交。' : '本次作答已锁定，可在下方查看标注和教学结果。'}
          </ActionHint>
        ) : (
          <>
            <div className="tp-step">
              <span className="tp-step-no" aria-hidden="true">
                1
              </span>
              <div className="tp-step-body">
                <div className="tp-step-title">
                  选中原文区间
                  {selectedQuote && (
                    <span className="tp-chip tp-chip-orange">
                      {selectedUnit ? '分句 ' + selectedUnit.index : longPassage ? '起于分句 ' + activeIndex : '自由选区'}
                    </span>
                  )}
                </div>
                {selectedQuote ? (
                  <div className="tp-quote-box">
                    <span className="tp-quote-q">「{selectedQuote}」</span>
                    <code>
                      [{selectedStart}, {selectedEnd})
                    </code>
                  </div>
                ) : (
                  <div className="tp-gate-box">
                    请点击或拖选裁判理由原文。
                  </div>
                )}

              </div>
            </div>

            <div className="tp-step">
              <span className="tp-step-no" aria-hidden="true">
                2
              </span>
              <div className="tp-step-body">
                <div className="tp-step-title">{editing ? `修改 p${editing.displayNo} 的要素类型` : '选择要素类型并添加'}</div>
                <div className="tp-field-row">
                  <select
                    className="tp-select"
                    data-element={elementGroup(newTypeCode)}
                    aria-label="要素类型（15 码）"
                    ref={typeSelect}
                    value={newTypeCode}
                    onChange={(e) => setNewTypeCode(e.target.value)}
                  >
                    {typeGroups.map(group => (
                      <optgroup key={group.id} label={group.title} data-element={group.id}>
                        {group.labels.map(label => (
                          <option key={label.code} value={label.code} data-element={group.id}>
                            {label.code} · {label.nameZh}
                          </option>
                        ))}
                      </optgroup>
                    ))}
                  </select>
                  <button
                    type="button"
                    className="btn btn-primary tp-add-btn"
                    disabled={submitting || !selectedQuote || overlaps.length > 0 || unchanged || !!conflict}
                    onClick={handleApplyElement}
                  >
                    {editing ? '应用修改' : '添加为要素'}
                  </button>
                </div>
                {overlaps.length > 0 && (
                  <div className="tp-overlap notice notice-error" role="alert">
                    <strong>选区与已有要素重叠</strong>
                    请重新选取未标注的文字，或点击下方要素修改原标注。
                    <div>
                      {overlaps.map(el => (
                        <button key={el.elementId} type="button" onClick={() => selectUnit(el)}>
                          p{el.displayNo} · {el.typeCode}「{truncateQuote(elementQuote(el, reasoningText), 18)}」
                        </button>
                      ))}
                    </div>
                  </div>
                )}
                {conflict && (
                  <p className="notice action-required" role="alert">
                    所选类型与关系 {conflict.expression || '#' + conflict.seq} 不兼容，请更换类型或先调整该关系。
                  </p>
                )}
              </div>
            </div>

            {hasOverlaps && (
              <div className="tp-overlap notice notice-error" role="alert">
                已有 {overlappingIds.size} 个要素存在重叠。请在下方处理标记项。
              </div>
            )}
            {saveAction}
          </>
        )}
      </div>
    </div>
    {canShowAnswer && !elementsOnly && (
      <section className="tp-relations" aria-label="关系标注">
        {canAnnotate && <>
          <div className="tp-rel-heading">
            <h3>添加关系</h3>
            <span>命题要素 {propositionDraftElements.length} · 已添加 {draftRelations.length} 条关系</span>
          </div>
          {propositionDraftElements.length < 2 ? (
            <p className="tp-gate-box">至少添加两个命题要素后可建立关系。非命题要素不能作为关系端点。</p>
          ) : <>
            <div className="tp-rel-row">
              <label className="tp-rel-field">
                <span>关系类型</span>
                <select
                  aria-label="关系类型"
                  data-relation={newRelKind}
                  value={newRelKind}
                  onChange={(e) => {
                    setRelationError('')
                    setNewRelKind(e.target.value as PracticeRelation['kind'])
                    setNewRelSrc('')
                    setNewRelDst('')
                  }}
                >
                  <option data-relation="S" value="S">S（支持）</option>
                  <option data-relation="A" value="A">A（反对）</option>
                  <option data-relation="J" value="J">J（组合）</option>
                  <option data-relation="M" value="M">M（匹配）</option>
                  <option data-relation="I" value="I">I（同一）</option>
                </select>
              </label>
              <label className="tp-rel-field">
                <span>起点</span>
                <select
                  aria-label="关系起点（支持者 / 反对者 / 个别判断）"
                  {...endpointColor(sources.find(o => keyOf(o) === newRelSrc))}
                  value={sources.some(o => keyOf(o) === newRelSrc) ? newRelSrc : ''}
                  onChange={(e) => { setRelationError(''); setNewRelSrc(e.target.value) }}
                >
                  <option value="">选择起点</option>
                  {sources.map((o) => (
                    <option {...endpointColor(o)} key={keyOf(o)} value={keyOf(o)}>
                      {o.label}
                    </option>
                  ))}
                </select>
              </label>
              <label className="tp-rel-field">
                <span>终点</span>
                <select
                  aria-label="关系终点（被支持的结论 / 被反对者 / 一般判断）"
                  {...endpointColor(targets.find(o => keyOf(o) === newRelDst))}
                  value={targets.some(o => keyOf(o) === newRelDst) ? newRelDst : ''}
                  onChange={(e) => { setRelationError(''); setNewRelDst(e.target.value) }}
                >
                  <option value="">选择终点</option>
                  {targets.map((o) => (
                    <option {...endpointColor(o)} key={keyOf(o)} value={keyOf(o)}>
                      {o.label}
                    </option>
                  ))}
                </select>
              </label>
              <button
                type="button"
                className="btn btn-primary tp-add-btn"
                disabled={submitting}
                onClick={handleAddDraftRelation}
              >
                添加关系
              </button>
              {relationError && <span className="tp-relation-error notice notice-error" role="alert">{relationError}</span>}
            </div>
            <p className="tp-hint">
              {relationHint(newRelKind)}{' '}
              嵌套关系请先添加内层关系，再在允许的起点或终点选择带 # 的关系。
            </p>
          </>}
        </>}
        {(draftRelations.length > 0 || (canAnnotate && propositionDraftElements.length >= 2)) && (
          <div className="tp-live-graph">
            <h3>当前关系图</h3>
            <PracticeGraph points={points} rows={rows} />
          </div>
        )}
      </section>
    )}

    {canShowAnswer && (
      <div className="tp-draft">
        {elementsOnly && <p className="tp-hint">本练习只需标注要素。</p>}
        <div className="tp-draft-head">
          <span className="tp-draft-label">{standard ? '标准标注' : '我的作答'}</span>
          <span className="tp-draft-count">要素 {draftElements.length}</span>
           {!elementsOnly && <span className="tp-draft-count">关系 {draftRelations.length}</span>}
          {draftElements.length === 0 && draftRelations.length === 0 ? (
            <span className="tp-draft-note">
              {locked
                ? (elementsOnly ? '本次作答未包含要素。' : '本次作答未包含要素与关系标注。')
                : '选中原文并添加要素后，会在这里显示。'}
            </span>
          ) : !standard && draftDirty && canAnnotate ? (
            <span className="next-step-note">提交时会先保存当前作答。</span>
          ) : null}
        </div>
        {(draftElements.length > 0 || draftRelations.length > 0) && (
          <div className="tp-draft-cols" data-elements-only={elementsOnly || undefined}>
            <div>
              <h4>{standard ? '标准要素' : '本人作答要素'}（{draftElements.length}）</h4>
              {draftElements.length === 0 ? (
                <p className="tp-hint">尚无要素标注。</p>
              ) : (
                <ul className="tp-item-list" tabIndex={0} aria-label={standard ? '标准要素' : '本人作答要素'}>
                  {draftElements.map((el) => (
                    <li key={el.elementId} className="tp-item" data-overlap={overlappingIds.has(el.elementId) || undefined}>
                      <div className="tp-item-head">
                        <span className="tp-tag">p{el.displayNo}</span>
                        {overlappingIds.has(el.elementId) && <strong className="tp-overlap-label">区间重叠</strong>}
                        <strong data-element={elementGroup(el.typeCode)}>{typeLabel(el.typeCode, LABEL_DICTIONARY.labels)}</strong>
                        <code className="tp-range">
                          [{el.start16}, {el.end16})
                        </code>
                        {canAnnotate && (
                          <>
                          <button type="button" className="btn btn-ghost tp-remove"
                            disabled={submitting}
                            onClick={() => {
                              selectUnit(el)
                              typeSelect.current?.focus()
                            }}>
                            修改类型
                          </button>
                          <button
                            type="button"
                            className="btn btn-ghost"
                            disabled={submitting}
                            onClick={() => handleRemoveDraftElement(el.elementId)}
                          >
                            删除
                          </button>
                          </>
                        )}
                      </div>
                      <p className="tp-quote">「{elementQuote(el, reasoningText)}」</p>
                    </li>
                  ))}
                </ul>
              )}
            </div>
            {!elementsOnly && <div>
              <h4>{standard ? '标准关系' : '本人作答关系'}（{draftRelations.length}）</h4>
              {draftRelations.length === 0 ? (
                <p className="tp-hint">尚无关系标注。</p>
              ) : (
                <ul className="tp-item-list" tabIndex={0} aria-label={standard ? '标准关系' : '本人作答关系'}>
                  {draftRelations.map((r) => (
                    <li key={r.relationId} className="tp-item tp-relation-item">
                      <div className="tp-item-head">
                        <span className="tp-tag" data-relation={r.kind}>{r.relationId}</span>
                        <strong>
                          {r.kind} · {r.expression}
                        </strong>
                        {canAnnotate && (
                          <button
                            type="button"
                            className="btn btn-ghost tp-remove"
                            disabled={submitting}
                            onClick={() => handleRemoveDraftRelation(r.relationId)}
                          >
                            删除
                          </button>
                        )}
                      </div>
                      <p className="tp-quote">
                        {relationReadable(r, draftElements, draftRelations, reasoningText)}
                      </p>
                    </li>
                  ))}
                </ul>
              )}
            </div>}
          </div>
        )}
      </div>
    )}
  </>
}
