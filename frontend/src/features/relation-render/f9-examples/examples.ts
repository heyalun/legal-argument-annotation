import dictionary from '../../../../../contracts/input/label-dictionary.json'
import source from './cases.txt?raw'
import demoData from './demo-data.json'
import demo01 from './demo-01.svg?raw'
import demo02 from './demo-02.svg?raw'
import demo03 from './demo-03.svg?raw'
import venue from './venue.svg?raw'
import parcel from './parcel.svg?raw'
import notice from './notice.svg?raw'

const graphs: Record<string, string> = { venue, parcel, notice }
const demoGraphs: Record<string, string> = { 'demo-01': demo01, 'demo-02': demo02, 'demo-03': demo03 }

export const types: Record<string, string> = Object.fromEntries(
  dictionary.labels.map(label => [label.code, label.nameZh]),
)

export type ExampleItem = {
  documentId: string
  id: string
  typeCode: string
  displayNo: number
  start: number
  end: number
  quoteHash?: string
  flags?: string[]
}

export type CandidateRelation = {
  id: string
  kind: string
  kindNameZh: string
  operands: { role: string; kind: string; id: string; ordinal: number }[]
  expression: string
  basis: string
  guideRefs: string[]
  rationale: string
  reviewNote: string | null
  warnings: string[]
}

export type CandidateSnapshot = {
  demoId: string
  docId: string
  workId: string
  taskId: string
  dRev: string
  gRev: string
  cRev: string
  pRev: string
  pRevSequence: number
  pRevStatus: string
  frozenAt: string
  documentType: string
  caseNo: string
  sourceFile: string
  goldCutFile: string
  frozenPRevFile: string
  svgFile: string
  status: string
  coordinateBasis: string
  reasoningRange: { start16: number; end16: number }
  reasoningLength16: number
  documentContentHash: string
  relations: CandidateRelation[]
  reviewItems: string[]
  gaps: string[]
  coverage: {
    elements: number
    relations: number
    elementTypes: Record<string, number>
    relationKinds: Record<string, number>
    quoteHashVerified: number
  }
}

export type ExampleDocument = {
  documentId: string
  title: string
  question: string
  text: string
  items: ExampleItem[]
  svg: string
  revision?: string
  candidate?: CandidateSnapshot
}

export const examples: ExampleDocument[] = source.trim().split(/\r?\n\s*\r?\n/).map(block => {
  const [heading, ...lines] = block.split(/\r?\n/)
  const [documentId, title, question] = heading.split(' ')
  let text = ''
  const items = lines.filter(line => line.startsWith('P-')).map((line, index) => {
    const [id, code, ...words] = line.split(' ')
    const start = text.length
    text += words.join(' ')
    return { documentId, id, typeCode: code, displayNo: index + 1, start, end: text.length }
  })
  return { documentId, title, question, text, items, svg: graphs[documentId] }
})

// Read-only candidate snapshots pending human review. rRev/finalId stay absent on purpose.
export const demoExamples: ExampleDocument[] = demoData.documents.map(doc => ({
  documentId: doc.documentId,
  title: doc.title,
  question: doc.question,
  text: doc.text,
  revision: doc.revision,
  items: doc.items.map(item => ({
    documentId: doc.documentId,
    id: item.id,
    typeCode: item.typeCode,
    displayNo: item.displayNo,
    start: item.start16,
    end: item.end16,
    quoteHash: item.quoteHash,
    flags: [...item.flags],
  })),
  svg: demoGraphs[doc.demoId] ?? '',
  candidate: {
    demoId: doc.demoId,
    docId: doc.docId,
    workId: doc.workId,
    taskId: doc.taskId,
    dRev: doc.dRev,
    gRev: doc.gRev,
    cRev: doc.cRev,
    pRev: doc.pRev,
    pRevSequence: doc.pRevSequence,
    pRevStatus: doc.pRevStatus,
    frozenAt: doc.frozenAt,
    documentType: doc.documentType,
    caseNo: doc.caseNo,
    sourceFile: doc.sourceFile,
    goldCutFile: doc.goldCutFile,
    frozenPRevFile: doc.frozenPRevFile,
    svgFile: doc.svgFile,
    status: doc.status,
    coordinateBasis: doc.coordinateBasis,
    reasoningRange: { ...doc.reasoningRange },
    reasoningLength16: doc.reasoningLength16,
    documentContentHash: doc.documentContentHash,
    relations: doc.relations.map(relation => ({
      id: relation.id,
      kind: relation.kind,
      kindNameZh: relation.kindNameZh,
      operands: relation.operands.map(operand => ({ ...operand })),
      expression: relation.expression,
      basis: relation.basis,
      guideRefs: [...relation.guideRefs],
      rationale: relation.rationale,
      reviewNote: relation.reviewNote,
      warnings: [...relation.warnings],
    })),
    reviewItems: [...doc.reviewItems],
    gaps: [...doc.gaps],
    coverage: {
      elements: doc.coverage.elements,
      relations: doc.coverage.relations,
      elementTypes: { ...doc.coverage.elementTypes } as Record<string, number>,
      relationKinds: { ...doc.coverage.relationKinds } as Record<string, number>,
      quoteHashVerified: doc.coverage.quoteHashVerified,
    },
  },
}))

// Learning center keeps the original synthetic examples first and appends the three demos.
export const learningExamples: ExampleDocument[] = [...examples, ...demoExamples]

export function occurrences(typeCode: string, documents: ExampleDocument[] = examples) {
  return documents.flatMap(doc => doc.items.filter(item => item.typeCode === typeCode)
    .map(item => ({ ...item, text: doc.text.slice(item.start, item.end) })))
}
