import { createRoot } from 'react-dom/client'
import { Board } from './WorkAdjudicationPage'
import '../../../styles.css'
import '../paper/theme.css'
import { citations, locate } from './model.ts'
import { sample } from './sample.ts'
import type { Snapshot } from './read.ts'

const base={workId:sample.workId,docId:'doc17',taskId:'task2',dRev:'d1',gRev:'g2',cRev:'c1',
  coordinateBasis:'REASONING_LOCAL',state:'PENDING_RELATION_ADJUDICATION'}
const texts=['双方约定于六月一日交货。','被告应承担迟延交付责任。','双方随后书面同意延期。']
const reasoningText=texts.join('')
async function preview(){
  const elements=await Promise.all(texts.map(async(text,i)=>{
    const start16=reasoningText.indexOf(text)
    const hash=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(text))
    return {elementId:'p'+(i+1),displayNo:i+1,start16,end16:start16+text.length,
      quoteHash:Array.from(new Uint8Array(hash),x=>x.toString(16).padStart(2,'0')).join('')}
  }))
  const quotes=await citations({...base,reasoningText,archived:false,permissions:{adjudicateRelation:true}},
    {...base,elements,pRev:sample.pRev,status:'ACTIVE'},sample.pRev)
  const data:Snapshot={
    work:{...base,activePRev:sample.pRev,rRev:null,relationSubmissionDigest:'demo',etag:'1'},
    versions:sample.versions,rows:locate(sample,'cr_demo'),quotes,reportId:'cr_demo',cRev:base.cRev,
    linked:false,drafts:[],expired:1,
    record:{workId:base.workId,round:'RELATION',adjudicatorId:'ra',exists:false,reportId:null,
      submissionSetDigest:null,items:[],difficultIssues:[],handoverOpenIssues:[
        {issueId:'Q17',status:'OPEN',title:'延期约定是否改变履行期限？',sourceAdjudicatorId:'ra2'}]}
  }
  createRoot(document.getElementById('root')!).render(<><div style={{padding:'6px 2vw',background:'#e0ebef'}}>去敏夹具预览 · 未连接业务服务</div><Board data={data}/></>)
}
void preview()
