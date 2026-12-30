import { hasRole, type MeView } from './access.ts'
import { stages, workRights } from './stages.ts'

export type RoundAssignment = {
  annotatorIds?: string[]
  adjudicatorId?: string | null
  coAssignmentAcknowledged?: boolean
}

export type WorkAssignmentLike = {
  current: {
    proposition?: RoundAssignment
    relation?: RoundAssignment
  } | undefined
  archived: boolean
  manual: boolean
  taskName: string
  docTitle: string
  docCaseNo: string
}

export type WorkRightsLike = ReturnType<typeof workRights>

export const STAGE_SECTIONS = [
  'input',
  'input',
  'input',
  'proposition',
  'compare',
  'relation',
  'relation-adjudication',
  'export',
] as const

export function stageIndex(state: string | undefined): number {
  if (!state) return -1
  return stages.findIndex(([code]) => code === state)
}

export function stageResponsible(step: number, rights: WorkRightsLike): boolean {
  const table = [
    rights.annotateP,
    rights.pa,
    rights.pa || rights.annotateP,
    rights.annotateP,
    rights.pa,
    rights.annotateR,
    rights.ra,
    false,
  ]
  return !!table[step]
}

export type StageRailItem = {
  code: string
  title: string
  status: 'done' | 'current' | 'waiting' | 'locked' | 'archived'
  statusLabel: string
}

export function stageRail(step: number, rights: WorkRightsLike, archived = false): StageRailItem[] {
  return stages.map(([code, title], index) => {
    if (index < step) {
      return { code, title, status: 'done' as const, statusLabel: '已完成' }
    }
    if (archived) {
      return {
        code,
        title,
        status: index === step ? ('archived' as const) : ('locked' as const),
        statusLabel: index === step ? '已归档，仅查阅' : '已归档',
      }
    }
    if (index > step) {
      return { code, title, status: 'locked' as const, statusLabel: '未解锁' }
    }
    if (step === 7) {
      return { code, title, status: 'done' as const, statusLabel: '已完成' }
    }
    if (stageResponsible(step, rights)) {
      return { code, title, status: 'current' as const, statusLabel: '待你处理' }
    }
    return { code, title, status: 'waiting' as const, statusLabel: '等待他人处理' }
  })
}

export function workStagePath(workId: string, step: number): string {
  const section = STAGE_SECTIONS[step] ?? 'graph'
  return `/platform/works/${encodeURIComponent(workId)}/${section}`
}

export function sectionForState(state: string | undefined): string {
  const step = stageIndex(state)
  return step >= 0 ? STAGE_SECTIONS[step] : ''
}

export type PendingTaskSource = {
  taskId: string
  name?: string
  createdBy?: string
  advanceMode?: string
  taskStatus?: string
  archived?: boolean
  missingForPublish?: string[]
  documents?: { docId: string; dRev?: string; title?: string; caseNo?: string }[]
  works?: {
    workId: string
    docId?: string
    dRev?: string
    state: string
    currentAssignments?: {
      proposition?: RoundAssignment
      relation?: RoundAssignment
    }
  }[]
}

export type PendingWorkItem = {
  key: string
  kind: 'task' | 'work'
  taskId: string
  taskName: string
  workId?: string
  title: string
  subtitle: string
  state: string
  stateLabel: string
  advanceOnly?: boolean
  checkAdvance?: boolean
  actionLabel: string
  to: string
}

/**
 * 从可见任务与工作项中推导“待我处理”的事项：
 * 草稿任务提示补齐/发布；已发布工作项仅保留当前阶段且由我负责的事项。
 */
export function collectPendingWork(
  me: MeView | null,
  actorId: string,
  tasks: PendingTaskSource[],
): PendingWorkItem[] {
  if (!me || !actorId) return []
  const items: PendingWorkItem[] = []
  for (const task of tasks) {
    if (task.archived) continue
    const owner = task.createdBy === actorId && hasRole(me, 'TASK_CREATOR')
    const taskName = task.name?.trim() || task.taskId
    if (task.taskStatus === 'DRAFT') {
      if (!owner) continue
      const missing = task.missingForPublish ?? []
      items.push({
        key: `task:${task.taskId}`,
        kind: 'task',
        taskId: task.taskId,
        taskName,
        title: missing.length > 0 ? '补全并发布任务' : '发布任务',
        subtitle: missing.length > 0 ? `还需补齐 ${missing.length} 项：${missing[0]}` : '配置已齐备，可发布任务',
        state: 'DRAFT',
        stateLabel: '草稿',
        actionLabel: missing.length > 0 ? '去补全配置' : '去发布任务',
        to: `/platform/tasks/${encodeURIComponent(task.taskId)}`,
      })
      continue
    }
    if (task.taskStatus !== 'PUBLISHED') continue
    for (const work of task.works ?? []) {
      const step = stageIndex(work.state)
      if (step < 0 || step === 7) continue
      const doc = task.documents?.find((item) => item.docId === work.docId)
      const assignment: WorkAssignmentLike = {
        current: work.currentAssignments,
        archived: false,
        manual: task.advanceMode === 'MANUAL',
        taskName,
        docTitle: doc?.title?.trim() || doc?.caseNo?.trim() || '',
        docCaseNo: doc?.caseNo?.trim() || '',
      }
      const rights = workRights(me, owner, assignment)
      const checkAdvance = rights.manual && ((step === 3 && rights.pa) || (step === 5 && rights.ra))
      if (!rights.writable || (!checkAdvance && !stageResponsible(step, rights))) continue
      const docName = doc?.title?.trim() || doc?.caseNo?.trim() || work.docId || work.workId
      items.push({
        key: `work:${task.taskId}:${work.workId}`,
        kind: 'work',
        taskId: task.taskId,
        taskName,
        workId: work.workId,
        title: docName,
        subtitle: `${taskName} · ${stages[step][1]}`,
        state: work.state,
        stateLabel: stages[step][1],
        checkAdvance,
        advanceOnly: !stageResponsible(step, rights),
        actionLabel: stages[step][3],
        to: workStagePath(work.workId, step),
      })
    }
  }
  return items
}
