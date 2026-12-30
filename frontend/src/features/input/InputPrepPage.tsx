import { useActionTarget } from '../platform/ActionFeedback'
import { ActionHint } from '../platform/ActionHint'
import { useCallback, useEffect, useMemo, useState } from 'react'
import { apiRequest, getActorId } from '../../api/client'
import { useActorId } from '../../api/useActor'
import { Link } from '../../router'
import { ErrorNotice, JsonDetails, PageHeader } from '../platform/ui'
import {
  analyzeGuideInput,
  DEMO_GUIDE_SAMPLE,
  DEMO_ORDINARY_JUDGMENT,
  DEMO_REFERENCE_CASE,
  extractCaseNo,
  initialCut,
  LABEL_DICTIONARY,
  locateDocumentReasoning,
  resolveReasoningRange,
  type TextInterval,
  validateDocumentMetadata,
  type DocumentType,
  type GuideExtractionMode,
} from './inputLogic'
import './input.css'

type PrepTab = 'guide' | 'document' | 'dictionary'
type DuplicatePolicy = 'REJECT_OR_PROMPT' | 'SAVE_AS_NEW' | 'OVERWRITE' | 'USE_EXISTING' | 'SKIP'

const REPORT_CATEGORY_LABELS: Record<string, string> = {
  CONSISTENT: '一致',
  MISSING: '缺失',
  EXTRA: '多余',
  CODE_CONFLICT: '编码冲突',
  SEMANTIC_CONFLICT: '语义冲突',
}

type ServerGuideRecord = {
  gRev: string
  versionNumber: string
  title?: string
  status: string
  importedAtUtc?: string
  boundAtUtc?: string | null
  boundBy?: string | null
}

type DocumentReceipt = {
  docId: string
  dRev: string
  revision: { reasoningInterval?: TextInterval }
  reusedExisting: boolean
}

type ServerDocumentRecord = {
  reasoningInterval?: TextInterval
  docId: string
  dRev: string
  documentType: string
  caseNo: string
  createdAtUtc?: string
}

export function InputPrepPage() {
  const actorId = useActorId()
  const [tab, setTab] = useState<PrepTab>('guide')

  // ---------- 指南导入状态 ----------
  const [extractionMode, setExtractionMode] = useState<GuideExtractionMode>('PARSED')
  const [coverText, setCoverText] = useState('中文裁判文书说理部分法律论证结构标注与图示指南 v1.2')
  const [fileName, setFileName] = useState('guide_v1.2.md')
  const [manualVersion, setManualVersion] = useState('')
  const [guideBody, setGuideBody] = useState(DEMO_GUIDE_SAMPLE)
  const [manualElements, setManualElements] = useState('')
  const [manualRelations, setManualRelations] = useState('')
  const [manualDiagrams, setManualDiagrams] = useState('')
  const [guideDuplicatePolicy, setGuideDuplicatePolicy] =
    useState<DuplicatePolicy>('REJECT_OR_PROMPT')
  const [guideSubmitting, setGuideSubmitting] = useState(false)
  const [guideConfirming, setGuideConfirming] = useState<string | null>(null)
  const [guideResult, setGuideResult] = useState<unknown>(null)
  const actionTarget = useActionTarget()
  const [guideError, setGuideError] = useState<unknown>(null)
  const [serverGuides, setServerGuides] = useState<ServerGuideRecord[]>([])

  // ---------- 文书导入状态 ----------
  const [docType, setDocType] = useState<DocumentType>('ORDINARY_JUDGMENT')
  const [docText, setDocText] = useState(DEMO_ORDINARY_JUDGMENT)
  const [caseNo, setCaseNo] = useState('(2026)苏0106民初9001号')
  const [court, setCourt] = useState('某市某区人民法院')
  const [trialLevel, setTrialLevel] = useState('一审')
  const [judgmentDate, setJudgmentDate] = useState('2026-03-18')
  const [causeOfAction, setCauseOfAction] = useState('劳务合同纠纷')
  const [caseType, setCaseType] = useState('参考案例')
  const [caseName, setCaseName] = useState('甲某诉某商贸服务部房屋租赁合同纠纷案')
  const [manualStart, setManualStart] = useState('')
  const [manualEnd, setManualEnd] = useState('')
  const [docDuplicatePolicy, setDocDuplicatePolicy] = useState<DuplicatePolicy>('REJECT_OR_PROMPT')
  const [docSubmitting, setDocSubmitting] = useState(false)
  const [docResult, setDocResult] = useState<{ receipt: DocumentReceipt; requested: TextInterval } | null>(null)
  const fixedRange = docResult?.receipt.revision?.reasoningInterval
  const matchesRequest = docResult && fixedRange &&
    fixedRange.start16 === docResult.requested.start16 && fixedRange.end16 === docResult.requested.end16
  const [docError, setDocError] = useState<unknown>(null)
  const [serverDocs, setServerDocs] = useState<ServerDocumentRecord[]>([])

  const refreshServerLists = useCallback(async (expectedActor: string) => {
    if (!expectedActor) {
      setServerGuides([])
      setServerDocs([])
      return
    }
    try {
      const [gRes, dRes] = await Promise.all([
        apiRequest<{ guides: ServerGuideRecord[] }>('annotation/guides'),
        apiRequest<{ documents: ServerDocumentRecord[] }>('annotation/documents'),
      ])
      if (getActorId() !== expectedActor) return
      setServerGuides(Array.isArray(gRes.guides) ? gRes.guides : [])
      setServerDocs(Array.isArray(dRes.documents) ? dRes.documents : [])
    } catch {
      // 未登录或服务端尚未启动时静默降级，不阻断本地预览
    }
  }, [])

  // 切换操作人时立即清空服务端响应、错误与在途提交态，避免切主体后按钮卡死或串数据
  useEffect(() => {
    setGuideSubmitting(false)
    setGuideConfirming(null)
    setGuideResult(null)
    setGuideError(null)
    setDocSubmitting(false)
    setDocResult(null)
    setDocError(null)
    void refreshServerLists(actorId)
  }, [actorId, refreshServerLists])

  const guideAnalysis = useMemo(
    () =>
      analyzeGuideInput({
        extractionMode,
        coverText,
        fileName,
        bodyText: guideBody,
        manualVersionOverride: manualVersion,
        manualElementTypes: manualElements,
        manualRelationTypes: manualRelations,
        manualDiagramSymbols: manualDiagrams,
      }),
    [
      extractionMode,
      coverText,
      fileName,
      guideBody,
      manualVersion,
      manualElements,
      manualRelations,
      manualDiagrams,
    ],
  )

  const normalizedDocText = useMemo(() => docText.replace(/\r\n/g, '\n'), [docText])
  const docLocate = useMemo(
    () => locateDocumentReasoning(docType, normalizedDocText),
    [docType, normalizedDocText],
  )
  const automaticRange = docLocate.status === 'LOCATED' ? docLocate.candidates[0] : undefined
  const { range: effectiveRange, error: rangeError } = resolveReasoningRange(
    normalizedDocText, automaticRange, manualStart, manualEnd,
  )

  const previewInitialUnits = useMemo(() => {
    if (!effectiveRange) return []
    return initialCut(normalizedDocText.slice(effectiveRange.start16, effectiveRange.end16))
  }, [effectiveRange, normalizedDocText])

  const metadataErrors = useMemo(
    () =>
      validateDocumentMetadata({
        documentType: docType,
        caseNo,
        court,
        trialLevel,
        judgmentDate,
        causeOfAction,
        caseType,
        caseName,
      }),
    [docType, caseNo, court, trialLevel, judgmentDate, causeOfAction, caseType, caseName],
  )

  function loadDemoDoc(kind: DocumentType) {
    setDocType(kind)
    setManualStart('')
    setManualEnd('')
    setDocResult(null)
    setDocError(null)
    if (kind === 'ORDINARY_JUDGMENT') {
      setDocText(DEMO_ORDINARY_JUDGMENT)
      setCaseNo(extractCaseNo('ORDINARY_JUDGMENT', DEMO_ORDINARY_JUDGMENT) ?? '')
      setCourt('某市某区人民法院')
      setTrialLevel('一审')
      setJudgmentDate('2026-03-18')
      setCauseOfAction('劳务合同纠纷')
    } else {
      setDocText(DEMO_REFERENCE_CASE)
      setCaseNo(extractCaseNo('REFERENCE_CASE', DEMO_REFERENCE_CASE) ?? '2026-07-2-109-001')
      setCaseType(kind === 'GUIDANCE_CASE' ? '指导性案例' : '参考案例')
      setCaseName('甲某诉某商贸服务部房屋租赁合同纠纷案')
    }
  }

  async function submitGuideImport() {
    const requestActor = getActorId()
    setGuideSubmitting(true)
    setGuideError(null)
    setGuideResult(null)
    const ext = fileName.includes('.') ? fileName.split('.').pop()?.toUpperCase() : 'MD'
    try {
      const response = await apiRequest<unknown>('annotation/guides/import', {
        method: 'POST',
        autoIdempotency: true,
        body: {
          extractionMode,
          fileFormat: ext || 'MD',
          coverText,
          fileName,
          bodyText: guideBody,
          manualVersionOverride: manualVersion.trim() || undefined,
          manualElementTypesSection: manualElements || undefined,
          manualRelationTypesSection: manualRelations || undefined,
          manualDiagramSymbolsSection: manualDiagrams || undefined,
          duplicatePolicy: guideDuplicatePolicy,
        },
      })
      if (getActorId() !== requestActor) return
      setGuideResult(response)
      await refreshServerLists(requestActor)
    } catch (err) {
      if (getActorId() !== requestActor) return
      setGuideError(err)
    } finally {
      if (getActorId() === requestActor) {
        setGuideSubmitting(false)
      }
    }
  }

  async function confirmGuideBind(gRev: string) {
    const requestActor = getActorId()
    setGuideConfirming(gRev)
    setGuideError(null)
    try {
      const response = await apiRequest<unknown>(
        `annotation/guides/${encodeURIComponent(gRev)}/confirm`,
        {
          method: 'POST',
          autoIdempotency: true,
          body: {},
        },
      )
      if (getActorId() !== requestActor) return
      setGuideResult(response)
      await refreshServerLists(requestActor)
    } catch (err) {
      if (getActorId() !== requestActor) return
      setGuideError(err)
    } finally {
      if (getActorId() === requestActor) {
        setGuideConfirming(null)
      }
    }
  }

  async function submitDocumentImport() {
    if (!effectiveRange) return
    const requestActor = getActorId()
    setDocSubmitting(true)
    setDocError(null)
    setDocResult(null)
    try {
      const response = await apiRequest<DocumentReceipt>('annotation/documents/import', {
        method: 'POST',
        autoIdempotency: true,
        body: {
          documentType: docType,
          fileFormat: 'TXT',
          caseNo: caseNo.trim(),
          manualRangeOverride: effectiveRange,
          fullText: normalizedDocText,
          duplicatePolicy: docDuplicatePolicy,
          metadata:
            docType === 'ORDINARY_JUDGMENT'
              ? { caseNo: caseNo.trim(), court, trialLevel, judgmentDate, causeOfAction }
              : { caseNo: caseNo.trim(), caseType, caseName },
        },
      })
      if (getActorId() !== requestActor) return
      setDocResult({ receipt: response, requested: effectiveRange })
      await refreshServerLists(requestActor)
    } catch (err) {
      if (getActorId() !== requestActor) return
      setDocError(err)
    } finally {
      if (getActorId() === requestActor) {
        setDocSubmitting(false)
      }
    }
  }

  const nonPropLabels = LABEL_DICTIONARY.labels.filter((l) => l.kind === 'NON_PROPOSITION')
  const propLabels = LABEL_DICTIONARY.labels.filter((l) => l.kind === 'PROPOSITION')

  return (
    <div className="page" data-input-page="prep">
      <PageHeader
        title="输入准备 · 指南与文书导入"
        subtitle="先确认指南版本，再导入文书并核对裁判理由。完成后前往任务列表配置分工。"
        actions={
          <Link to="/platform/tasks" className="btn btn-secondary">
            前往任务列表
          </Link>
        }
      />

      <div className="input-tabs" role="tablist" aria-label="输入准备功能切换">
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'guide'}
          className={`input-tab ${tab === 'guide' ? 'active' : ''}`}
          onClick={() => setTab('guide')}
        >
          1. 指南导入与校验
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'document'}
          className={`input-tab ${tab === 'document' ? 'active' : ''}`}
          onClick={() => setTab('document')}
        >
          2. 文书导入与范围确认
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'dictionary'}
          className={`input-tab ${tab === 'dictionary' ? 'active' : ''}`}
          onClick={() => setTab('dictionary')}
        >
          3. 标签字典
        </button>
      </div>

      {tab === 'guide' && (
        <section className="panel" data-panel="guide-import">
          <div className="input-field-row">
            <div className="input-field">
              <label htmlFor="guide-mode">解析方式</label>
              <select
                id="guide-mode"
                value={extractionMode}
                onChange={(e) => setExtractionMode(e.target.value as GuideExtractionMode)}
              >
                <option value="PARSED">自动解析指南正文</option>
                <option value="TEMPLATE_PASTE">从模板粘贴</option>
                <option value="MANUAL">手工录入三章节</option>
              </select>
            </div>
            <div className="input-field">
              <label htmlFor="guide-cover">指南封面或标题</label>
              <input
                id="guide-cover"
                value={coverText}
                onChange={(e) => setCoverText(e.target.value)}
              />
            </div>
            <div className="input-field">
              <label htmlFor="guide-file">文件名</label>
              <input
                id="guide-file"
                value={fileName}
                onChange={(e) => setFileName(e.target.value)}
              />
            </div>
            <div className="input-field">
              <label htmlFor="guide-ver">未识别时补填版本号</label>
              <input
                id="guide-ver"
                placeholder="如 v1.2"
                value={manualVersion}
                onChange={(e) => setManualVersion(e.target.value)}
              />
            </div>
            <div className="input-field">
              <label htmlFor="guide-dup">同版本号冲突策略</label>
              <select
                id="guide-dup"
                value={guideDuplicatePolicy}
                onChange={(e) => setGuideDuplicatePolicy(e.target.value as DuplicatePolicy)}
              >
                <option value="REJECT_OR_PROMPT">冲突提示</option>
                <option value="SAVE_AS_NEW">另存为新版本</option>
                <option value="OVERWRITE">覆盖未绑定版本</option>
              </select>
            </div>
          </div>

          {extractionMode === 'MANUAL' ? (
            <div className="input-field-row">
              <div className="input-field">
                <label htmlFor="manual-el">§4 要素类型体系</label>
                <textarea
                  id="manual-el"
                  value={manualElements}
                  onChange={(e) => setManualElements(e.target.value)}
                  placeholder="粘贴或输入 15 码要素定义（含 SM-C，禁用 GM-C）"
                />
              </div>
              <div className="input-field">
                <label htmlFor="manual-rel">§5 命题间关系类型</label>
                <textarea
                  id="manual-rel"
                  value={manualRelations}
                  onChange={(e) => setManualRelations(e.target.value)}
                  placeholder="S / A / J / M / I 关系规则"
                />
              </div>
              <div className="input-field">
                <label htmlFor="manual-dia">§6 图示规则</label>
                <textarea
                  id="manual-dia"
                  value={manualDiagrams}
                  onChange={(e) => setManualDiagrams(e.target.value)}
                  placeholder="命题矩形与五类关系符号规则"
                />
              </div>
            </div>
          ) : (
            <div className="input-field">
              <label htmlFor="guide-body">指南正文（自动抽取三必需章节）</label>
              <textarea
                id="guide-body"
                value={guideBody}
                onChange={(e) => setGuideBody(e.target.value)}
              />
            </div>
          )}

          <div className="placeholder-actions" style={{ marginTop: 12 }}>
            <button
              type="button"
              className="btn btn-primary"
              disabled={guideAnalysis.bindingBlocked || guideSubmitting}
              onClickCapture={actionTarget.capture} onClick={submitGuideImport}
            >
              {guideSubmitting ? '提交中…' : '提交指南导入'}
            </button>
            {guideAnalysis.bindingBlocked && !guideSubmitting && <ActionHint>请先处理下方校验报告中的阻断项</ActionHint>}
            <details className="json-details">
              <summary>填入示例指南（将替换当前正文）</summary>
            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => {
                setExtractionMode('PARSED')
                setGuideBody(DEMO_GUIDE_SAMPLE)
              }}
            >
              载入 v1.2 标准示例
            </button>
            <button
              type="button"
              className="btn btn-ghost"
              onClick={() => {
                setExtractionMode('PARSED')
                setGuideBody(
                  DEMO_GUIDE_SAMPLE.replace(
                    'SM-C 合同及合同解释',
                    '合同及合同解释（归入一般规范判断 GM 类）',
                  ),
                )
              }}
            >
              模拟编码冲突（不阻断）
            </button>
            </details>
          </div>

          <div className="input-metrics">
            <div className="input-metric-card">
              <div className="input-metric-label">识别版本号</div>
              <div className="input-metric-value">{guideAnalysis.gRev ?? '未识别（阻断）'}</div>
            </div>
            <div className="input-metric-card">
              <div className="input-metric-label">必需章节</div>
              <div className="input-metric-value">
                {Object.keys(guideAnalysis.sections).length} / 3
              </div>
            </div>
            <div className="input-metric-card">
              <div className="input-metric-label">已识别编码</div>
              <div className="input-metric-value">{guideAnalysis.extractedCodes.length} / 15</div>
            </div>
            <div className="input-metric-card">
              <div className="input-metric-label">绑定状态</div>
              <div className="input-metric-value">
                {guideAnalysis.bindingBlocked ? <span className="badge badge-attention">阻断绑定</span> : '待确认绑定'}
              </div>
            </div>
          </div>

          {serverGuides.length > 0 && (
            <div style={{ marginTop: 14 }} data-panel="server-guides">
              <h3 className="sub-heading">已登记指南版本（{serverGuides.length}）</h3>
              <ul className="input-report-list">
                {serverGuides.map((g) => (
                  <li key={g.gRev} className="input-report-item ok">
                    <div
                      style={{
                        display: 'flex',
                        justifyContent: 'space-between',
                        alignItems: 'center',
                        gap: 8,
                        flexWrap: 'wrap',
                      }}
                    >
                      <span>
                        <strong>{g.gRev}</strong> · {g.versionNumber} · 状态：
                        <strong>{g.status === 'PENDING_CONFIRM' ? '待确认' : g.status === 'BOUND' ? '已绑定' : g.status}</strong>
                        {g.boundBy && <>（绑定人：{g.boundBy}）</>}
                      </span>
                      {g.status === 'PENDING_CONFIRM' && (
                        <button
                          type="button"
                          className="btn btn-primary"
                          disabled={guideConfirming === g.gRev}
                          onClickCapture={actionTarget.capture} onClick={() => confirmGuideBind(g.gRev)}
                        >
                          {guideConfirming === g.gRev ? '绑定中…' : '确认绑定'}
                        </button>
                      )}
                    </div>
                  </li>
                ))}
              </ul>
            </div>
          )}

          <h3 className="sub-heading">校验报告（共 {guideAnalysis.reportItems.length} 项）</h3>
          <ul className="input-report-list">
            {guideAnalysis.reportItems.map((item, idx) => (
              <li
                key={`${item.code}-${idx}`}
                className={`input-report-item ${
                  item.blocking
                    ? 'blocking'
                    : item.category === 'CONSISTENT'
                      ? 'ok'
                      : 'warning'
                }`}
              >
                <strong>
                  <span title={`分类编码：${item.category}`}>
                    [{REPORT_CATEGORY_LABELS[item.category] ?? item.category}]
                  </span>{' '}
                  {item.code} · {item.location}
                  {item.blocking ? '（阻断）' : '（不阻断）'}
                </strong>
                <p style={{ margin: '4px 0 0' }}>{item.message}</p>
                {item.suggestedFix && (
                  <small className="muted">建议：{item.suggestedFix}</small>
                )}
              </li>
            ))}
          </ul>

          <ErrorNotice target={actionTarget} error={guideError} />
          {guideResult !== null && <JsonDetails value={guideResult} label="技术详情" />}
        </section>
      )}

      {tab === 'document' && (
        <section className="panel" data-panel="document-import">
          <div className="input-field-row document-metadata">
            <div className="input-field">
              <label htmlFor="doc-type">文书类型</label>
              <select
                id="doc-type"
                value={docType}
                onChange={(e) => setDocType(e.target.value as DocumentType)}
              >
                <option value="ORDINARY_JUDGMENT">原始判决书</option>
                <option value="GUIDANCE_CASE">指导性案例</option>
                <option value="REFERENCE_CASE">参考案例</option>
              </select>
            </div>
            <div className="input-field">
              <label htmlFor="doc-caseno">案号（必填）</label>
              <input
                id="doc-caseno"
                aria-describedby="doc-meta-help"
                value={caseNo}
                onChange={(e) => setCaseNo(e.target.value)}
              />
            </div>
            <div className="input-field">
              <label htmlFor="doc-dup">案号重复时</label>
              <select
                id="doc-dup"
                value={docDuplicatePolicy}
                onChange={(e) => setDocDuplicatePolicy(e.target.value as DuplicatePolicy)}
              >
                <option value="REJECT_OR_PROMPT">提示案号重复</option>
                <option value="USE_EXISTING">复用已有版本</option>
                <option value="SAVE_AS_NEW">另存为新版本</option>
              </select>
            </div>
            {docType === 'ORDINARY_JUDGMENT' ? (
              <>
                <div className="input-field">
                  <label htmlFor="doc-court">裁判法院</label>
                  <input id="doc-court" value={court} onChange={(e) => setCourt(e.target.value)} />
                </div>
                <div className="input-field">
                  <label htmlFor="doc-level">审级</label>
                  <select
                    id="doc-level"
                    value={trialLevel}
                    onChange={(e) => setTrialLevel(e.target.value)}
                  >
                    <option value="一审">一审</option>
                    <option value="二审">二审</option>
                    <option value="再审">再审</option>
                  </select>
                </div>
                <div className="input-field">
                  <label htmlFor="doc-date">裁判日期</label>
                  <input
                    id="doc-date"
                    value={judgmentDate}
                    onChange={(e) => setJudgmentDate(e.target.value)}
                  />
                </div>
                <div className="input-field">
                  <label htmlFor="doc-cause">案由</label>
                  <input
                    id="doc-cause"
                    value={causeOfAction}
                    onChange={(e) => setCauseOfAction(e.target.value)}
                  />
                </div>
              </>
            ) : (
              <>
                <div className="input-field">
                  <label htmlFor="doc-casetype">案例类型</label>
                  <input
                    id="doc-casetype"
                    value={caseType}
                    onChange={(e) => setCaseType(e.target.value)}
                  />
                </div>
                <div className="input-field">
                  <label htmlFor="doc-casename">案件名称</label>
                  <input
                    id="doc-casename"
                    value={caseName}
                    onChange={(e) => setCaseName(e.target.value)}
                  />
                </div>
              </>
            )}
          </div>
          <p className="hint" id="doc-meta-help">
            案号（caseNo）为业务主键，最多 100 字。其余必填项随文书类型切换。
          </p>

          <div className="placeholder-actions" style={{ marginBottom: 12 }}>
            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => loadDemoDoc('ORDINARY_JUDGMENT')}
            >
              载入脱敏演示文书一（普通判决书）
            </button>
            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => loadDemoDoc('REFERENCE_CASE')}
            >
              载入脱敏演示文书二（参考案例）
            </button>
          </div>

          <div className="input-grid-2">
            <div className="input-field">
              <label htmlFor="doc-fulltext">文书原文（UTF-16 逐字保留，非裁判理由区只读）</label>
              <textarea
                id="doc-fulltext"
                style={{ minHeight: 220 }}
                value={docText}
                onChange={(e) => {
                  const next = e.target.value
                  setDocText(next)
                  const detected = extractCaseNo(docType, next)
                  if (detected) setCaseNo(detected)
                }}
              />
              <div className="input-field-row" style={{ marginTop: 8 }}>
                <div className="input-field">
                  <label htmlFor="range-start">起点 start16（含）</label>
                  <input
                    id="range-start"
                    inputMode="numeric"
                    placeholder={automaticRange ? String(automaticRange.start16) : '请填写'}
                    value={manualStart}
                    onChange={(e) => setManualStart(e.target.value)}
                  />
                </div>
                <div className="input-field">
                  <label htmlFor="range-end">终点 end16（不含）</label>
                  <input
                    id="range-end"
                    inputMode="numeric"
                    placeholder={automaticRange ? String(automaticRange.end16) : '请填写'}
                    value={manualEnd}
                    onChange={(e) => setManualEnd(e.target.value)}
                  />
                </div>
              </div>
              <p className="hint">{automaticRange
                ? `自动定位 [${automaticRange.start16}, ${automaticRange.end16})。可单独调整任一端，留空的一端沿用自动值。`
                : docLocate.message}</p>
              {rangeError && <p role="alert" className="notice notice-error">{rangeError}</p>}
            </div>

            <div>
              <h3 className="sub-heading" style={{ marginTop: 0 }}>
                裁判理由定位预览
              </h3>
              <p className={effectiveRange ? 'next-step-note' : 'notice action-required'} style={{ marginTop: 0 }}>
                {effectiveRange
                  ? `将提交区间 [${effectiveRange.start16}, ${effectiveRange.end16})，初切 U 单元 ${previewInitialUnits.length} 个`
                  : '请先确认有效的裁判理由区间。'}
              </p>
              <div className="input-highlight-box">
                {effectiveRange ? (
                  <>
                    <span>{normalizedDocText.slice(0, effectiveRange.start16)}</span>
                    <mark className="input-highlight-mark">
                      {normalizedDocText.slice(effectiveRange.start16, effectiveRange.end16)}
                    </mark>
                    <span>{normalizedDocText.slice(effectiveRange.end16)}</span>
                  </>
                ) : (
                  normalizedDocText
                )}
              </div>
            </div>
          </div>

          {metadataErrors.length > 0 && (
            <div className="notice notice-error" role="alert" style={{ marginTop: 12 }}>
              <strong>文书元数据或案号校验未通过</strong>
              <ul className="detail-list">
                {metadataErrors.map((msg) => (
                  <li key={msg}>{msg}</li>
                ))}
              </ul>
            </div>
          )}

          <div className="placeholder-actions" style={{ marginTop: 12 }}>
            <button
              type="button"
              className="btn btn-primary"
              disabled={!effectiveRange || metadataErrors.length > 0 || docSubmitting}
              onClick={submitDocumentImport}
            >
              {docSubmitting ? '提交中…' : '确认固定并导入'}
            </button>
            {!effectiveRange && !docSubmitting && <ActionHint>请先确认裁判理由区间</ActionHint>}
          </div>

          <ErrorNotice error={docError} />
          {docResult && (
            <div data-range-receipt role="status" className={matchesRequest ? 'notice notice-ok' : 'notice notice-warn'}>
              <strong>{docResult.receipt.docId} / {docResult.receipt.dRev} · {docResult.receipt.reusedExisting ? '复用已有版本' : '已导入'}</strong>
              <p>
                提交区间 [{docResult.requested.start16}, {docResult.requested.end16}) · {fixedRange
                  ? `已固定裁判理由 [${fixedRange.start16}, ${fixedRange.end16})`
                  : '回执缺少固定区间'}
              </p>
              {!matchesRequest && <p>未确认固定区间与提交值一致。请核对文书版本及案号去重策略。</p>}
              <JsonDetails value={docResult.receipt} label="技术详情" />
            </div>
          )}

          {serverDocs.length > 0 && (
            <div style={{ marginTop: 14 }} data-panel="server-documents">
              <h3 className="sub-heading">已固定文书版本（{serverDocs.length}）</h3>
              <ul className="input-report-list">
                {serverDocs.map((d) => (
                  <li key={`${d.docId}-${d.dRev}`} className="input-report-item ok">
                    <strong>
                      {d.docId} / {d.dRev}
                    </strong>{' '}
                    · {d.documentType} · 案号：{d.caseNo}
                    {d.reasoningInterval && ` · 固定区间 [${d.reasoningInterval.start16}, ${d.reasoningInterval.end16})`}
                  </li>
                ))}
              </ul>
            </div>
          )}

        </section>
      )}

      {tab === 'dictionary' && (
        <section className="panel" data-panel="label-dictionary">
          <div className="badge-row">
            <span className="badge badge-ok">
              唯一标签字典 {LABEL_DICTIONARY.contractVersion}（共 {LABEL_DICTIONARY.labels.length}{' '}
              码）
            </span>
            <span className="badge badge-warn">禁用：GM-C（应为 SM-C） · 废弃：Non（应为 Non-O）</span>
          </div>

          <h3 className="sub-heading">非命题要素（6 类 · 不参与关系连边）</h3>
          <div className="input-dict-grid">
            {nonPropLabels.map((item) => (
              <article key={item.code} className="input-dict-card" data-label-code={item.code}>
                <strong>
                  {item.code} · {item.nameZh}
                </strong>
                <p className="muted" style={{ margin: '6px 0 0', fontSize: 13 }}>
                  {item.definition}
                </p>
              </article>
            ))}
          </div>

          <h3 className="sub-heading">命题要素（9 类 · 可作为关系端点）</h3>
          <div className="input-dict-grid">
            {propLabels.map((item) => (
              <article key={item.code} className="input-dict-card" data-label-code={item.code}>
                <strong>
                  {item.code} · {item.nameZh}
                </strong>
                <p className="muted" style={{ margin: '6px 0 0', fontSize: 13 }}>
                  {item.definition}
                </p>
              </article>
            ))}
          </div>
        </section>
      )}
    </div>
  )
}
