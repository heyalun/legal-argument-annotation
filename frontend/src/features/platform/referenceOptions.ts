import { useEffect, useState } from 'react'
import { apiRequest, getActorId } from '../../api/client'
import { useActorId } from '../../api/useActor'

export type ReferenceGuide = {
  gRev: string
  versionNumber?: string
  title?: string
  status?: string
}

export type ReferenceDocument = {
  docId: string
  dRev: string
  caseNo?: string
  title?: string
  caseName?: string
  metadata?: { caseName?: string; caseNo?: string }
}

export type DocumentOption = {
  docId: string
  dRev: string
  title?: string
  caseNo?: string
}

export type ReferenceActor = {
  userId: string
  roles?: string[]
}

const GUIDE_STATUS_LABELS: Record<string, string> = {
  BOUND: '已绑定',
  PENDING_CONFIRM: '待确认绑定',
  SUPERSEDED: '已被替代',
}

const ROLE_LABELS: Record<string, string> = {
  TASK_CREATOR: '任务创建者',
  PROPOSITION_ANNOTATOR: '命题标注员',
  PROPOSITION_ADJUDICATOR: '命题裁定者',
  RELATION_ANNOTATOR: '关系标注员',
  RELATION_ADJUDICATOR: '关系裁定者',
  TEACHER: '教师',
  STUDENT: '学生',
}

export function guideStatusLabel(status?: string) {
  if (!status) return ''
  return GUIDE_STATUS_LABELS[status] ?? status
}

export function guideOptionLabel(guide: ReferenceGuide): string {
  const meta = [guide.title, guide.versionNumber, guideStatusLabel(guide.status)].filter(Boolean).join(' · ')
  return `${meta ? `${meta} · ` : ''}${guide.gRev}`
}

export function actorOptionLabel(actor: ReferenceActor): string {
  const roles = (actor.roles ?? []).map((code) => ROLE_LABELS[code] ?? code)
  return roles.length > 0 ? `${actor.userId}（${roles.join('、')}）` : actor.userId
}

export function actorsWithRole(actors: ReferenceActor[], role: string): ReferenceActor[] {
  return actors.filter((actor) => !!actor?.userId && (actor.roles ?? []).includes(role))
}

function normalizeActors(raw: unknown): ReferenceActor[] {
  if (!Array.isArray(raw)) return []
  return raw
    .filter((item): item is ReferenceActor => !!item && typeof item.userId === 'string' && !!item.userId)
    .map((item) => ({
      userId: item.userId,
      roles: Array.isArray(item.roles) ? item.roles.filter((code): code is string => typeof code === 'string') : [],
    }))
}

export function documentOption(doc: ReferenceDocument): DocumentOption {
  const title = doc.title?.trim() || doc.metadata?.caseName?.trim() || doc.caseName?.trim() || ''
  const caseNo = doc.caseNo?.trim() || doc.metadata?.caseNo?.trim() || ''
  return {
    docId: doc.docId,
    dRev: doc.dRev,
    ...(title ? { title } : {}),
    ...(caseNo ? { caseNo } : {}),
  }
}

export function documentOptionLabel(doc: DocumentOption): string {
  const name = [doc.title, doc.caseNo].filter(Boolean).join(' · ')
  return `${name ? `${name} · ` : ''}${doc.docId} / ${doc.dRev}`
}

/** 读取已导入指南、文书与可分配账号，供任务配置下拉选择；失败时静默降级为空列表。 */
export function useReferenceOptions() {
  const actorId = useActorId()
  const [guides, setGuides] = useState<ReferenceGuide[]>([])
  const [documents, setDocuments] = useState<DocumentOption[]>([])
  const [actors, setActors] = useState<ReferenceActor[]>([])

  useEffect(() => {
    if (!actorId) {
      setGuides([])
      setDocuments([])
      setActors([])
      return
    }
    let active = true
    const requestActor = actorId
    Promise.all([
      apiRequest<{ guides?: ReferenceGuide[] }>('annotation/guides').catch(() => ({ guides: [] })),
      apiRequest<{ documents?: ReferenceDocument[] }>('annotation/documents').catch(() => ({
        documents: [],
      })),
      apiRequest<{ actors?: ReferenceActor[] }>('annotation/actors').catch(() => ({ actors: [] })),
    ]).then(([guideRes, docRes, actorRes]) => {
      if (!active || getActorId() !== requestActor) return
      setGuides(Array.isArray(guideRes.guides) ? guideRes.guides.filter((g) => g?.gRev) : [])
      const seen = new Set<string>()
      const options: DocumentOption[] = []
      for (const raw of Array.isArray(docRes.documents) ? docRes.documents : []) {
        if (!raw?.docId || !raw?.dRev) continue
        const key = `${raw.docId}\u0000${raw.dRev}`
        if (seen.has(key)) continue
        seen.add(key)
        options.push(documentOption(raw))
      }
      setDocuments(options)
      setActors(normalizeActors(actorRes.actors))
    })
    return () => {
      active = false
    }
  }, [actorId])

  return { guides, documents, actors }
}

/** 仅加载可分配账号目录（人员分配与补位表单用）；无权限或失败时为空列表。 */
export function useAssignableActors(enabled = true) {
  const actorId = useActorId()
  const [actors, setActors] = useState<ReferenceActor[]>([])

  useEffect(() => {
    if (!enabled || !actorId) {
      setActors([])
      return
    }
    let active = true
    const requestActor = actorId
    apiRequest<{ actors?: ReferenceActor[] }>('annotation/actors')
      .then((res) => {
        if (active && getActorId() === requestActor) {
          setActors(normalizeActors(res.actors))
        }
      })
      .catch(() => {
        if (active) setActors([])
      })
    return () => {
      active = false
    }
  }, [enabled, actorId])

  return actors
}
