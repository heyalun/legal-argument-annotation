import type { Comparison } from './model.ts'

const row=(relationId:string,type:string,...args:string[])=>({
  relationId,expression:type+'('+args.join(', ')+')',signature:{type,operands:args.map(x=>'P'+x)}
})
const one=row('R-01','S','p1','p2')
const reverse=row('R-01','S','p2','p1')
const other=row('R-01','A','p1','p2')
const extra=row('R-02','S','p3','p2')
const shared=row('R-03','A','p3','p1')
const versions=[[one,extra,shared],[reverse,structuredClone(shared)],[other]].map((relations,i)=>({
  userId:'标注员 '+['甲','乙','丙'][i],draftId:'d_rel_'+(i+1),revision:4,
  submissionId:'sub_00'+(i+1),relations
}))
type Pair=Comparison['comparisons'][number]
function pair(a:number,b:number,...differences:Pair['differences']):Pair {
  return {leftUserId:versions[a].userId,rightUserId:versions[b].userId,
    leftDraftId:versions[a].draftId,rightDraftId:versions[b].draftId,differences}
}
const missing=(left:typeof extra)=>({code:'RELATION_MISSING_OR_EXTRA' as const,left,right:null})
export const sample:Comparison={
  workId:'示例 017',pRev:'pRev-03',versions,comparisons:[
    pair(0,1,{code:'DIRECTION_OR_TARGET_MISMATCH',left:one,right:reverse},missing(extra)),
    pair(0,2,{code:'RELATION_TYPE_MISMATCH',left:one,right:other},missing(extra),missing(shared)),
    pair(1,2,{code:'RELATION_TYPE_MISMATCH',left:reverse,right:other},missing(shared))
  ]
}
