import { useEffect, useRef, useState } from 'react'
import { useActorId } from '../../../api/useActor'
import { platform } from './platform'
import { templates, templateInputs, dependencies, choices, depths, keyOf, type Endpoint, locked, matches, names, prepare } from './model'
import type { Draft, Kind, Scope, Source } from './model'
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
  const [busy, setBusy] = useState(true)
  const [message, setMessage] = useState('')
  const [template,setTemplate] = useState(0)
  const [kind, setKind] = useState<Kind>('S')
  const [ids, setIds] = useState<(Endpoint | undefined)[]>([undefined,undefined])
  const [exception, setException] = useState('')
  const [confirm, setConfirm] = useState('')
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

  function invalidate() {
    setLayout(undefined)
    setEmpty(false)
  }

  async function graph(step: 'refresh' | 'review' | 'submit') {
    if (!draft || busy || block || (step !== 'refresh' && !layout)) return
    const request = generation.current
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
      setMessage(step === 'review' ? '已记录人工核查' : '请核对图示、方向与关系列表')
    } catch (err) {
      if (generation.current !== request) return
      invalidate()
      setDraft(undefined)
      setMessage(String(err) + '。输入已保留，请读取最新草稿并重新核查。')
    } finally {
      if (generation.current === request) setBusy(false)
    }
  }

  function select(next: Kind, values: (Endpoint | undefined)[] = [undefined,undefined]) {
    setKind(next)
    setIds(next === 'J' || next === 'I' ? values.filter(Boolean) : values)
    setException('')
    setConfirm('')
  }

  // 每次成功写入后仅以 GET 的完整草稿更新列表和下一次 If-Match。
  async function reload(success = '已读取最新草稿') {
    invalidate()
    const request = ++generation.current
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
      setMessage((success === '已读取最新草稿' ? '' : success + '，回读失败。') + String(error))
    } finally {
      if (request === generation.current) setBusy(false)
    }
  }

  useEffect(() => {
    void reload()
    return () => { generation.current++ }
  }, [])

  async function write(id?: string) {
    if (!draft || busy || block) return
    const request = generation.current
    setBusy(true)
    try {
      if (id) {
        if (!source.remove || dependencies(draft.relations,id).length) return
        await source.remove(s,draft,id)
      } else {
        await source.add(s,draft,prepare(s,draft,kind,ids.map(o => o ?? ''),exception,confirm))
        select(kind)
      }
      if (generation.current === request) await reload(id ? '已删除，可重新录入' : '已保存关系')
    } catch (error) {
      const status = (error as {status?: number}).status
      if (status !== undefined && status !== 422) {
        invalidate()
        setDraft(undefined)
      }
      setMessage(status === 412 ? '草稿已变更，输入已保留。请读取最新草稿，核对后再保存。' : String(error))
    } finally {
      setBusy(false)
    }
  }

  const version = draft as (Draft & Revision) | undefined
  const reviewed = !!layout && version && version.graphReviewedRevision === version.graphRevision &&
    version.graphReviewedBy === s.actor
  return <section className="rr-editor">
    <header><div><small>{source === platform ? '本人草稿 · ' + s.actor + ' · ' + s.workId : '演示夹具 · 仅当前标签页'}　/　{s.activePRev || '未冻结'}</small>
      <h2>关系标注</h2></div>
      <button disabled={busy} onClick={() => void reload()}>读取最新草稿</button></header>
    <p role="status">{busy ? '处理中…' : message} {busy ? '' : block}</p>
    {draft && points.length>0 && <>
    <DraftMap points={points} rows={rows} levels={levels}
      selected={keys} available={available} pick={pick} disabled={busy || !!block}
      prompt={block ? '只读' : names[kind]+' · '+(group ? '点选或取消成员' : !ids[0] ? '选择起点' : '选择或更换终点')}/>
    {!block && <header className="rr-map-tools">
      <strong>{kind}({slots.map(o=>o?.label.split('　')[0] ?? '___').join(', ')})</strong>
      <button disabled={busy} onClick={()=>select(kind)}>清空端点</button>
      <button disabled={busy || stale || pending.length<2} onClick={()=>void write()}>保存图中关系</button>
    </header>}
    </>}
    <div className="rr-cols">
      <article><h3>新增关系</h3>
        <fieldset disabled={busy || !!block}>
          <nav>{(Object.keys(names) as Kind[]).map(k =>
            <button key={k} aria-pressed={k === kind} onClick={() => select(k)}>{k} {names[k]}</button>)}</nav>
          <details className="rr-template">
            <summary>按嵌套模板填入端点</summary>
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
                    pattern.outer==='A' ? [undefined,endpoint] : [endpoint,undefined])}>
                  {chosen?'✓ ':''}#{r.seq} {r.expression}
                </button>
              })}
            </>}
          </details>
          <div className="rr-template">
            <b>{kind}({slots.map(o => o?.label.split('　')[0] ?? '___').join(', ')})</b>
            <small>{{S:'S(J, pj) 或 S(M, pj)',A:'A(po, S)',M:'M(J, pg) · 组合成员须全为个别判断',
              J:'J(M1, M2, …) · 可混选命题',I:'I(p1, p2, …) · 仅同义命题'}[kind]}</small>
            {kind !== 'I' && <small>多层嵌套请先保存内层，再按 # 序号引用。</small>}
            {rows.some(r => r.kind === 'I') && kind !== 'I' && <small>同一组只列出最大序号命题。</small>}
          </div>
          {stale && <p role="alert">所选端点已失效，请重新选择。<button onClick={() => select(kind)}>清空选择</button></p>}
          {group ? <><p>至少选两项，命题在前，关系在后</p>
            {options[0].map(o => <label key={keyOf(o)}><input type="checkbox"
              checked={keys.includes(keyOf(o))} onChange={e => select(kind,e.target.checked ?
                [...ids,o] : ids.filter(x => x && keyOf(x) !== keyOf(o)))}/>
              {o.label}</label>)}</> :
            options.map((list,i) => <label key={i}>
              {kind === 'M' ? ['个别判断','一般判断'][i] : kind === 'A' ? ['反对者','被反对者'][i] : ['支持者','被支持者'][i]}
              <select value={keys[i]} onChange={e => select(kind,ids.map((id,j) => i === j ?
                list.find(o => keyOf(o) === e.target.value) : id))}>
                <option value="">请选择{list.some(o => o.kind === 'RELATION') ? '命题或已存关系' : '命题'}</option>
                {list.map(o => <option key={keyOf(o)} value={keyOf(o)} disabled={keys[1-i] === keyOf(o)}>
                  {o.label}</option>)}
              </select>
            </label>)}
          {(kind === 'S' || kind === 'A') && <>
            <label>例外理由 · 支持与反对并存时必填<input maxLength={500} value={exception} onChange={e => setException(e.target.value)}/></label>
            <label>确认理由 · 跨类型反对或不典型支持时必填<input maxLength={500} value={confirm} onChange={e => setConfirm(e.target.value)}/></label>
          </>}
          {!stale && pending.length >= 2 && pendingDepth > 1 && <Tree rows={rows} points={points}
            depth={pendingDepth} row={{kind,operands:pending.map(({kind,id},i) => ({
              kind,id,role:group ? 'MEMBER' : i ? 'TARGET' : 'SOURCE'
            }))}}/>}
          <button className="rr-save" onClick={() => void write()}>保存关系</button>
        </fieldset>
      </article>
      <article><h3>关系列表　{draft?.relations.length ?? '—'}</h3>
        {draft && <div className="rr-template">本地统计 · 最深 {Math.max(0,...levels.values())} 层　超过 5 层 {deep.length} 条
          <small>按每条关系的最长引用路径计层，命题不计层。</small>
          {warnings.map(({r,w}) => <button type="button" key={r.relationId+w.code} onClick={() => focusRelation(r.seq)}>#{r.seq} {w.message}　</button>)}
          {deep.filter(r => !r.warnings?.some(w => w.code === 'NESTING_TOO_DEEP')).map(r => <button type="button" key={r.relationId} onClick={() => focusRelation(r.seq)}>#{r.seq} 层级过深，建议拆分　</button>)}
        </div>}
        {!source.remove && <small>当前组件尚未接入删除接口</small>}
        {draft?.relations.length === 0 && <p>草稿暂无关系</p>}
        {draft?.relations.map(r => {
          const refs = dependencies(draft.relations,r.relationId)
          return <div id={'rr-'+r.seq} className="rr-row" tabIndex={-1} key={r.relationId}>
            <button disabled={busy || !!block || !!refs.length || !source.remove}
              onClick={() => void write(r.relationId)}>删除</button>
            <small>#{r.seq}　{names[r.kind]}</small><strong>{r.expression}</strong>
            <Tree row={r} rows={rows} points={points} depth={levels.get(r.relationId)!}/>
            {r.warnings?.map(w => <p key={w.code}>服务端提示 · {w.message}</p>)}
            {r.exceptionReason && <p>例外理由　{r.exceptionReason}</p>}
            {r.confirmationReason && <p>确认理由　{r.confirmationReason}</p>}
            {!!refs.length && <p>被 {refs.map(x => '#'+x.seq).join('、')} 引用，禁止删除</p>}
          </div>
        })}
      </article>
    </div>
    {source === platform && version && !version.submitted && <article style={{marginTop:18}}>
      <header><h3>提交前核查　·　图版本 {version.graphRevision}</h3>
        <button disabled={busy || !!block} onClick={() => void graph('refresh')}>刷新预览</button>
      </header>
      {layout ? <>
        <GraphPreview layout={layout}/>
        <p>● 支持　○ 反对　⊕ 组合或匹配　/ 同一</p>
        <button disabled={busy || !!block || !!reviewed} onClick={() => void graph('review')}>
          {reviewed ? '已核查当前图示' : '我已核查当前图示'}</button>
        {!version.relations.length && <label><input type="checkbox" checked={empty}
          disabled={busy || !reviewed} onChange={e => setEmpty(e.target.checked)}/>确认本案无关系</label>}
        <button className="rr-save" disabled={busy || !!block || !reviewed || (!version.relations.length && !empty)}
          onClick={() => void graph('submit')}>提交并锁定草稿</button>
      </> : <p>请刷新预览并核查。修改关系或重新读取后需再次核查。</p>}
    </article>}
  </section>
}
