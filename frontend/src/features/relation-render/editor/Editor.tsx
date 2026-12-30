import { SuccessNotice } from '../../platform/ActionFeedback'
import { ActionHint } from '../../platform/ActionHint'
import { FrozenChoices, readingText } from './FrozenChoices'
import { elementGroup } from '../../../elementGroup'
import { ErrorNotice, PageHeader } from '../../platform/ui'
import { useActionTarget } from '../../platform/ActionFeedback'
import { Link } from '../../../router'
import { useEffect, useId, useRef, useState } from 'react'
import { getActorId } from '../../../api/client'
import { useUnsavedChanges } from '../../../router'
import { useActorId } from '../../../api/useActor'
import { confirmAction } from '../../platform/confirm'
import { platform } from './platform'
import { templates, templateInputs, dependencies, choices, depths, keyOf, type Endpoint, locked, matches, names, prepare } from './model'
import type { Draft, Input, Kind, Scope, Source } from './model'
import { GraphPreview } from './GraphPreview'
import { advance, type Layout, type Revision } from './workflow'
import { DraftMap } from './DraftMap'
import { Tree } from './Tree'
import './editor.css'

function focusRelation(seq: number) {
  const row = document.getElementById('rr-' + seq)
  row?.focus({ preventScroll: true })
  row?.scrollIntoView({ block: 'center' })
}

export function RelationEditor({ scope, fixture }: { scope: Scope; fixture?: Source }) {
  const actor = useActorId()
  if (!scope.actor || (!fixture && scope.actor !== actor)) return <p>请重新加载当前主体的工作项</p>
  if (!scope.draftId) return <p>尚未选择本人草稿，请从工作项传入草稿 ID</p>
  const key = JSON.stringify([scope.actor, scope.workId, scope.draftId, scope.activePRev,
    scope.state, scope.canAnnotate, scope.frozen?.workId, scope.frozen?.pRev, scope.frozen?.status, !!fixture])
  return <Session key={key} s={scope} source={fixture ?? platform} />
}

function Session({ s, source }: { s: Scope; source: Source }) {
  const [draft, setDraft] = useState<Draft>()
  const [layout, setLayout] = useState<Layout>()
  const [empty, setEmpty] = useState(false)
  const submitHintId = useId()
  const [busy, setBusy] = useState(true)
  const actionTarget = useActionTarget()
  const [operationError, setOperationError] = useState('')
  const [message, setMessage] = useState('')
  const [saveError, setSaveError] = useState('')
  const [template,setTemplate] = useState(0)
  const [kind, setKind] = useState<Kind>('S')
  const [ids, setIds] = useState<(Endpoint | undefined)[]>([undefined,undefined])
  const [change, setChange] = useState<{
    kind: Kind
    values: (Endpoint | undefined)[]
    templateLabel?: string
  }>()
  const dialog = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    if (change) dialog.current?.showModal()
    else dialog.current?.close()
  }, [change])
  const [exception, setException] = useState('')
  const [confirm, setConfirm] = useState('')
  const hasReason = !!(exception.trim() || confirm.trim())
  const unsaved = ids.some(Boolean) || hasReason
  useUnsavedChanges(unsaved, '当前关系尚未保存。确定丢弃端点和理由并离开吗？',
    () => source !== platform || getActorId() === s.actor)
  const generation = useRef(0)
  const group = kind === 'I' || kind === 'J'
  const block = draft ? locked(s,draft) : '请读取最新草稿'
  const points = s.frozen?.workId === s.workId && s.frozen?.pRev === s.activePRev &&
    s.frozen?.status === 'ACTIVE' ? s.frozen.points : []

  const rows = draft?.relations ?? []
  const pattern=templates[template]
  const inner=templateInputs(template,points,rows)
  const levels = depths(rows)
  const deep = rows.filter(r => levels.get(r.relationId)! > 5)
  const warnings = rows.flatMap(r => (r.warnings ?? []).map(w => ({r,w})))
  const options = [false,true].map(target => choices(points,rows,kind,target))
  const keys = ids.map(o => o ? keyOf(o) : '')
  const selected = group ? options[0].filter(o => keys.includes(keyOf(o))) :
    options.map((list,i) => list.find(o => keyOf(o) === keys[i]))
  const stale = group ? selected.length !== ids.length : selected.some((o,i) => !o && ids[i])
  const slots = [...selected]
  while (slots.length < 2) slots.push(undefined)

  const slot = group || !ids[0] ? 0 : 1
  const available = options[slot].filter(o => group || keyOf(o) !== keys[1-slot])
  function pick(o: Endpoint) {
    if (group) {
      select(kind, keys.includes(keyOf(o)) ? ids.filter(x => x && keyOf(x)!==keyOf(o)) : [...ids,o])
    } else {
      select(kind, ids.map((old,i) => i===slot ? o : old))
    }
  }

  const pending = selected.flatMap(o => o ? [o] : [])
  const pendingDepth = 1 + Math.max(0,...pending.map(o => o.kind === 'RELATION' ? levels.get(o.id)! : 0))

  // 原文、端点选择和草稿图共用同一个待保存结构。
  let prepared: Input | undefined
  let hint = ''
  if (draft && !block) {
    if (stale) hint = '所选端点已失效，请重新选择。'
    else if (pending.length < 2) {
      hint = group ? `已选 ${pending.length} 项，请至少选择两个不同的成员。`
        : selected[0] ? '请选择终点。' : selected[1] ? '请选择起点。' : '请选择起点和终点。'
    } else {
      try {
        prepared = prepare(s, draft, kind, ids.map(o => o ?? ''), exception, confirm)
      } catch (error) {
        hint = error instanceof Error ? error.message : String(error)
      }
    }
  }
  const sameMembers = prepared && group ? rows.find(row =>
    (row.kind === 'J' || row.kind === 'I') && row.kind !== kind &&
    row.operands.length === keys.length && row.operands.every(op => keys.includes(keyOf(op)))
  ) : undefined
  const memberNote = sameMembers
    ? `这些成员已有${names[sameMembers.kind]}关系 #${sameMembers.seq}。请核对是否还需要${names[kind]}关系。`
    : ''
  const saveHint = unsaved || (!rows.length && !message) ? hint || memberNote : ''
  const version = draft as (Draft & Revision) | undefined
  const hasReview = !!version && version.graphReviewedRevision === version.graphRevision &&
    version.graphReviewedBy === s.actor && version.graphDirty === false &&
    version.graphRefreshedRevision === version.graphRevision
  const reviewed = !!layout && hasReview

  function invalidate() {
    setLayout(undefined)
    setEmpty(false)
  }

  async function graph(step: 'refresh' | 'review' | 'submit') {
    if (!draft || busy || block || (step !== 'refresh' && !layout) || (step === 'submit' && unsaved)) return
    if (step === 'submit' && !(await confirmAction('提交后本人草稿将锁定，不能继续修改。', {
      title: '提交关系标注', confirmLabel: '确认提交', cancelLabel: '继续核对',
    }))) return
    if (step === 'refresh' && hasReview &&
        !(await confirmAction('刷新预览会清除当前图示的人工核查记录，提交前需要重新核查。确定刷新吗？', {
          title: '刷新预览',
          confirmLabel: '清除核查并刷新',
          cancelLabel: '暂不刷新',
          danger: true,
        }))) return
    const request = generation.current
    setOperationError('')
    setBusy(true)
    try {
      const result = await advance(s,draft as Draft & Revision,step,empty)
      if (generation.current !== request) return
      if (!result) {
        await reload('已提交，草稿只读')
        return
      }
      setDraft(result.draft)
      if (result.layout) setLayout(result.layout)
      setEmpty(false)
      setMessage(step === 'review' ? '已记录人工核查' : '核查图示已生成。')
    } catch (err) {
      if (generation.current !== request) return
      invalidate()
      setDraft(undefined)
      setOperationError(String(err) + '。输入已保留，请读取最新草稿并重新核查。')
    } finally {
      if (generation.current === request) setBusy(false)
    }
  }

  function select(next: Kind, values: (Endpoint | undefined)[] = [undefined,undefined], templateLabel?: string) {
    const replacesSelection = templateLabel && keys.some((key, i) =>
      key && (!values[i] || keyOf(values[i]) !== key))
    if (hasReason || (unsaved && (next !== kind || replacesSelection))) {
      setChange({ kind: next, values, templateLabel })
      return
    }
    resetInput(next, values)
  }

  function resetInput(next: Kind, values: (Endpoint | undefined)[] = [undefined,undefined]) {
    setMessage('')
    setSaveError('')
    setKind(next)
    setIds(next === 'J' || next === 'I' ? values.filter(Boolean) : values)
    setException('')
    setConfirm('')
  }

  // 每次成功写入后仅以 GET 的完整草稿更新列表和下一次 If-Match。
  async function reload(success = '已读取最新草稿') {
    invalidate()
    setSaveError('')
    const request = ++generation.current
    setOperationError('')
    setBusy(true)
    try {
      const next = await source.read(s)
      if (request !== generation.current) return
      if (!matches(s,next)) throw Error('草稿所有者、用途或版本不符')
      depths(next.relations)
      setDraft(next)
      setMessage(success)
    } catch (error) {
      if (request !== generation.current) return
      setDraft(undefined)
      setOperationError((!success || success === '已读取最新草稿' ? '' : success + '，回读失败。') + String(error))
    } finally {
      if (request === generation.current) setBusy(false)
    }
  }

  useEffect(() => {
    void reload('')
    return () => { generation.current++ }
  }, [])

  async function write(id?: string) {
    if (!draft || busy || block || (!id && !prepared)) return
    if (id && !(await confirmAction('将删除 ' + (rows.find(r => r.relationId === id)?.expression || '这条关系') + '，并清除当前图示核查状态。', {
      title: '删除关系？', confirmLabel: '删除关系', cancelLabel: '取消', danger: true,
    }))) return
    if (!id && kind === 'I') {
      const members = pending.map(o => o.label.split('　')[0]).join('、')
      if (!(await confirmAction(`${memberNote}确认 ${members} 表达相同含义，且不存在一方是另一方具体化的情况吗？`, {
        title: '确认同一关系',
        confirmLabel: '确认并保存',
        cancelLabel: '再核对一下',
      }))) return
    }
    setSaveError('')
    const request = generation.current
    setOperationError('')
    setBusy(true)
    try {
      if (id) {
        if (!source.remove || dependencies(draft.relations,id).length) return
        await source.remove(s,draft,id)
      } else if (prepared) {
        await source.add(s,draft,prepared)
        resetInput(kind)
      }
      if (generation.current === request) await reload(id ? '已删除，可重新录入' : '已保存关系')
    } catch (error) {
      const status = (error as {status?: number}).status
      if (!id && (status === undefined || status === 422)) {
        setSaveError(error instanceof Error ? error.message : String(error))
        return
      }
      if (status !== undefined && status !== 422) {
        invalidate()
        setDraft(undefined)
      }
      setOperationError(status === 412 ? '草稿已变更，输入已保留。请读取最新草稿，核对后再保存。' : String(error))
    } finally {
      setBusy(false)
    }
  }

  const symbols = {S:'●',A:'○',J:'⊕',M:'⊕',I:'/'}
  const instructions = {
    S:'起点为结论提供支持，终点是被支持的命题。', A:'起点提出反对，终点是被反对的命题或支持关系。',
    J:'选择至少两个需共同使用的成员，可引用已保存的匹配关系。', I:'选择至少两个同义命题，具体化不属于同一。',
    M:'先选个别判断或其组合，再选择与之匹配的一般判断。',
  }
  function tone(o?: Endpoint) {
    const pt = o?.kind === 'PROPOSITION' && points.find(p => p.id === o.id)
    return pt ? elementGroup(pt.type) : undefined
  }
  return <div className="page rr-work">
    <PageHeader title="关系标注" subtitle={source !== platform ? '演示夹具 · 仅当前标签页' :
      <Link to={'/platform/works/'+encodeURIComponent(s.workId)} className="text-link" data-back>返回工作项概览</Link>}
      actions={<div className="pp-line">
        {version?.submitted ? <Link to="/platform" className="text-link" data-back>已提交 · 返回待办</Link> :
          version && !block && source === platform && <button type="button" className="btn btn-secondary" onClick={() => {
            const review = document.getElementById('review-graph')
            review?.focus({preventScroll:true})
            review?.scrollIntoView({block:'start'})
          }}>{reviewed ? '前往提交' : '前往图示核查'} ↓</button>}
        <button className="btn btn-secondary" disabled={busy} onClickCapture={actionTarget.capture}
          onClick={() => void reload()}>刷新草稿</button>
      </div>} />
    <section className="rr-editor">
    <ErrorNotice target={actionTarget} error={operationError || saveError} />
    <SuccessNotice target={actionTarget}>{!busy && !operationError && !saveError && message}</SuccessNotice>
    {(busy || block) && <div className="rr-status">
      <ActionHint state={busy ? 'pending' : version?.submitted || (draft && (!s.canAnnotate || s.state !== 'PENDING_RELATION_ANNOTATION')) ? 'readonly' : 'attention'}>
        {busy ? '处理中…' : version?.submitted ? '本人已提交，关系草稿已锁定。' : block}
      </ActionHint>
    </div>}
    <dialog ref={dialog} className="rr-switch-dialog" aria-labelledby="rr-change-title"
      aria-describedby="rr-change-info" onCancel={() => setChange(undefined)}>
      {change && <>
        <h3 id="rr-change-title">{change.templateLabel ? '应用嵌套模板' :
          change.kind === kind ? '更改关系端点' : '切换关系类型'}</h3>
        <p className="rr-change-target">
          {kind} {names[kind]} → {change.kind} {names[change.kind]}
          {change.templateLabel && <span> · {change.templateLabel}</span>}
        </p>
        <p id="rr-change-info">
          {ids.some(Boolean) && `已选 ${ids.filter(Boolean).length} 个端点。`}
          {change.kind !== kind || change.templateLabel ? '继续将替换当前端点。' : ''}
          {hasReason && '已填的理由将被清空。'}已保存的关系不受影响。
        </p>
        <div className="rr-change-actions">
          <button type="button" onClick={() => setChange(undefined)}>取消</button>
          <button type="button" disabled={busy || !!block} onClick={() => {
            resetInput(change.kind, change.values)
            setChange(undefined)
          }}>{change.templateLabel ? '应用模板' : change.kind === kind ? '确认更改' : '确认切换'}</button>
        </div>
      </>}
    </dialog>

    {draft && <div className="rr-top">
      <FrozenChoices points={points} keys={keys} group={group} slot={slot} revision={s.activePRev} submitted={version?.submitted}
        choose={block ? undefined : point => {
          if (busy) return undefined
          const endpoint: Endpoint = { kind:'PROPOSITION', id:point.id }
          const key = keyOf(endpoint)
          if (keys.includes(key) && !group) return () => select(kind,ids.map(o => o && keyOf(o) === key ? undefined : o))
          return available.some(o => keyOf(o) === key) ? () => pick(endpoint) : undefined
        }} />
      {!block && <article className="rr-form pp-paper">
        <header><h3>添加关系</h3><button type="button" className="rr-clean" disabled={busy || !unsaved} onClick={() => select(kind)}>清空端点</button></header>
    <nav className="rr-kinds" aria-label="关系类型">
      {(Object.keys(names) as Kind[]).map(k =>
        <button key={k} data-kind={k} type="button" disabled={busy || !!block}
          aria-pressed={k === kind} onClick={() => { if (k !== kind) select(k) }}><span aria-hidden="true">{symbols[k]}</span> {k} {names[k]}</button>)}
    </nav>

        <fieldset disabled={busy}>
          <p className="rr-rule">{instructions[kind]}</p>
          {rows.some(r => r.kind === 'I') && kind !== 'I' && <small>同一组只列出最大序号的命题。</small>}
          {group ? <div className="rr-members" aria-label="可选成员">
            {options[0].map(o => <label key={keyOf(o)} title={o.label} data-element={tone(o)}><input type="checkbox"
              checked={keys.includes(keyOf(o))} onChange={() => pick(o)}/>{o.label.split('　')[0]}</label>)}
          </div> : options.map((list,i) => <label key={i} className="rr-end" data-element={tone(selected[i])}>
              <b>{kind === 'M' ? ['个别判断','一般判断'][i] : kind === 'A' ? ['反对者','被反对者'][i] : ['支持者','被支持者'][i]}</b>
              <select value={keys[i]} onChange={e => select(kind,ids.map((id,j) => i === j ?
                list.find(o => keyOf(o) === e.target.value) : id))}>
                <option value="">{i ? '选择终点' : '选择起点'}{list.some(o => o.kind === 'RELATION') ? '（可选已存关系）' : ''}</option>
                {list.map(o => <option key={keyOf(o)} value={keyOf(o)} disabled={keys[1-i] === keyOf(o)} data-element={tone(o)}>
                  {readingText(o.label)}</option>)}
              </select>
              {selected[i] && <span className="rr-reading">{readingText(selected[i]!.label).split('　').slice(1).join('　') || selected[i]!.label}</span>}
            </label>)}
          {(hint.includes('例外理由') || exception) && <label>例外理由 · 同向支持与反对并存<input maxLength={500} value={exception} onChange={e => { setSaveError(''); setException(e.target.value) }}/></label>}
          {(hint.includes('确认理由') || confirm) && <label>确认理由 · 跨类型反对或不典型支持<input maxLength={500} value={confirm} onChange={e => { setSaveError(''); setConfirm(e.target.value) }}/></label>}
          {!stale && pending.length >= 2 && pendingDepth > 1 && <Tree rows={rows} points={points}
            depth={pendingDepth} row={{kind,operands:pending.map(({kind,id},i) => ({
              kind,id,role:group ? 'MEMBER' : i ? 'TARGET' : 'SOURCE'
            }))}}/>}
          <div className="rr-commit">
            <div>
              <strong>{kind}({slots.map(o=>o?.label.split('　')[0].split(' · ')[0] ?? '…').join(', ')})</strong>
              {!busy && saveHint && <div className="rr-save-hint"><ActionHint>{saveHint}</ActionHint></div>}
            </div>
            <button className="rr-save" disabled={busy || !prepared} onClickCapture={actionTarget.capture} onClick={() => void write()}>保存关系</button>
          </div>
          {rows.length > 0 && <details className="rr-template">
            <summary>按嵌套模板填入端点</summary>
            <p>先保存内层关系，再选外层类型。要修改内层，请先删除引用它的外层关系。</p>
            <select aria-label="嵌套模板" value={template} onChange={e=>setTemplate(Number(e.target.value))}>
              {templates.map((t,i)=><option key={t.label} value={i}>{i+1} · {t.label}</option>)}
            </select>
            {inner.length < (pattern.outer==='J'?2:1) ? <p>{pattern.hint}</p> : <>
              <small>{pattern.outer==='J'?'选择两条或更多匹配，再确认保存。':'点选已存关系填入内层，再选择另一端。'}</small>
              {inner.map(r=>{
                const endpoint:Endpoint={kind:'RELATION',id:r.relationId}
                const chosen=kind===pattern.outer && keys.includes(keyOf(endpoint))
                const members=kind==='J' ? ids.filter(o=>o && inner.some(v=>o.kind==='RELATION' && v.relationId===o.id)) : []
                return <button type="button" key={r.relationId} aria-pressed={chosen}
                  onClick={()=>select(pattern.outer,pattern.outer==='J' ?
                    chosen ? members.filter(o=>o?.id!==r.relationId) : [...members,endpoint] :
                    pattern.outer==='A' ? [undefined,endpoint] : [endpoint,undefined], pattern.label)}>
                  {chosen?'✓ ':''}#{r.seq} {r.expression}
                </button>
              })}
            </>}
          </details>}
        </fieldset>
      </article>}
    </div>}
    {draft && <div className="rr-cols">
    <DraftMap points={points} rows={rows} levels={levels}
      selected={keys.filter(Boolean)} available={available} pick={pick} disabled={busy || !!block}
      prompt={block ? '只读' : names[kind]+' · '+(group ? '点选或取消成员' : !ids[0] ? '选择起点' : '选择或更换终点')}/>
      <article className="rr-saved"><h3>已保存关系 · {rows.length} 条</h3>
        {(warnings.length > 0 || deep.length > 0) && <div className="rr-template">
          {warnings.map(({r,w}) => <button type="button" key={r.relationId+w.code} onClick={() => focusRelation(r.seq)}>#{r.seq} {w.message}　</button>)}
          {deep.filter(r => !r.warnings?.some(w => w.code === 'NESTING_TOO_DEEP')).map(r => <button type="button" key={r.relationId} onClick={() => focusRelation(r.seq)}>#{r.seq} 层级过深，建议拆分　</button>)}
        </div>}
        {!source.remove && <small>当前草稿不支持删除。</small>}
        {!rows.length && <p className="hint">{block ? '本次未标注关系。' : '选择端点并保存后，关系会显示在这里和草稿图中。'}</p>}
        {draft?.relations.map(r => {
          const refs = dependencies(draft.relations,r.relationId)
          return <div id={'rr-'+r.seq} className="rr-row" tabIndex={-1} key={r.relationId}>
            {!block && <button disabled={busy || !!refs.length || !source.remove}
              onClickCapture={actionTarget.capture} onClick={() => void write(r.relationId)}>删除</button>}
            <small>#{r.seq}　{names[r.kind]}</small><strong>{r.expression}</strong>
            <Tree row={r} rows={rows} points={points} depth={levels.get(r.relationId)!}/>
            {r.warnings?.map(w => <p key={w.code}>服务端提示 · {w.message}</p>)}
            {r.exceptionReason && <p>例外理由　{r.exceptionReason}</p>}
            {r.confirmationReason && <p>确认理由　{r.confirmationReason}</p>}
            {!!refs.length && <p>被 {refs.map(x => '#'+x.seq).join('、')} 引用，禁止删除</p>}
          </div>
        })}
      </article>
    </div>}
    {source === platform && version && !version.submitted && <article id="review-graph" tabIndex={-1} style={{marginTop:18}}>
      <header><h3>图示核查与提交</h3>
        <button disabled={busy || !!block} onClickCapture={actionTarget.capture} onClick={() => void graph('refresh')}>{layout || hasReview ? '刷新预览' : '生成核查图示'}</button>
      </header>
      {hasReview && <p className="notice notice-ok" role="status">图版本 {version.graphRevision} 已核查。重新刷新预览或增删关系后需再次核查。</p>}
      {layout ? <>
        <GraphPreview layout={layout}/>
        <p>● 支持　○ 反对　⊕ 组合或匹配　/ 同一　·　图版本 {version.graphRevision}</p>
        <div className="rr-commit">
        <button disabled={busy || !!block || !!reviewed} onClickCapture={actionTarget.capture} onClick={() => void graph('review')}>
          {reviewed ? '已核查当前图示' : '我已核查当前图示'}</button>
        {!version.relations.length && <label><input type="checkbox" checked={empty}
          disabled={busy || !reviewed} onChange={e => setEmpty(e.target.checked)}/>确认本案无关系</label>}
        <ActionHint id={submitHintId} state={busy ? 'pending' : !unsaved && reviewed && (version.relations.length || empty) ? 'ready' : 'attention'}>
          {busy ? '处理中…' : unsaved ? '请先保存关系或清空端点' : !reviewed ? '请先核查当前图示'
            : !version.relations.length && !empty ? '请勾选确认本案无关系' : '已核查，可以提交'}
        </ActionHint>
        <button className="rr-save" aria-describedby={submitHintId} disabled={unsaved || busy || !!block || !reviewed || (!version.relations.length && !empty)}
          onClickCapture={actionTarget.capture} onClick={() => void graph('submit')}>提交并锁定草稿</button></div>
      </> : <p>{hasReview ? '本页未加载预览，重新生成预览后需再次核查才能提交。' : '保存关系后生成图示，核对方向、嵌套和完整性，再提交锁定。'}</p>}
    </article>}
  </section></div>
}
