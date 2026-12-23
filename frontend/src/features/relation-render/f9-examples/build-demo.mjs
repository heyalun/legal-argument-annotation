// Verifies the three read-only demo fixtures + relation candidates and writes the
// checked-in frontend data and the TSV consumed by GenerateCandidates.java.
// Run: node frontend/src/features/relation-render/f9-examples/build-demo.mjs
import { createHash } from 'node:crypto'
import { readFileSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const root = resolve(here, '../../../../..')
const candidates = JSON.parse(readFileSync(join(here, 'candidates.json'), 'utf8'))
const dictionary = JSON.parse(
  readFileSync(join(root, 'contracts/input/label-dictionary.json'), 'utf8'),
)
const codes = dictionary.labels.map(label => label.code)
const codeSet = new Set(codes)
const NON = new Set(['IS', 'AS', 'SS', 'JG', 'JD', 'Non-O'])
const INDIVIDUAL = new Set(['SF', 'SM', 'SM-C'])
const GENERAL = new Set(['GF', 'GM-L', 'GM-I', 'GM-U', 'GM-M', 'GM-O'])
const KIND_ZH = { S: '支持', A: '反对', J: '组合', M: '匹配', I: '同一' }

function fail(message) {
  throw new Error(message)
}
function assert(condition, message) {
  if (!condition) fail(message)
}
function sha256Hex(text) {
  return createHash('sha256').update(text, 'utf8').digest('hex')
}
function normalize(text) {
  return text.replace(/\r\n/g, '\n')
}
function isHigh(code) {
  return code >= 0xd800 && code <= 0xdbff
}
function isLow(code) {
  return code >= 0xdc00 && code <= 0xdfff
}
function checkBoundary(text, pos, label) {
  assert(Number.isInteger(pos) && pos >= 0 && pos <= text.length, `${label}: 越界 ${pos}`)
  if (pos > 0 && pos < text.length) {
    assert(
      !(isHigh(text.charCodeAt(pos - 1)) && isLow(text.charCodeAt(pos))),
      `${label}: 截断 UTF-16 代理对 @${pos}`,
    )
  }
}
function countBy(list, key) {
  const result = {}
  for (const value of list) result[value] = (result[value] ?? 0) + 1
  return result
}

assert(candidates.contract === 'f9-relation-candidates', 'candidates.json contract')
assert(candidates.coordinateBasis === 'REASONING_LOCAL', 'coordinateBasis')
assert(candidates.status === 'CANDIDATE_PENDING_HUMAN_REVIEW', 'candidate status')
assert(candidates.documents.length === 3, '需要三篇 demo 文书')

const sourceRoot = join(root, candidates.sourceRoot)
const documents = []
const tsv = []
let totalElements = 0
let totalRelations = 0
let nonPropositionEndpoints = 0
let iGroups = 0

for (const doc of candidates.documents) {
  const where = doc.documentId
  const fullText = normalize(readFileSync(join(sourceRoot, doc.sourceFile), 'utf8'))
  const gold = JSON.parse(readFileSync(join(sourceRoot, doc.goldCutFile), 'utf8'))
  const frozen = JSON.parse(readFileSync(join(sourceRoot, doc.frozenPRevFile), 'utf8'))

  for (const [goldKey, docKey] of [
    ['docId', 'docId'],
    ['dRev', 'dRev'],
    ['gRev', 'gRev'],
    ['workId', 'workId'],
    ['caseNo', 'caseNo'],
    ['documentType', 'documentType'],
  ]) {
    assert(gold[goldKey] === doc[docKey], `${where}: gold-cut ${goldKey} 与 candidates 不一致`)
  }
  for (const [frozenKey, docKey] of [
    ['workId', 'workId'],
    ['taskId', 'taskId'],
    ['dRev', 'dRev'],
    ['gRev', 'gRev'],
    ['cRev', 'cRev'],
    ['pRev', 'pRev'],
    ['sequence', 'pRevSequence'],
    ['status', 'pRevStatus'],
    ['frozenAt', 'frozenAt'],
  ]) {
    assert(frozen[frozenKey] === doc[docKey], `${where}: frozen pRev ${frozenKey} 与 candidates 不一致`)
  }
  assert(sha256Hex(fullText) === gold.documentContentHash, `${where}: 全文 SHA-256 不一致`)

  const range = gold.documentReasoningRange
  assert(
    Number.isInteger(range.start16) && Number.isInteger(range.end16) &&
      range.start16 >= 0 && range.end16 <= fullText.length && range.start16 < range.end16,
    `${where}: reasoningRange 非法`,
  )
  checkBoundary(fullText, range.start16, `${where} reasoningRange.start16`)
  checkBoundary(fullText, range.end16, `${where} reasoningRange.end16`)
  const text = fullText.slice(range.start16, range.end16)
  assert(text.length === range.end16 - range.start16, `${where}: reasoningLength16 不一致`)
  assert(gold.reasoningLength16 === text.length, `${where}: gold reasoningLength16 不一致`)

  const elements = frozen.elements
  assert(Array.isArray(elements) && elements.length > 0, `${where}: 缺少冻结要素`)
  assert(
    elements.every((element, index) => element.displayNo === index + 1),
    `${where}: displayNo 非连续`,
  )
  const byId = new Map(elements.map(element => [element.elementId, element]))
  assert(byId.size === elements.length, `${where}: elementId 重复`)
  let previousEnd = 0
  for (const element of elements) {
    const label = `${where}/${element.elementId}`
    assert(codeSet.has(element.typeCode), `${label}: 非法类型码 ${element.typeCode}`)
    assert(/^[0-9a-f]{64}$/.test(element.quoteHash), `${label}: quoteHash 非小写 64 位`)
    assert(
      Number.isInteger(element.start16) && Number.isInteger(element.end16) &&
        element.start16 === previousEnd && element.start16 < element.end16 &&
        element.end16 <= text.length,
      `${label}: 区间不连续或越界`,
    )
    checkBoundary(text, element.start16, `${label}.start16`)
    checkBoundary(text, element.end16, `${label}.end16`)
    const quote = text.slice(element.start16, element.end16)
    assert(quote.length === element.end16 - element.start16, `${label}: 切片长度不一致`)
    assert(sha256Hex(quote) === element.quoteHash, `${label}: quoteHash 不一致`)
    previousEnd = element.end16
  }
  assert(previousEnd === text.length, `${where}: 要素未完整覆盖说理文本`)

  const relations = []
  const relationMap = new Map()
  const sign = new Map()
  const props = new Map(
    elements.map(element => [element.elementId, {
      id: element.elementId,
      typeCode: element.typeCode,
      displayNo: element.displayNo,
    }]),
  )
  const ordered = relation => {
    const ops = [...relation.operands].sort((a, b) => a.ordinal - b.ordinal)
    if ((relation.kind === 'J' || relation.kind === 'I') &&
        ops.every(op => op.kind === 'PROPOSITION')) {
      ops.sort((a, b) => props.get(a.id).displayNo - props.get(b.id).displayNo)
    }
    return ops
  }
  const expressionOf = relation => {
    const parts = ordered(relation).map(op => op.kind === 'PROPOSITION'
      ? 'p' + props.get(op.id).displayNo
      : expressionOf(relationMap.get(op.id)))
    return `${relation.kind}(${parts.join(', ')})`
  }
  const signatureOf = relation => {
    const parts = ordered(relation).map(op => op.kind === 'PROPOSITION'
      ? op.id
      : 'R[' + signatureOf(relationMap.get(op.id)) + ']')
    return `${relation.kind}(${parts.join(',')})`
  }
  const checkOperand = (relation, op, index) => {
    const label = `${where}/${relation.id}[${index + 1}]`
    assert(op.ordinal === index + 1, `${label}: ordinal 必须从 1 连续`)
    assert(op.kind === 'PROPOSITION' || op.kind === 'RELATION', `${label}: 操作数类别非法`)
    if (op.kind === 'PROPOSITION') {
      const prop = props.get(op.id)
      assert(prop, `${label}: 命题 ${op.id} 不在冻结 pRev`)
      assert(!NON.has(prop.typeCode), `${label}: 非命题要素 ${op.id}(${prop.typeCode}) 禁止作端点`)
      if (relation.kind === 'M') {
        if (op.role === 'SOURCE') assert(INDIVIDUAL.has(prop.typeCode), `${label}: M 来源须个别判断`)
        if (op.role === 'TARGET') assert(GENERAL.has(prop.typeCode), `${label}: M 目标须一般判断`)
      }
      return
    }
    const inner = relationMap.get(op.id)
    assert(inner, `${label}: 内层关系 ${op.id} 尚未创建（必须先内后外）`)
    if (op.role === 'SOURCE' && relation.kind === 'S')
      assert(inner.kind === 'J' || inner.kind === 'M', `${label}: S 来源仅命题/J/M`)
    else if (op.role === 'TARGET' && relation.kind === 'A')
      assert(inner.kind === 'S', `${label}: A 目标仅命题或 S`)
    else if (relation.kind === 'J')
      assert(inner.kind === 'M', `${label}: J 仅可内嵌 M`)
    else if (op.role === 'SOURCE' && relation.kind === 'M') {
      assert(inner.kind === 'J', `${label}: M 来源仅个别命题/J`)
      assert(
        inner.operands.every(member => member.kind === 'PROPOSITION' &&
          INDIVIDUAL.has(props.get(member.id)?.typeCode)),
        `${label}: M 的 J 来源须全为个别判断`,
      )
    } else {
      fail(`${label}: 不符合嵌套模板`)
    }
  }

  for (const relation of doc.relations) {
    const label = `${where}/${relation.id}`
    assert(!relationMap.has(relation.id), `${label}: 关系 ID 重复`)
    assert(KIND_ZH[relation.kind], `${label}: 非法关系类型`)
    assert(Array.isArray(relation.operands), `${label}: 缺少操作数`)
    const group = relation.kind === 'J' || relation.kind === 'I'
    assert(group ? relation.operands.length >= 2 : relation.operands.length === 2,
      `${label}: 操作数数量不符`)
    relation.operands.forEach((op, index) => {
      const expected = group ? 'MEMBER' : index === 0 ? 'SOURCE' : 'TARGET'
      assert(op.role === expected, `${label}[${index + 1}]: 角色应为 ${expected}`)
      checkOperand(relation, op, index)
    })
    if (group) {
      const keys = relation.operands.map(op => `${op.kind}:${op.id}`)
      assert(new Set(keys).size === keys.length, `${label}: 组成员重复`)
      if (relation.kind === 'I') {
        assert(relation.operands.every(op => op.kind === 'PROPOSITION'), `${label}: I 仅接命题`)
      }
    }
    const computed = expressionOf(relation)
    assert(computed === relation.expression,
      `${label}: 表达式应为 ${computed}，candidates 写 ${relation.expression}`)
    const sig = signatureOf(relation)
    assert(!sign.has(sig), `${label}: 与 ${sign.get(sig)} 结构重复`)
    sign.set(sig, relation.id)
    const stored = {
      id: relation.id,
      kind: relation.kind,
      kindNameZh: KIND_ZH[relation.kind],
      operands: relation.operands.map(op => ({ ...op })),
      expression: computed,
      basis: relation.basis,
      guideRefs: [...relation.guideRefs],
      rationale: relation.rationale,
      reviewNote: relation.reviewNote ?? null,
      warnings: [],
    }
    if (relation.kind === 'A' && relation.operands.every(op => op.kind === 'PROPOSITION')) {
      const [a, b] = relation.operands.map(op => props.get(op.id).typeCode)
      const cat = code => NON.has(code) ? 'NON'
        : code === 'SF' ? 'SF' : code === 'SM' || code === 'SM-C' ? 'SM'
          : code === 'GF' ? 'GF' : 'GM'
      if (cat(a) !== cat(b)) stored.warnings.push('CROSS_TYPE_ATTACK')
    }
    if (relation.kind === 'S' && relation.operands.every(op => op.kind === 'PROPOSITION')) {
      const [from, to] = relation.operands.map(op => props.get(op.id).typeCode)
      if ((from === 'SM' || from === 'SM-C') && !INDIVIDUAL.has(to))
        stored.warnings.push('UNUSUAL_SUPPORT')
    }
    assert(stored.warnings.length === 0, `${label}: 出现需人工确认警告 ${stored.warnings}`)
    relations.push(stored)
    relationMap.set(relation.id, relation)
    if (relation.kind === 'I') iGroups += 1
    for (const op of relation.operands)
      if (op.kind === 'PROPOSITION' && NON.has(props.get(op.id).typeCode)) nonPropositionEndpoints += 1
  }

  // 同一组：非 I 关系不得引用 I 组内非最大显示序号的旧成员（指南 §5.1.5(4)）。
  for (const relation of doc.relations) {
    if (relation.kind === 'I') continue
    for (const op of relation.operands) {
      if (op.kind !== 'PROPOSITION') continue
      for (const group of doc.relations.filter(item => item.kind === 'I')) {
        const members = group.operands.filter(item => item.kind === 'PROPOSITION')
        const max = Math.max(...members.map(item => props.get(item.id).displayNo))
        if (members.some(item => item.id === op.id) && props.get(op.id).displayNo < max) {
          fail(`${where}/${relation.id}: 引用同一组旧成员 ${op.id}，应引用最大显示序号命题`)
        }
      }
    }
  }

  const typeCounts = countBy(elements.map(element => element.typeCode), null)
  const kindCounts = countBy(relations.map(relation => relation.kind), null)
  const items = elements.map(element => ({
    id: element.elementId,
    typeCode: element.typeCode,
    displayNo: element.displayNo,
    start16: element.start16,
    end16: element.end16,
    quoteHash: element.quoteHash,
    flags: [...(element.flags ?? [])],
  }))
  const entry = {
    documentId: doc.documentId,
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
    title: doc.title,
    question: doc.question,
    revision: doc.revision,
    status: candidates.status,
    coordinateBasis: candidates.coordinateBasis,
    reasoningRange: { start16: range.start16, end16: range.end16 },
    reasoningLength16: text.length,
    documentContentHash: gold.documentContentHash,
    text,
    items,
    relations,
    reviewItems: [...doc.reviewItems],
    gaps: [...doc.gaps],
    coverage: {
      elements: elements.length,
      relations: relations.length,
      elementTypes: typeCounts,
      relationKinds: kindCounts,
      quoteHashVerified: elements.length,
    },
  }
  documents.push(entry)
  totalElements += elements.length
  totalRelations += relations.length

  tsv.push([
    'DOC', doc.documentId, doc.workId, doc.caseNo, doc.pRev, doc.gRev, doc.dRev,
    doc.frozenAt, doc.svgFile,
  ].join('\t'))
  for (const element of elements) {
    tsv.push(['E', element.elementId, element.typeCode, String(element.displayNo)].join('\t'))
  }
  for (const relation of relations) {
    tsv.push([
      'R',
      relation.id,
      relation.kind,
      relation.expression,
      relation.operands.map(op => `${op.role}:${op.kind}:${op.id}`).join(';'),
    ].join('\t'))
  }
  tsv.push('ENDDOC')
  console.log(
    `${doc.documentId}: elements=${elements.length} quoteHash=${elements.length}/${elements.length} ` +
    `relations=${relations.length} types=${JSON.stringify(typeCounts)} kinds=${JSON.stringify(kindCounts)}`,
  )
}

const elementTypes = {}
const relationKinds = {}
for (const doc of documents) {
  for (const [type, count] of Object.entries(doc.coverage.elementTypes))
    elementTypes[type] = (elementTypes[type] ?? 0) + count
  for (const [kind, count] of Object.entries(doc.coverage.relationKinds))
    relationKinds[kind] = (relationKinds[kind] ?? 0) + count
}
const requiredTypes = ['SF', 'GF', 'SM', 'GM-L', 'GM-I']
const requiredKinds = ['S', 'A', 'J', 'M']
for (const type of requiredTypes) assert(elementTypes[type] > 0, `FR-F9-05 缺少要素类型 ${type}`)
for (const kind of requiredKinds) assert(relationKinds[kind] > 0, `FR-F9-05 缺少关系类型 ${kind}`)
assert(nonPropositionEndpoints === 0, '存在非命题关系端点')
const missingTypes = codes.filter(code => !elementTypes[code])
const missingKinds = Object.keys(KIND_ZH).filter(kind => !relationKinds[kind])

const data = {
  contract: 'f9-demo-examples',
  generatedFrom: 'candidates.json + features/input/src/test/resources/demo（只读）',
  note: '候选关系快照仅用于只读学习预览与人工审定；不是正式 rRev/finalId，不含授权、审定结论或教学发布。',
  guideRevision: candidates.guideRevision,
  status: candidates.status,
  coordinateBasis: candidates.coordinateBasis,
  coverage: {
    documents: documents.length,
    elements: totalElements,
    relationCandidates: totalRelations,
    elementTypes,
    missingElementTypes: missingTypes,
    relationKinds: { S: 0, A: 0, J: 0, M: 0, I: 0, ...relationKinds },
    missingRelationKinds: missingKinds,
    requiredElementTypesPresent: requiredTypes,
    requiredRelationKindsPresent: requiredKinds,
    iGroups,
    nonPropositionEndpoints,
  },
  documents,
}
writeFileSync(join(here, 'demo-data.json'), JSON.stringify(data, null, 2) + '\n', 'utf8')
writeFileSync(join(here, 'demo-cases.tsv'), tsv.join('\n') + '\n', 'utf8')
console.log(
  `PASS documents=${documents.length} elements=${totalElements} relations=${totalRelations} ` +
  `types=${Object.keys(elementTypes).length}/${codes.length} missing=${missingTypes.join(',') || '-'} ` +
  `kinds=${JSON.stringify(data.coverage.relationKinds)} iGroups=${iGroups} nonPropEndpoints=${nonPropositionEndpoints}`,
)
