type PersonalDraft = {
  workId: string
  ownerId: string
  operation: string
  kind: string
  boundPRev?: string | null
  submitted: boolean
}

export type Receipt = 'submitted' | 'pending' | 'unknown' | 'advance' | 'editing'

export function personalReceipt(actor: string, workId: string, state: string,
  drafts: PersonalDraft[], activePRev?: string | null): Receipt {
  const relation = state === 'PENDING_RELATION_ANNOTATION'
  if (!relation && state !== 'PENDING_ELEMENT_ANNOTATION') return 'pending'
  if (relation && !activePRev) return 'unknown'
  const kind = relation ? 'RELATION' : 'PROPOSITION'
  const own = drafts.filter(d => d.workId === workId && d.ownerId === actor &&
    d.kind === kind && d.operation === 'ANNOTATE_' + kind &&
    (!relation || d.boundPRev === activePRev))
  return own.length && own.every(d => d.submitted === true) ? 'submitted' : 'pending'
}

export async function readReceipt(actor: string, workId: string, state: string,
  request: <T>(path: string) => Promise<T>, checkAdvance = false): Promise<Receipt> {
  if (state !== 'PENDING_ELEMENT_ANNOTATION' && state !== 'PENDING_RELATION_ANNOTATION') return 'pending'
  const path = 'annotation/works/' + encodeURIComponent(workId)
  try {
    const [work, list] = await Promise.all([
      request<{workId:string; state:string; activePRev?:string; requiredProposition?:number; submittedProposition?:number; requiredRelation?:number; submittedRelation?:number}>(path),
      request<{actorId:string; workId:string; drafts:PersonalDraft[]}>(path + '/drafts'),
    ])
    if (work.workId !== workId || work.state !== state || list.actorId !== actor ||
      list.workId !== workId || !Array.isArray(list.drafts)) return 'unknown'
    const relation = state === 'PENDING_RELATION_ANNOTATION'
    const required = relation ? work.requiredRelation : work.requiredProposition
    const submitted = relation ? work.submittedRelation : work.submittedProposition
    if (checkAdvance && required && required > 0 && submitted === required) return 'advance'
    const receipt = personalReceipt(actor, workId, state, list.drafts, work.activePRev)
    const kind = relation ? 'RELATION' : 'PROPOSITION'
    return receipt === 'pending' && list.drafts.some(d => d.workId === workId && d.ownerId === actor &&
      !d.submitted && d.kind === kind && d.operation === 'ANNOTATE_' + kind &&
      (!relation || d.boundPRev === work.activePRev)) ? 'editing' : receipt
  } catch {
    return 'unknown'
  }
}
