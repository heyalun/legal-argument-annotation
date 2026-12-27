import { createRoot } from 'react-dom/client'
import { RelationEditor } from './Editor'
import '../../../styles.css'
import '../paper/theme.css'
import { dependencies, type Draft, type Scope, type Source } from './model'

const points = [
  ['SF','买方已签收货物。'], ['SF','卖方已按约交付。'], ['GM-L','买受人应按约支付价款。'],
  ['SM-C','合同约定签收后付款。'], ['SF','买方已收到货物。']
].map(([type,text],i) => ({ id:'P'+(i+1), seq:i+1, type, text }))
const scope: Scope = {
  actor:'demo', workId:'sample', draftId:'demo-draft', activePRev:'P-03',
  state:'PENDING_RELATION_ANNOTATION', canAnnotate:true,
  frozen:{ workId:'sample', pRev:'P-03', status:'ACTIVE', points }
}
const initial: Draft = {
  ownerId:'demo', workId:'sample', draftId:'demo-draft', etag:'1', kind:'RELATION',
  operation:'ANNOTATE_RELATION', submitted:false, boundPRev:'P-03',
  relations:[
    { relationId:'R1', seq:1, kind:'J', pRev:'P-03', expression:'J(p1, p4)',
      operands:['P1','P4'].map(id => ({id, role:'MEMBER', kind:'PROPOSITION'})) },
    { relationId:'R2', seq:2, kind:'M', pRev:'P-03', expression:'M(J(p1, p4), p3)',
      operands:[{id:'R1',role:'SOURCE',kind:'RELATION'},{id:'P3',role:'TARGET',kind:'PROPOSITION'}] }
  ]
}
const key = 'port37.fixture.1'
function read(): Draft {
  return JSON.parse(sessionStorage.getItem(key) ?? JSON.stringify(initial))
}
function save(d: Draft) {
  if (read().etag !== d.etag) throw Object.assign(Error(),{ status:412 })
  sessionStorage.setItem(key,JSON.stringify({...d,etag:String(Number(d.etag)+1)}))
}
const fixture: Source = {
  async read() { return read() },
  async add(_,d,body) {
    const seq = Math.max(0,...d.relations.map(r => r.seq))+1
    const expression = body.kind+'('+body.operands.map(o => o.kind === 'RELATION' ? d.relations.find(r => r.relationId === o.id)!.expression : 'p'+points.find(p => p.id === o.id)!.seq).join(', ')+')'
    save({...d,relations:[...d.relations,{...body,seq,expression,relationId:'demo-'+d.etag}]})
  },
  async remove(_,d,id) {
    if (dependencies(d.relations,id).length) throw Error('存在引用')
    save({...d,relations:d.relations.filter(r => r.relationId !== id).map((r,i) => ({...r,seq:i+1}))})
  }
}
createRoot(document.getElementById('root')!).render(<RelationEditor scope={scope} fixture={fixture}/>)
