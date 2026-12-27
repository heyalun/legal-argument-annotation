import labelDictionary from '../../../../contracts/input/label-dictionary.json'

export type LabelEntry = (typeof labelDictionary.labels)[number]

export const LABEL_DICTIONARY = labelDictionary
export const VALID_LABEL_CODES: readonly string[] = labelDictionary.labels.map((l) => l.code)
export const ZERO_DENOMINATOR_NOTE = '中位分母为 0，自动校验不通过，须先完成切割'

export type GuideExtractionMode = 'PARSED' | 'TEMPLATE_PASTE' | 'MANUAL'
export type GuideReportCategory =
  | 'CONSISTENT'
  | 'MISSING'
  | 'EXTRA'
  | 'CODE_CONFLICT'
  | 'SEMANTIC_CONFLICT'

export interface GuideReportItem {
  category: GuideReportCategory
  code: string
  location: string
  message: string
  suggestedFix?: string
  blocking: boolean
}

export interface GuideAnalysisResult {
  versionNumber: string | null
  gRev: string | null
  extractionMode: GuideExtractionMode
  sections: Record<string, string>
  extractedCodes: string[]
  reportItems: GuideReportItem[]
  bindingBlocked: boolean
  hasCodeConflict: boolean
  autoRewriteGuide: false
}

export type DocumentType = 'ORDINARY_JUDGMENT' | 'GUIDANCE_CASE' | 'REFERENCE_CASE'
export type LocateStatus = 'LOCATED' | 'AUTO_LOCATE_FAILED' | 'MULTIPLE_CANDIDATES'

export interface TextInterval {
  start16: number
  end16: number
}

export interface DocumentLocateResult {
  status: LocateStatus
  candidates: TextInterval[]
  message: string
}

export function resolveReasoningRange(
  text: string,
  automatic: TextInterval | undefined,
  startInput: string,
  endInput: string,
): { range: TextInterval | null; error?: string } {
  const start = startInput.trim()
  const end = endInput.trim()
  if (!start && !end) return { range: automatic ?? null }
  if (!automatic && (!start || !end)) {
    return { range: null, error: '没有唯一的自动定位结果，请填写起点和终点。' }
  }
  const start16 = start ? Number(start) : automatic?.start16 ?? NaN
  const end16 = end ? Number(end) : automatic?.end16 ?? NaN
  if (!/^\d*$/.test(start) || !/^\d*$/.test(end) ||
      !(0 <= start16 && start16 < end16 && end16 <= text.length)) {
    return { range: null, error: `请填写整数，满足 0 ≤ 起点 < 终点 ≤ ${text.length}。` }
  }
  const splitsCharacter = (at: number) =>
    text.charCodeAt(at - 1) >= 0xd800 && text.charCodeAt(at - 1) <= 0xdbff &&
    text.charCodeAt(at) >= 0xdc00 && text.charCodeAt(at) <= 0xdfff
  if (splitsCharacter(start16) || splitsCharacter(end16)) {
    return { range: null, error: '区间边界截断了一个字符，请调整起点或终点。' }
  }
  return { range: { start16, end16 } }
}

export interface DocumentMetadataInput {
  documentType: DocumentType
  caseNo: string
  court?: string
  trialLevel?: string
  judgmentDate?: string
  causeOfAction?: string
  caseType?: string
  caseName?: string
}

export interface CutUnit {
  ordinal: number
  start16: number
  end16: number
  text: string
  crossParagraph: boolean
  reasonCode?: 'TOO_LONG' | 'TOO_SHORT' | 'CROSS_PARAGRAPH' | 'BOUNDARY_ADJUSTED' | 'ADJUDICATOR_CHOICE'
  reason?: string
}

export interface CutWarning {
  ordinal: number
  code: 'TOO_LONG' | 'TOO_SHORT' | 'CROSS_PARAGRAPH'
  length16: number
  message: string
  requiresReason: boolean
}

export interface CutReport {
  reportId: string
  singleResult: boolean
  toleranceChars: number
  threshold: number
  matchedCount: number
  unmatchedCount: number
  medianBoundaryCount: number
  diffRate: number | null
  guideConsistency: number | null
  guideConsistencyGate: boolean
  outcome: 'PASS' | 'FAIL_ALIGNING'
  recommendedRoute: 'PASS_DIFF_RATE' | 'PASS_SINGLE_RESULT' | 'FAIL_T04'
  note: string
}

const VERSION_REGEX = /(?<![A-Za-z0-9])v\d+(?:\.\d+)+(?![A-Za-z0-9])/i
const CODE_TOKEN_REGEX = /\b(GM-[A-Z]|SM-C|Non-O|IS|AS|SS|JG|JD|SF|GF|SM|Non)\b/g
const TRANSITION_PHRASES = new Set([
  '理由如下：',
  '理由如下:',
  '因此，',
  '综上，',
  '综上来看，',
  '综上所述，',
  '具体理由如下：',
  '本院认为：',
])

export const DEMO_GUIDE_SAMPLE = `# 4. 要素类型体系
非命题要素（6类）：IS 争议焦点、AS 态度声明、SS 总结性陈述、JG 判决依据、JD 判决结果、Non-O 其它非论证成分。
命题要素（9类）：SF 个别事实判断、GF 一般事实判断、SM 个别规范判断、SM-C 合同及合同解释、GM-L 法律条文、GM-I 法律解释、GM-U 习惯与行业惯例、GM-M 道德与价值观念、GM-O 其他规范判断。

# 5. 命题间关系类型
五类关系：S 支持 S(pi,pj)、A 反对 A(po,pc)、J 组合 J(p1..pn)、M 匹配 M(ps,pg)、I 同一 I(p1..pn)。

# 6. 法律论证结构的图示规则
命题矩形框内仅显示序号（如 p1）；关系圆形符号：S ●、A ○、J/M ⊕、I 框内 /。`

export const DEMO_ORDINARY_JUDGMENT = [
  '某市某区人民法院',
  '民事判决书',
  '(2026)苏0106民初9001号',
  '原告：张某（已脱敏）。',
  '被告：李某（已脱敏）。',
  '本院认为，本案的争议焦点在于，被告是否应当向原告支付剩余劳务报酬及额外搬运费。依法成立的合同，自成立时生效。当事人应当按照约定全面履行自己的义务。双方在书面结算单中明确约定“工程完工后三十日内结清全部劳务费，逾期按日万分之三计息”，该约定系双方真实意思表示，对双方具有法律约束力。本案中，原、被告之间系劳务合同关系，原告已依约提供劳务，被告应按照双方约定给付劳务报酬。根据欠条和转账记录可以认定，被告尚欠原告劳务报酬11000元，被告应向原告支付该11000元。原告主张另有搬运费600元，但其提供的证据不足以证明其主张，本院不予支持。',
  '综上所述，依照《中华人民共和国民法典》第五百零二条、第五百零九条规定，判决如下：',
  '一、被告李某支付原告张某劳务报酬11000元；',
  '二、驳回原告张某的其他诉讼请求。',
].join('\n')

export const DEMO_REFERENCE_CASE = [
  '甲某诉某商贸服务部房屋租赁合同纠纷案',
  '入库编号：2026-07-2-109-001',
  '基本案情',
  '2006年1月1日，原告甲某（已脱敏）与被告某商贸服务部（已脱敏）签订《商铺租赁协议》，约定租期三十年。',
  '裁判理由',
  '本案的争议焦点是：涉案租赁合同约定租期超过二十年的部分是否有效，以及合同到期后继续使用租赁物的效力如何认定。关于第一个争议焦点，法律明确规定：“租赁期限不得超过二十年。超过二十年的，超过部分无效。”涉案商铺租期约定为三十年，故超过二十年的部分依法无效；未超过二十年的部分仍合法有效。',
  '关于第二个争议焦点，合同二十年期满后，承租人继续占有使用案涉商铺且出租人未提出异议，原租赁合同继续有效，但租赁期限转为不定期。综上所述，当事人对不定期租赁可以随时解除合同，但应当在合理期限之前通知对方。',
  '裁判要旨',
  '租赁合同约定租期超过二十年的，超过部分无效；期满后继续使用且无异议的，转为不定期租赁。',
].join('\n')

// ==================== 1. 指南解析与校验 ====================

export function resolveGuideVersion(
  coverText: string,
  headerText: string,
  fileName: string,
  manualOverride: string,
): string | null {
  for (const candidate of [coverText, headerText, fileName]) {
    const m = candidate.match(VERSION_REGEX)
    if (m) {
      return m[0].toLowerCase()
    }
  }
  const manual = manualOverride.trim()
  return manual ? manual : null
}

function extractThreeSections(bodyText: string): Record<string, string> {
  const sections: Record<string, string> = {}
  let current: string | null = null
  const buf: string[] = []

  const flush = () => {
    if (current && buf.join('\n').trim()) {
      sections[current] = buf.join('\n').trim()
    }
    buf.length = 0
  }

  for (const rawLine of bodyText.split(/\r?\n/)) {
    const line = rawLine.trim()
    if (/^(?:#{1,3}\s*)?(?:第?[四4]章|4\.)?\s*.*要素类型体系/.test(line)) {
      flush()
      current = 'ELEMENT_TYPES'
    } else if (/^(?:#{1,3}\s*)?(?:第?[五5]章|5\.)?\s*.*关系类型/.test(line)) {
      flush()
      current = 'RELATION_TYPES'
    } else if (/^(?:#{1,3}\s*)?(?:第?[六6]章|6\.)?\s*.*图示规则/.test(line)) {
      flush()
      current = 'DIAGRAM_SYMBOLS'
    } else if (/^#{1,2}\s+\S/.test(line)) {
      flush()
      current = null
    } else if (current) {
      buf.push(rawLine)
    }
  }
  flush()
  return sections
}

export function analyzeGuideInput(params: {
  extractionMode: GuideExtractionMode
  coverText: string
  headerText?: string
  fileName?: string
  bodyText: string
  manualVersionOverride?: string
  manualElementTypes?: string
  manualRelationTypes?: string
  manualDiagramSymbols?: string
}): GuideAnalysisResult {
  const versionNumber = resolveGuideVersion(
    params.coverText,
    params.headerText ?? '',
    params.fileName ?? '',
    params.manualVersionOverride ?? '',
  )

  const sections: Record<string, string> =
    params.extractionMode === 'MANUAL'
      ? {
          ...(params.manualElementTypes?.trim()
            ? { ELEMENT_TYPES: params.manualElementTypes.trim() }
            : {}),
          ...(params.manualRelationTypes?.trim()
            ? { RELATION_TYPES: params.manualRelationTypes.trim() }
            : {}),
          ...(params.manualDiagramSymbols?.trim()
            ? { DIAGRAM_SYMBOLS: params.manualDiagramSymbols.trim() }
            : {}),
        }
      : extractThreeSections(params.bodyText)

  const items: GuideReportItem[] = []
  let blocked = false

  if (!versionNumber) {
    blocked = true
    items.push({
      category: 'MISSING',
      code: 'VERSION',
      location: '封面/页眉/文件名',
      message: '未识别到指南版本号，请由创建者手工补录（GV-01）',
      suggestedFix: '填写版本号（如 v1.2）',
      blocking: true,
    })
  }

  for (const [key, label] of [
    ['ELEMENT_TYPES', '要素类型体系'],
    ['RELATION_TYPES', '命题间关系类型'],
    ['DIAGRAM_SYMBOLS', '法律论证结构的图示规则'],
  ] as const) {
    if (!sections[key]) {
      blocked = true
      items.push({
        category: 'MISSING',
        code: key,
        location: label,
        message: `缺少必需章节：${label}（FR-F1-07）`,
        suggestedFix: '补充章节或切换为模板粘贴/手工录入降级入口',
        blocking: true,
      })
    }
  }

  const elementSection = sections.ELEMENT_TYPES ?? ''
  const extractedSet = new Set<string>()
  for (const m of elementSection.matchAll(CODE_TOKEN_REGEX)) {
    extractedSet.add(m[1])
  }
  const extractedCodes = [...extractedSet]

  if (extractedSet.has('GM-C')) {
    blocked = true
    items.push({
      category: 'SEMANTIC_CONFLICT',
      code: 'GM-C',
      location: '§4.2 命题要素类型体系',
      message: '检测到禁止编码 GM-C：合同及合同解释属于个别规范判断子类 SM-C（FR-F4-04 / NC-IN-03）',
      suggestedFix: '修正为 SM-C 后重新导入',
      blocking: true,
    })
  }

  if (extractedSet.has('Non') && !extractedSet.has('Non-O')) {
    items.push({
      category: 'CODE_CONFLICT',
      code: 'Non',
      location: '§4.1 非命题要素',
      message: '检测到已废弃旧称 Non，现行基线已统一为 Non-O（D-02）',
      suggestedFix: '建议确认映射至 Non-O（不自动改写原文）',
      blocking: false,
    })
  }

  if (
    /合同及合同解释/.test(elementSection) &&
    /(?:一般规范|GM\s*类|归入\s*GM)/.test(elementSection) &&
    !extractedSet.has('GM-C')
  ) {
    items.push({
      category: 'CODE_CONFLICT',
      code: 'SM-C',
      location: '§4.2 命题要素类型体系',
      message:
        '检测到「合同及合同解释」被归入一般规范判断（GM 类）；应为 SM-C，只推荐、不阻断、不自动改写指南内容（SR-F1-04 / NC-IN-04）',
      suggestedFix: '推荐修正为 SM-C（待创建者确认）',
      blocking: false,
    })
  }

  if (elementSection) {
    const validSet = new Set(VALID_LABEL_CODES)
    for (const code of VALID_LABEL_CODES) {
      if (!extractedSet.has(code)) {
        items.push({
          category: 'MISSING',
          code,
          location: '§4 要素类型体系',
          message: `要素类型体系未显式包含内置基线编码：${code}`,
          suggestedFix: '核对指南是否启用该编码',
          blocking: false,
        })
      }
    }
    for (const code of extractedCodes) {
      if (!validSet.has(code) && code !== 'GM-C' && code !== 'Non') {
        items.push({
          category: 'EXTRA',
          code,
          location: '§4 要素类型体系',
          message: `检测到内置基线之外的扩展编码：${code}`,
          suggestedFix: '确认是否需要新指南版本登记',
          blocking: false,
        })
      }
    }
  }

  if (items.length === 0) {
    items.push({
      category: 'CONSISTENT',
      code: 'ALL',
      location: '三章节',
      message: '三章节完整且与唯一标签字典 15 码完全一致',
      blocking: false,
    })
  }

  return {
    versionNumber,
    gRev: versionNumber ? `gRev-${versionNumber}` : null,
    extractionMode: params.extractionMode,
    sections,
    extractedCodes,
    reportItems: items,
    bindingBlocked: blocked,
    hasCodeConflict: items.some((i) => i.category === 'CODE_CONFLICT'),
    autoRewriteGuide: false,
  }
}

// ==================== 2. 三类文书定位与元数据校验 ====================

export function extractCaseNo(docType: DocumentType, fullText: string): string | null {
  if (!fullText.trim()) return null
  const pattern =
    docType === 'ORDINARY_JUDGMENT'
      ? /[（(]\d{4}[）)][\u4e00-\u9fa5A-Za-z0-9]+\d+号/
      : docType === 'GUIDANCE_CASE'
        ? /指导案例\s*\d+\s*号/
        : /\b\d{4}-\d{2}-\d-\d{3}-\d{3}\b/
  const m = fullText.match(pattern)
  return m ? m[0].replace(/\s+/g, '') : null
}

export function locateDocumentReasoning(
  docType: DocumentType,
  fullText: string,
): DocumentLocateResult {
  const normalized = fullText.replace(/\r\n/g, '\n')
  if (!normalized.trim()) {
    return {
      status: 'AUTO_LOCATE_FAILED',
      candidates: [],
      message: '原文为空，自动定位失败，请进入人工框选（BR-EX-01）',
    }
  }

  const candidates: TextInterval[] = []
  if (docType === 'ORDINARY_JUDGMENT') {
    const startRe = /本院认为[：:，,]?/g
    const endRe = /判决如下|裁定如下/g
    for (const startMatch of normalized.matchAll(startRe)) {
      let start = (startMatch.index ?? 0) + startMatch[0].length
      while (start < normalized.length && /\s/.test(normalized[start])) start++
      endRe.lastIndex = start
      const endMatch = endRe.exec(normalized)
      if (endMatch) {
        let end = start
        for (let i = endMatch.index - 1; i >= start; i--) {
          if (normalized[i] === '。' || normalized[i] === '\n') {
            end = i + 1
            break
          }
        }
        if (end === start) end = endMatch.index
        while (end > start && /\s/.test(normalized[end - 1])) end--
        if (end > start) {
          candidates.push({ start16: start, end16: end })
        }
      }
    }
  } else {
    const headingRe = /^[ \t]*【?裁判理由】?[：:]?[ \t]*$/gm
    const nextSectionRe = /^[ \t]*【?(?:裁判要旨|裁判要点|相关法条|关联索引|裁判结果)】?[：:]?[ \t]*$/gm
    for (const hMatch of normalized.matchAll(headingRe)) {
      let start = (hMatch.index ?? 0) + hMatch[0].length
      while (start < normalized.length && (normalized[start] === '\r' || normalized[start] === '\n')) {
        start++
      }
      nextSectionRe.lastIndex = start
      const nextMatch = nextSectionRe.exec(normalized)
      let end = nextMatch ? nextMatch.index : normalized.length
      while (end > start && /\s/.test(normalized[end - 1])) end--
      if (end > start) {
        candidates.push({ start16: start, end16: end })
      }
    }
  }

  if (candidates.length === 0) {
    return {
      status: 'AUTO_LOCATE_FAILED',
      candidates: [],
      message: '未找到裁判理由锚点，请人工框选起止坐标（BR-EX-01）',
    }
  }
  if (candidates.length > 1) {
    return {
      status: 'MULTIPLE_CANDIDATES',
      candidates,
      message: `检测到 ${candidates.length} 个候选区间，请人工选择确认（BR-EX-01）`,
    }
  }
  return {
    status: 'LOCATED',
    candidates,
    message: '已自动定位唯一候选区间，请人工确认后固定（BR-EX-02）',
  }
}

export function validateDocumentMetadata(meta: DocumentMetadataInput): string[] {
  const errors: string[] = []
  const caseNo = meta.caseNo.trim()
  if (!caseNo || caseNo.length > 100) {
    errors.push('业务主键 caseNo 必填且长度 ≤ 100 字符（I-04 caseNoPolicy）')
  }
  if (meta.documentType === 'ORDINARY_JUDGMENT') {
    if (!meta.court?.trim()) errors.push('裁判法院必填')
    if (!meta.trialLevel || !['一审', '二审', '再审'].includes(meta.trialLevel)) {
      errors.push('审级必填且须为一审 / 二审 / 再审')
    }
    if (!meta.judgmentDate?.trim()) errors.push('裁判日期必填')
    if (!meta.causeOfAction?.trim()) errors.push('案由必填')
  } else {
    if (!meta.caseType?.trim()) errors.push('案例类型必填')
    if (!meta.caseName?.trim()) errors.push('案件名称必填')
  }
  return errors
}

// ==================== 3. 初切与切割版编辑 ====================

export function isSurrogateSplit(text: string, offset16: number): boolean {
  if (offset16 <= 0 || offset16 >= text.length) return false
  const prev = text.charCodeAt(offset16 - 1)
  const curr = text.charCodeAt(offset16)
  return prev >= 0xd800 && prev <= 0xdbff && curr >= 0xdc00 && curr <= 0xdfff
}

export function initialCut(reasoningText: string): CutUnit[] {
  if (!reasoningText) return []
  const raw: TextInterval[] = []
  let start = 0
  let inCnQuote = false
  let inAsciiQuote = false

  for (let i = 0; i < reasoningText.length; i++) {
    const ch = reasoningText[i]
    let closedJustNow = false
    if (ch === '“') {
      inCnQuote = true
    } else if (ch === '”') {
      inCnQuote = false
      closedJustNow = true
    } else if (ch === '"') {
      closedJustNow = inAsciiQuote
      inAsciiQuote = !inAsciiQuote
    }

    const inQuote = inCnQuote || inAsciiQuote
    if (!inQuote && (ch === '。' || ch === '；')) {
      let end = i + 1
      if (end < reasoningText.length && (reasoningText[end] === '”' || reasoningText[end] === '"')) {
        end++
        i++
      }
      raw.push({ start16: start, end16: end })
      start = end
    } else if (!inQuote && closedJustNow && i > start) {
      const prev = reasoningText[i - 1]
      const next = i + 1 < reasoningText.length ? reasoningText[i + 1] : ''
      const nextIsOuterPunct = next !== '' && '。；，、！？'.includes(next)
      if ((prev === '。' || prev === '；') && !nextIsOuterPunct) {
        const end = i + 1
        raw.push({ start16: start, end16: end })
        start = end
      }
    }
  }
  if (start < reasoningText.length) {
    raw.push({ start16: start, end16: reasoningText.length })
  }

  const merged: TextInterval[] = []
  for (let i = 0; i < raw.length; i++) {
    const cur = raw[i]
    const slice = reasoningText.slice(cur.start16, cur.end16).trim()
    if (TRANSITION_PHRASES.has(slice) && i + 1 < raw.length) {
      raw[i + 1] = { start16: cur.start16, end16: raw[i + 1].end16 }
    } else {
      merged.push(cur)
    }
  }

  return merged.map((iv, idx) => {
    const text = reasoningText.slice(iv.start16, iv.end16)
    const crossParagraph = text.trim().includes('\n')
    return {
      ordinal: idx + 1,
      start16: iv.start16,
      end16: iv.end16,
      text,
      crossParagraph,
      reasonCode: crossParagraph ? 'CROSS_PARAGRAPH' : undefined,
    }
  })
}

function renumberUnits(units: CutUnit[]): CutUnit[] {
  return units.map((u, idx) => ({ ...u, ordinal: idx + 1 }))
}

export function splitCutUnit(
  units: CutUnit[],
  reasoningText: string,
  ordinal: number,
  splitOffset16: number,
): CutUnit[] {
  const idx = ordinal - 1
  if (idx < 0 || idx >= units.length) {
    throw new Error(`单元序号越界：${ordinal}`)
  }
  const target = units[idx]
  if (splitOffset16 <= target.start16 || splitOffset16 >= target.end16) {
    throw new Error(`切点必须严格位于 (${target.start16}, ${target.end16}) 之内`)
  }
  if (isSurrogateSplit(reasoningText, splitOffset16)) {
    throw new Error('切点不得截断 UTF-16 代理对')
  }
  const leftText = reasoningText.slice(target.start16, splitOffset16)
  const rightText = reasoningText.slice(splitOffset16, target.end16)
  const left: CutUnit = {
    ordinal: 0,
    start16: target.start16,
    end16: splitOffset16,
    text: leftText,
    crossParagraph: leftText.trim().includes('\n'),
    reasonCode: leftText.trim().includes('\n') ? 'CROSS_PARAGRAPH' : 'BOUNDARY_ADJUSTED',
  }
  const right: CutUnit = {
    ordinal: 0,
    start16: splitOffset16,
    end16: target.end16,
    text: rightText,
    crossParagraph: rightText.trim().includes('\n'),
    reasonCode: rightText.trim().includes('\n') ? 'CROSS_PARAGRAPH' : 'BOUNDARY_ADJUSTED',
  }
  const next = [...units.slice(0, idx), left, right, ...units.slice(idx + 1)]
  return renumberUnits(next)
}

export function mergeCutUnits(
  units: CutUnit[],
  reasoningText: string,
  fromOrdinal: number,
  toOrdinal: number,
  reason?: string,
): CutUnit[] {
  if (fromOrdinal < 1 || toOrdinal > units.length || fromOrdinal >= toOrdinal) {
    throw new Error(`合并范围无效：[${fromOrdinal}, ${toOrdinal}]`)
  }
  const fromIdx = fromOrdinal - 1
  const toIdx = toOrdinal - 1
  const start16 = units[fromIdx].start16
  const end16 = units[toIdx].end16
  const text = reasoningText.slice(start16, end16)
  const crossParagraph = text.trim().includes('\n')
  const merged: CutUnit = {
    ordinal: 0,
    start16,
    end16,
    text,
    crossParagraph,
    reasonCode: crossParagraph ? 'CROSS_PARAGRAPH' : 'BOUNDARY_ADJUSTED',
    reason: reason?.trim() || undefined,
  }
  return renumberUnits([...units.slice(0, fromIdx), merged, ...units.slice(toIdx + 1)])
}

export function attachCutReason(units: CutUnit[], ordinal: number, reason: string): CutUnit[] {
  const idx = ordinal - 1
  if (idx < 0 || idx >= units.length) return units
  const next = units.slice()
  const u = next[idx]
  const len = u.end16 - u.start16
  const reasonCode =
    len > 200 ? 'TOO_LONG' : len < 8 ? 'TOO_SHORT' : u.crossParagraph ? 'CROSS_PARAGRAPH' : u.reasonCode
  next[idx] = { ...u, reasonCode, reason: reason.trim() || undefined }
  return next
}

export function inspectCutWarnings(units: CutUnit[]): CutWarning[] {
  const warnings: CutWarning[] = []
  for (const u of units) {
    const len = u.end16 - u.start16
    const missingReason = !u.reason || !u.reason.trim()
    if (len > 200) {
      warnings.push({
        ordinal: u.ordinal,
        code: 'TOO_LONG',
        length16: len,
        message: `要素 #${u.ordinal} 超过 200 字（当前 ${len}），请确认并填写保留理由（FR-F3-04）`,
        requiresReason: missingReason,
      })
    } else if (len < 8) {
      warnings.push({
        ordinal: u.ordinal,
        code: 'TOO_SHORT',
        length16: len,
        message: `要素 #${u.ordinal} 少于 8 字（当前 ${len}），请确认并填写保留理由（FR-F3-04）`,
        requiresReason: missingReason,
      })
    }
    if (u.crossParagraph) {
      warnings.push({
        ordinal: u.ordinal,
        code: 'CROSS_PARAGRAPH',
        length16: len,
        message: `要素 #${u.ordinal} 为跨段要素，将计入差异关注项（FR-F3-05）`,
        requiresReason: false,
      })
    }
  }
  return warnings
}

export function internalCutOffsets(units: CutUnit[]): number[] {
  if (units.length <= 1) return []
  return units.slice(0, -1).map((u) => u.end16)
}

// ==================== 4. 切割一致性计算（与后端 CutConsistencyEvaluator 同口径） ====================

export function evaluateSingleCut(
  reportId: string,
  cuts: number[],
  threshold = 0.1,
): CutReport {
  if (cuts.length === 0) {
    return {
      reportId,
      singleResult: true,
      toleranceChars: 2,
      threshold,
      matchedCount: 0,
      unmatchedCount: 0,
      medianBoundaryCount: 0,
      diffRate: null,
      guideConsistency: null,
      guideConsistencyGate: false,
      outcome: 'FAIL_ALIGNING',
      recommendedRoute: 'FAIL_T04',
      note: ZERO_DENOMINATOR_NOTE,
    }
  }
  return {
    reportId,
    singleResult: true,
    toleranceChars: 2,
    threshold,
    matchedCount: 0,
    unmatchedCount: 0,
    medianBoundaryCount: cuts.length,
    diffRate: 0,
    guideConsistency: null,
    guideConsistencyGate: false,
    outcome: 'PASS',
    recommendedRoute: 'PASS_SINGLE_RESULT',
    note: '单份，无一致性数据',
  }
}

export function evaluateCutPair(
  reportId: string,
  cutsA: number[],
  cutsB: number[],
  toleranceChars = 2,
  threshold = 0.1,
): CutReport {
  const a = [...cutsA].sort((x, y) => x - y)
  const b = [...cutsB].sort((x, y) => x - y)
  const n = a.length
  const m = b.length
  const median = (n + m) / 2

  if (median === 0) {
    return {
      reportId,
      singleResult: false,
      toleranceChars,
      threshold,
      matchedCount: 0,
      unmatchedCount: 0,
      medianBoundaryCount: 0,
      diffRate: null,
      guideConsistency: null,
      guideConsistencyGate: false,
      outcome: 'FAIL_ALIGNING',
      recommendedRoute: 'FAIL_T04',
      note: ZERO_DENOMINATOR_NOTE,
    }
  }

  const bestCount: number[][] = Array.from({ length: n + 1 }, () => Array(m + 1).fill(0))
  const bestOffset: number[][] = Array.from({ length: n + 1 }, () => Array(m + 1).fill(0))

  const isBetter = (c1: number, o1: number, c2: number, o2: number) =>
    c1 !== c2 ? c1 > c2 : o1 < o2

  for (let i = n - 1; i >= 0; i--) {
    for (let j = m - 1; j >= 0; j--) {
      let cBest = bestCount[i + 1][j]
      let oBest = bestOffset[i + 1][j]
      if (isBetter(bestCount[i][j + 1], bestOffset[i][j + 1], cBest, oBest)) {
        cBest = bestCount[i][j + 1]
        oBest = bestOffset[i][j + 1]
      }
      const dist = Math.abs(a[i] - b[j])
      if (dist <= toleranceChars) {
        const cMatch = 1 + bestCount[i + 1][j + 1]
        const oMatch = dist + bestOffset[i + 1][j + 1]
        if (isBetter(cMatch, oMatch, cBest, oBest)) {
          cBest = cMatch
          oBest = oMatch
        }
      }
      bestCount[i][j] = cBest
      bestOffset[i][j] = oBest
    }
  }

  const matched = bestCount[0][0]
  const unmatched = n - matched + (m - matched)
  const diffRate = unmatched / median
  const guideConsistency = (2 * matched) / (n + m)
  const outcome = diffRate <= threshold ? 'PASS' : 'FAIL_ALIGNING'

  return {
    reportId,
    singleResult: false,
    toleranceChars,
    threshold,
    matchedCount: matched,
    unmatchedCount: unmatched,
    medianBoundaryCount: median,
    diffRate,
    guideConsistency,
    guideConsistencyGate: guideConsistency > 0.8,
    outcome,
    recommendedRoute: outcome === 'PASS' ? 'PASS_DIFF_RATE' : 'FAIL_T04',
    note:
      outcome === 'PASS'
        ? 'SRS 差异率达标，可确定统一切割版进入要素标注'
        : 'SRS 差异率超阈值，进入切割待对齐（即使指南一致率 > 80% 亦不得直接放行）',
  }
}

export const CUTTING_EDITABLE_STATES: ReadonlySet<string> = new Set([
  'PENDING_CUT',
  'CUT_VERIFYING',
  'CUT_ALIGNING',
])

export interface WorkCutAccessState {
  visible: boolean
  editable: boolean
  readOnlyReason: string | null
}

/** 判定 WorkCutPage 的工作区可见性与可编辑性（守卫 NOT_VISIBLE / 加载失败 / 已过切割阶段）。 */
export function resolveWorkCutAccess(params: {
  standalonePreview: boolean
  actorId: string
  loading: boolean
  hasError: boolean
  workLoaded: boolean
  workState?: string
}): WorkCutAccessState {
  if (params.standalonePreview) {
    return { visible: true, editable: true, readOnlyReason: null }
  }
  if (!params.actorId.trim() || params.loading || params.hasError || !params.workLoaded) {
    return { visible: false, editable: false, readOnlyReason: null }
  }
  if (params.workState && !CUTTING_EDITABLE_STATES.has(params.workState)) {
    return {
      visible: true,
      editable: false,
      readOnlyReason: `当前工作项状态为 ${params.workState}，已离开切割阶段，切分记录仅只读查看。`,
    }
  }
  return { visible: true, editable: true, readOnlyReason: null }
}

export function canEscalateProportionDispute(
  reports: CutReport[],
  recutPerformed: boolean,
): boolean {
  if (!recutPerformed) return false
  const validIds = new Set(
    reports
      .filter(
        (r) =>
          !r.singleResult &&
          r.medianBoundaryCount > 0 &&
          r.diffRate !== null &&
          r.diffRate > r.threshold &&
          r.outcome === 'FAIL_ALIGNING',
      )
      .map((r) => r.reportId),
  )
  return validIds.size >= 2
}
