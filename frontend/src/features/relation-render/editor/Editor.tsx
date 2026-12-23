import { useEffect, useRef, useState } from 'react'
import { useActorId } from '../../../api/useActor'
import { platform } from './platform'
import { dependencies, eligible, locked, matches, names, prepare } from './model'
import type { Draft, Kind, Scope, Source } from './model'
import { GraphPreview } from './GraphPreview'
import { advance, type Layout, type Revision } from './workflow'
import './editor.css'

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
  const [kind, setKind] = useState<Kind>('S')
  const [ids, setIds] = useState(['',''])
  const [exception, setException] = useState('')
  const [confirm, setConfirm] = useState('')
  const generation = useRef(0)
  const group = kind === 'I' || kind === 'J'
  const block = draft ? locked(s,draft) : '请读取最新草稿'
  const points = s.frozen?.workId === s.workId && s.frozen?.pRev === s.activePRev &&
    s.frozen?.status === 'ACTIVE' ? s.frozen.points : []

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

  function select(next: Kind, values = ['','']) {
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
        await source.add(s,draft,prepare(s,draft,kind,ids,exception,confirm))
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
    <div className="rr-cols">
      <article><h3>新增关系</h3>
        <fieldset disabled={busy || !!block}>
          <nav>{(Object.keys(names) as Kind[]).map(k =>
            <button key={k} aria-pressed={k === kind} onClick={() => select(k)}>{k} {names[k]}</button>)}</nav>
          {group ? <><p>至少选两项，按命题序号保存</p>
            {points.map(p => <label key={p.id}><input type="checkbox" disabled={!eligible(p,kind,false)}
              checked={ids.includes(p.id)} onChange={e => select(kind,e.target.checked ?
                [...ids.filter(Boolean), p.id] : ids.filter(id => id !== p.id))}/>
              p{p.seq} · {p.type}　{p.text}</label>)}</> :
            ids.map((value,i) => <label key={i}>
              {kind === 'M' ? ['个别判断','一般判断'][i] : kind === 'A' ? ['反对者','被反对者'][i] : ['支持者','被支持者'][i]}
              <select value={value} onChange={e => select(kind,ids.map((id,j) => i === j ? e.target.value : id))}>
                <option value="">请选择命题</option>
                {points.map(p => <option key={p.id} value={p.id} disabled={!eligible(p,kind,!!i) || ids[1-i] === p.id}>
                  p{p.seq} · {p.type}{value !== p.id && '　'+p.text}</option>)}
              </select>{points.find(p => p.id === value)?.text}
            </label>)}
          {(kind === 'S' || kind === 'A') && <>
            <label>例外理由 · 支持与反对并存时必填<input maxLength={500} value={exception} onChange={e => setException(e.target.value)}/></label>
            <label>确认理由 · 跨类型反对或不典型支持时必填<input maxLength={500} value={confirm} onChange={e => setConfirm(e.target.value)}/></label>
          </>}
          <button className="rr-save" onClick={() => void write()}>保存关系</button>
        </fieldset>
      </article>
      <article><h3>关系列表　{draft?.relations.length ?? '—'}</h3>
        {!source.remove && <small>当前组件尚未接入删除接口</small>}
        {draft?.relations.length === 0 && <p>草稿暂无关系</p>}
        {draft?.relations.map(r => {
          const refs = dependencies(draft.relations,r.relationId)
          return <div className="rr-row" key={r.relationId}>
            <button disabled={busy || !!block || !!refs.length || !source.remove}
              onClick={() => void write(r.relationId)}>删除</button>
            <small>#{r.seq}　{names[r.kind]}</small><strong>{r.expression}</strong>
            {r.operands.map(o => {
              const p = o.kind === 'PROPOSITION' && points.find(x => x.id === o.id)
              return <small key={o.kind+o.id}>{p ? 'p'+p.seq+' · '+p.type : o.id}　</small>
            })}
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
