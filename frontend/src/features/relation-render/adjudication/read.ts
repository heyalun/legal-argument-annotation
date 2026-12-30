import { apiRequest, getActorId } from '../../../api/client.ts'
import { check, citations, locate, sameBase, type Comparison, type Context, type Frozen, type Report } from './model.ts'

type Work = {workId:string; taskId:string; docId:string; dRev:string; gRev:string; state:string
  activePRev:string; rRev:string|null; relationSubmissionDigest:string; etag:string}
type Issue = {issueId:string; title:string; status:string; sourceAdjudicatorId?:string}
type RecordView = {workId:string; round:string; adjudicatorId:string; exists:boolean; reportId:string|null
  submissionSetDigest:string|null; difficultIssues:Issue[]; handoverOpenIssues:Issue[]
  items:{recordId:string; method:string; sourceSubmissionId:string|null; relationId:string;
    versionUserIds:string[]; guideClauses:string[]; reason:string}[]}
type Draft = {workId:string; ownerId:string; draftId:string; kind:string; operation:string; boundPRev:string
  submitted:boolean; graphRevision:number; graphDirty:boolean; graphReviewedRevision:number|null
  graphReviewedBy:string|null; graphRefreshedRevision:number|null}

export async function read(actor:string,workId:string,alive:()=>boolean,requestedId?:string) {
  const root='annotation/works/'+encodeURIComponent(workId)
  function guard(){
    check(actor && workId && actor===getActorId() && alive())
  }
  function get<T>(path=''){
    guard()
    return apiRequest<T>(root+path)
  }
  const work=await get<Work>()
  const p=work.activePRev
  check(work.workId===workId && p && work.state==='PENDING_RELATION_ADJUDICATION')
  const [c,f,list,record,own]=await Promise.all([
    get<Context>('/reasoning-context'),get<Frozen>('/frozen-propositions?rev='+encodeURIComponent(p)),
    get<{workId:string;round:string;reports:Report[]}>('/relation-compare-reports'),
    get<RecordView>('/adjudication-records/RELATION'),
    get<{actorId:string;workId:string;drafts:Draft[]}>('/drafts')
  ])
  guard()
  check(c.workId===workId && c.taskId===work.taskId && c.docId===work.docId && c.dRev===work.dRev &&
    c.gRev===work.gRev && c.permissions.adjudicateRelation===true && c.archived===false && c.state===work.state)
  check(list.workId===workId && list.round==='RELATION' && record.workId===workId &&
    record.round==='RELATION' && record.adjudicatorId===actor && own.actorId===actor && own.workId===workId)
  check([record.items,record.difficultIssues,record.handoverOpenIssues].every(Array.isArray))
  const current=list.reports.filter(r=>r.current===true)
  const report=requestedId ? current.find(r=>r.reportId===requestedId)
    : current.find(r=>r.reportId===record.reportId) ?? current[0]
  if (requestedId) check(!!report)
  if(report) check(report.reportId && report.round==='RELATION' && report.taskId===c.taskId &&
    sameBase(report,c) && report.submissionSetDigest)
  guard()
  // 唯一 POST 为平台无副作用派生比对，不创建报告。
  const data:Comparison=report ?? await apiRequest(root+'/relation-compare',{method:'POST'})
  check(data.workId===workId && data.pRev===p)
  const rows=locate(data,report?.reportId ?? null)
  const quotes=await citations(c,f,p).catch(()=>null)
  const latest=await get<Work>()
  guard()
  check(work.etag && latest.etag===work.etag && latest.workId===workId && latest.activePRev===p &&
    latest.state===work.state && latest.relationSubmissionDigest===work.relationSubmissionDigest)
  const drafts=own.drafts.filter(d=>d.workId===workId && d.ownerId===actor && d.operation==='ADJUDICATE_RELATION'
    && d.kind==='RELATION' && d.boundPRev===p && d.submitted===false)
  const linked=!!report && record.exists===true && record.reportId===report.reportId &&
    record.submissionSetDigest===report.submissionSetDigest
  return {work,cRev:c.cRev,rows,quotes,versions:data.versions,record,linked,drafts,
    reportId:report?.reportId,expired:list.reports.filter(r=>r.current===false).length}
}
export type Snapshot=Awaited<ReturnType<typeof read>>

// 持续停留时也检查撤权和提交变化，不重算比对。
export async function stillCurrent(actor:string,data:Snapshot){
  const {work:w,reportId}=data
  const root='annotation/works/'+encodeURIComponent(w.workId)
  try {
    if(actor!==getActorId()) return false
    const [latest,list]=await Promise.all([
      apiRequest<Work>(root),
      apiRequest<{workId:string;reports:Report[]}>(root+'/relation-compare-reports')
    ])
    return actor===getActorId() && latest.workId===w.workId && latest.etag===w.etag &&
      latest.activePRev===w.activePRev && latest.state===w.state &&
      latest.relationSubmissionDigest===w.relationSubmissionDigest && list.workId===w.workId &&
      (reportId ? list.reports.some(r=>r.reportId===reportId && r.current===true) :
        !list.reports.some(r=>r.current===true))
  } catch { return false }
}
