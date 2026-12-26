import { check, locate, sameBase, type Report } from '../adjudication/model'
import { readComparisonResponse, type ComparisonLane, type RelationDiffCode } from './graphModel'

type Presence = { signature: Report['versions'][number]['relations'][number]['signature']
  presentVersionIds:string[]; absentVersionIds:string[]; majorityPresent:boolean|null }
type Binding = Pick<Report,'workId'|'taskId'|'docId'|'dRev'|'gRev'|'cRev'|'pRev'|'reportId'|'submissionSetDigest'>
type Lane = Pick<ComparisonLane,'versionId'|'renderInput'|'layout'> &
  Pick<Report['versions'][number],'userId'|'draftId'|'revision'> & {submissionId:string; cRev:string; docId:string}

// Only the host may supply this projection after checking the current actor's grants.
// Never derive versionId from display order, expression, or a bare relationId.
export type AuthorizedComparison = {
  actorId:string; binding:Binding; report:Report & {presence:Presence[]; diagnostics?:unknown}
  algorithmVersion:string; lanes:Lane[]
}

export function projectReport(input:AuthorizedComparison, actorId:string, workId:string) {
  const {binding:b, report:r, lanes}=input
  check(actorId && actorId===input.actorId && workId===b.workId && sameBase(b,r) &&
    r.current===true && r.round==='RELATION' && r.taskId && r.taskId===b.taskId &&
    r.reportId && r.reportId===b.reportId && r.pRev && r.pRev===b.pRev &&
    r.submissionSetDigest && r.submissionSetDigest===b.submissionSetDigest &&
    lanes.length===r.versions.length && input.algorithmVersion)
  const rows=locate(r,r.reportId)
  const byUser=new Map(lanes.map(l=>[l.userId,l]))
  check(byUser.size===lanes.length)
  const overlays=new Map<string,Map<string,Set<RelationDiffCode>>>()
  for (const v of r.versions) {
    const lane=byUser.get(v.userId)
    check(lane && v.submissionId && lane.submissionId===v.submissionId &&
      v.draftId===lane.draftId && v.revision===lane.revision &&
      lane.cRev===b.cRev && lane.docId===b.docId)
    const meta=lane.renderInput.meta
    check(meta.workId===workId && meta.gRev===b.gRev && meta.pRev===b.pRev && meta.dRev===b.dRev)
    const nodes=lane.renderInput.nodes.filter(n=>n.kind==='RELATION')
    const byId=new Map(nodes.map(n=>[n.id,n.expression]))
    check(nodes.length===v.relations.length && byId.size===nodes.length &&
      v.relations.every(row=>byId.get(row.relationId)===row.expression))
    overlays.set(v.userId,new Map())
  }
  for (const row of rows) {
    for (const [user,side] of [[row.a.userId,row.left],[row.b.userId,row.right]] as const) {
      if (!side) continue
      const map=overlays.get(user)!
      const codes=map.get(side.relationId) ?? new Set<RelationDiffCode>()
      codes.add(row.code)
      map.set(side.relationId,codes)
    }
  }
  function version(user:string) {
    const lane=byUser.get(user)
    check(lane)
    return lane.versionId
  }
  const presence=r.presence.map(p=>{
    const users=[...p.presentVersionIds,...p.absentVersionIds]
    check(users.length===lanes.length && new Set(users).size===lanes.length &&
      p.majorityPresent===(p.presentVersionIds.length===p.absentVersionIds.length ? null : p.presentVersionIds.length*2>lanes.length))
    for (const v of r.versions) {
      const exists=v.relations.some(x=>x.signature.type===p.signature.type &&
        JSON.stringify(x.signature.operands)===JSON.stringify(p.signature.operands))
      check(exists===p.presentVersionIds.includes(v.userId))
    }
    return {...p,presentVersionIds:p.presentVersionIds.map(version),absentVersionIds:p.absentVersionIds.map(version)}
  })
  const comparison=readComparisonResponse({
    algorithmVersion:input.algorithmVersion,preview:lanes.some(l=>l.renderInput.meta.preview),exportReady:false,
    lanes:lanes.map(({userId,versionId,renderInput,layout})=>{
      const map=overlays.get(userId)!
      const differences=Array.from(map,([relationId,codes])=>({relationId,codes:[...codes]}))
      const diffEdgeIds=layout.edges.filter(e=>e.relationIds.some(id=>map.has(id))).map(e=>e.id)
      return {versionId,renderInput,layout,differences,diffRelationIds:[...map.keys()],diffEdgeIds}
    })
  },workId)
  return {comparison,presence,diagnostics:r.diagnostics,rows}
}
