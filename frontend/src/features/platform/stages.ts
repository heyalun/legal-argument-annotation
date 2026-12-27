import { apiRequest } from '../../api/client'
import { hasRole, type MeView } from './access'

export const stages = [
  ['PENDING_CUT', '待切割', 'input', '提交个人切割版'],
  ['CUT_VERIFYING', '待切割校验', 'input', '校验切割结果'],
  ['CUT_ALIGNING', '切割待对齐', 'input', '核对差异并统一切割'],
  ['PENDING_ELEMENT_ANNOTATION', '待要素标注', 'proposition', '标注并提交命题'],
  ['PENDING_PROPOSITION_ADJUDICATION', '待命题裁定', 'compare', '比对命题并核对差异'],
  ['PENDING_RELATION_ANNOTATION', '待关系标注', 'relation', '标注关系并核图'],
  ['PENDING_RELATION_ADJUDICATION', '待关系裁定', 'relation-adjudication', '核对差异并保存最终草稿'],
  ['FINALIZED', '已定稿', 'graph', '查看正式图示'],
] as const

const flagNames: Record<string,string> = {
  ADJUDICATION_DRAFT:'裁定草稿', PENDING_RECHECK:'待重新审核',
  PENDING_REVIEW:'待复核', PROPOSITION_REVISION_FLAG:'命题修订标记（回退修订）',
}
export function flagLabel(flag: string) { return flagNames[flag] ?? flag }

export function stateLabel(state: string) {
  if (state === 'DRAFT') return '草稿'
  if (state === 'PUBLISHED') return '已发布'
  return stages.find(step => step[0] === state)?.[1] ?? state
}

type Round = { annotatorIds?: string[]; adjudicatorId?: string | null }
type Assignment = { proposition?: Round; relation?: Round }
type Scope = {
  name?: string
  archived: boolean
  advanceMode: string
  documents?: { docId: string; title?: string; caseNo?: string }[]
  works: { workId: string; docId?: string; currentAssignments: Assignment }[]
}

export async function loadAssignment(taskId: string, workId: string) {
  const task = await apiRequest<Scope>('annotation/tasks/' + encodeURIComponent(taskId))
  const work = task.works.find(w => w.workId === workId)
  const doc = task.documents?.find(d => d.docId === work?.docId)
  return {
    current: work?.currentAssignments,
    archived: task.archived,
    manual: task.advanceMode === 'MANUAL',
    taskName: task.name?.trim() || '',
    docTitle: doc?.title?.trim() || '',
    docCaseNo: doc?.caseNo?.trim() || '',
  }
}

export function shortWorkId(workId: string) {
  return workId.length > 14 ? `…${workId.slice(-10)}` : workId
}

export function workLabel(assignment?: Awaited<ReturnType<typeof loadAssignment>>) {
  if (!assignment) return ''
  const names = [assignment.taskName, assignment.docTitle]
    .filter((name, index, list): name is string => !!name && list.indexOf(name) === index)
  return names.join(' · ')
}

export function workRights(me: MeView | null, owner: boolean, assignment?: Awaited<ReturnType<typeof loadAssignment>>) {
  const p = assignment?.current?.proposition
  const r = assignment?.current?.relation
  const id = me?.userId ?? ''
  const pa = hasRole(me,'PROPOSITION_ADJUDICATOR') && p?.adjudicatorId === id
  const ra = hasRole(me,'RELATION_ADJUDICATOR') && r?.adjudicatorId === id
  const annotateP = hasRole(me,'PROPOSITION_ANNOTATOR') && !!p?.annotatorIds?.includes(id)
  const annotateR = hasRole(me,'RELATION_ANNOTATOR') && !!r?.annotatorIds?.includes(id)
  return { owner, pa, ra, annotateP, annotateR, manual: !!assignment?.manual,
    writable: !!assignment?.current && !assignment.archived, canExport: owner || pa || ra }
}
