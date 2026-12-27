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

/** 读取已导入指南与文书，供任务配置下拉选择；失败时静默降级为手工填写。 */
export function useReferenceOptions() {
  const actorId = useActorId()
  const [guides, setGuides] = useState<ReferenceGuide[]>([])
  const [documents, setDocuments] = useState<DocumentOption[]>([])

  useEffect(() => {
    if (!actorId) {
      setGuides([])
      setDocuments([])
      return
    }
    let active = true
    const requestActor = actorId
    Promise.all([
      apiRequest<{ guides?: ReferenceGuide[] }>('annotation/guides').catch(() => ({ guides: [] })),
      apiRequest<{ documents?: ReferenceDocument[] }>('annotation/documents').catch(() => ({
        documents: [],
      })),
    ]).then(([guideRes, docRes]) => {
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
    })
    return () => {
      active = false
    }
  }, [actorId])

  return { guides, documents }
}
