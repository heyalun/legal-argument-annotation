import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import test from 'node:test'
import { createServer } from 'vite'

test('系统权限与角色分开，工作项操作按现行分配和归档状态决定', async () => {
  const server = await createServer({server:{middlewareMode:true,hmr:false},optimizeDeps:{noDiscovery:true}})
  try {
    const {showEntry} = await server.ssrLoadModule('/src/features/platform/access.ts')
    const {workRights,stages,shortWorkId,workLabel} = await server.ssrLoadModule('/src/features/platform/stages.ts')
    const {notificationKindLabel,auditCategoryLabel,auditActionLabel} = await server.ssrLoadModule('/src/features/platform/labels.ts')
    const actor = {userId:'a',roles:['TASK_CREATOR','RELATION_ADJUDICATOR'],systemPermissions:['AUDIT_READ']}
    assert.equal(showEntry(null,'/platform/accounts'),false)
    assert.equal(showEntry(actor,'/platform/accounts'),false)
    assert.equal(showEntry(actor,'/platform/input'),true)
    assert.equal(showEntry(actor,'/platform/audit'),true)
    assert.equal(showEntry({systemPermissions:['ACCOUNT_MANAGE']},'/platform/tasks'),false)
    const grant = {current:{relation:{adjudicatorId:'a'}},archived:false,manual:true}
    assert.equal(workRights(actor,false,grant).ra,true)
    const owner = {userId:'owner',roles:['TASK_CREATOR']}
    assert.equal(workRights(owner,true,grant).canExport,true)
    assert.equal(workRights(owner,false,grant).canExport,false)
    assert.equal(workRights({...actor,userId:'b'},false,grant).canExport,false)
    assert.equal(workRights(actor,false,{...grant,archived:true}).writable,false)
    assert.equal(workRights(actor,false,undefined).writable,false)
    assert.equal(shortWorkId('w_t_4_doc_flow_1798358313'),'…1798358313')
    assert.equal(shortWorkId('w_demo_01'),'w_demo_01')
    assert.equal(workLabel({taskName:'演示任务',docTitle:'裁判文书'}),'演示任务 · 裁判文书')
    assert.equal(workLabel({taskName:'demo-01',docTitle:'demo-01'}),'demo-01')
    assert.equal(workLabel(undefined),'')
    assert.equal(notificationKindLabel('TASK_ASSIGNED'),'任务分配')
    assert.equal(notificationKindLabel(undefined),'通知')
    assert.equal(auditCategoryLabel('FREEZE'),'冻结')
    assert.equal(auditActionLabel('FREEZE_PROPOSITION'),'冻结命题集')
    assert.equal(auditActionLabel('UNMAPPED_ACTION'),'UNMAPPED_ACTION')
    const contract = JSON.parse(readFileSync(new URL('../../../../../contracts/platform/states.json', import.meta.url),'utf8'))
    assert.deepEqual(stages.map(([code,title])=>[code,title]),contract.states.map(row=>[row.code,row.nameZh]))
  } finally { await server.close() }
})

test('文书逐条填写与批量录入共用格式，拒绝缺项或无效行', async () => {
  const server = await createServer({server:{middlewareMode:true,hmr:false},optimizeDeps:{noDiscovery:true}})
  try {
    const {parseDocuments} = await server.ssrLoadModule('/src/features/platform/pages/DocumentFields.tsx')
    assert.deepEqual(parseDocuments(''),[])
    assert.deepEqual(parseDocuments('[{"docId":" a ","dRev":" r ","title":" 文书 ","caseNo":"1"}]'),
      [{docId:'a',dRev:'r',title:'文书',caseNo:'1'}])
    for (const invalid of ['null','[null]','{}','[{"docId":"a"}]','[']) assert.throws(()=>parseDocuments(invalid))
  } finally { await server.close() }
})
