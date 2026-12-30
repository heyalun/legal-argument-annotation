import { ActionFeedback, useActionTarget } from '../ActionFeedback'
import { confirmAction } from '../confirm'
import { LocalTime } from '../ui'
import { useContext, useEffect, useState, type FormEvent } from 'react'
import { Link, useRouter } from '../../../router'
import { shortWorkId } from '../stages'
import { WorkContext } from '../workNavigation'
import { apiRequest, getActorId, getSessionToken } from '../../../api/client'
import { digest, withGuide, type BoundGuide } from '../../relation-render/exportRecovery'
import { useActorId } from '../../../api/useActor'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import {
  FORMAT_CONTENT_ITEMS,
  fetchExportFile,
  localExportName,
  localNameIssue,
  suggestedDocumentName,
  saveVerifiedExport,
  submitExportJob,
  triggerBrowserDownload,
  type ExportFormat,
} from '../exportActions'
import { ErrorNotice, JsonDetails, LoadingLine, PageHeader } from '../ui'

type WorkSummary = {
  workId: string
  taskId?: string
  docId?: string
  dRev?: string
  gRev?: string
  state: string
  stateName?: string
  activePRev?: string | null
  rRev?: string | null
  finalId?: string | null
}

type ExportFile = {
  part?: string
  filename?: string
  sizeBytes?: number
  sha256?: string
  workIds?: string[]
}

type ExportJob = {
  jobId: string
  status?: string
  workId?: string
  taskId?: string
  range?: string
  format?: string
  contentItem?: string
  gRev?: string
  pRev?: string
  rRev?: string
  finalId?: string
  exportedAt?: string
  guideIncluded?: boolean
  partial?: boolean
  message?: string
  skippedCount?: number
  skipped?: unknown[]
  volumeCount?: number
  files?: ExportFile[]
}

type SavePickerWindow = Window & {
  showSaveFilePicker?: (options: { suggestedName: string; startIn: 'downloads' }) => Promise<FileSystemFileHandle>
}

type DownloadState = {
  verifiedBytes?: number
  filename: string
  sha256?: string
  part: string
}

const contentLabels: Record<string,string> = {
  RELATION_DATA: '关系数据', PROPOSITION_DATA: '命题数据', MERGED_RESULT: '合并结果', DIAGRAM: '论证图示',
  SUMMARY_REPORT: '汇总报告',
}
const rangeLabels: Record<string,string> = {SINGLE_DOCUMENT:'单文书', WHOLE_TASK:'整任务（分卷）'}

const FORMATS: ExportFormat[] = ['JSON', 'CSV', 'SVG', 'PNG', 'PDF']

const outputChoices = [
  { key:'MERGED_RESULT', description:'命题、关系及两轮裁定记录' },
  { key:'DIAGRAM', description:'正式论证图和关系表达式' },
  { key:'PROPOSITION_DATA', description:'冻结的要素、类型与原文区间' },
  { key:'RELATION_DATA', description:'关系类型、方向与引用的命题' },
  { key:'SUMMARY_REPORT', description:'便于阅读和打印的汇总文档' },
]
const formatNotes: Record<ExportFormat,string> = {
  JSON:'结构化数据，可供程序读取。', CSV:'可用电子表格打开。', SVG:'矢量图，放大后仍清晰。',
  PNG:'位图，可直接插入文档。', PDF:'适合阅读与打印。',
}
function formatsFor(content: string) {
  return FORMATS.filter(format => FORMAT_CONTENT_ITEMS[format].includes(content))
}

function formatSize(size: number | undefined): string {
  if (typeof size !== 'number' || Number.isNaN(size)) {
    return '—'
  }
  if (size < 1024) {
    return `${size} B`
  }
  if (size < 1024 * 1024) {
    return `${(size / 1024).toFixed(1)} KB`
  }
  return `${(size / (1024 * 1024)).toFixed(2)} MB`
}

export function ExportSectionPage({ workId }: { workId: string }) {
  const actorId = useActorId()
  return <ExportSession key={JSON.stringify([actorId, workId])} actorId={actorId} workId={workId} />
}

function ExportSession({ actorId, workId }: { actorId: string; workId: string }) {
  const workView = useContext(WorkContext)
  const documentName = workView?.work?.assignment?.docCaseNo || workView?.work?.assignment?.docTitle
  const taskName = workView?.work?.assignment?.taskName
  const [range, setRange] = useState<'SINGLE_DOCUMENT' | 'WHOLE_TASK'>('SINGLE_DOCUMENT')
  const { location } = useRouter()
  const fromGraph = location.query.get('content') === 'diagram'
  const [format, setFormat] = useState<ExportFormat>(fromGraph ? 'SVG' : 'JSON')
  const [contentItem, setContentItem] = useState(fromGraph ? 'DIAGRAM' : 'MERGED_RESULT')
  const [createdId, setCreatedId] = useState('')
  const [workState, setWorkState] = useState<ActorScopedLoad<WorkSummary | null>>({
    actorId: null,
    data: null,
    loading: false,
    error: null,
  })
  const [reloadToken, setReloadToken] = useState(0)
  const [submitting, setSubmitting] = useState(false)
  const [formError, setFormError] = useState<unknown>(null)
  const [job, setJob] = useState<ExportJob | null>(null)
  const [localName, setLocalName] = useState<{ jobId: string; value: string } | null>(null)
  const [downloadingPart, setDownloadingPart] = useState<string | null>(null)
  const actionTarget = useActionTarget()
  const [downloadError, setDownloadError] = useState<unknown>(null)
  const [lastDownload, setLastDownload] = useState<DownloadState | null>(null)

  useEffect(() => {
    let active = true
    const requestActor = actorId
    setWorkState((prev) =>
      prev.actorId === requestActor && prev.data?.workId === workId
        ? { ...prev, loading: true, error: null }
        : { actorId: requestActor, data: null, loading: true, error: null },
    )
    apiRequest<WorkSummary>(`annotation/works/${encodeURIComponent(workId)}`)
      .then((data) => {
        if (active) {
          setWorkState({ actorId: requestActor, data, loading: false, error: null })
        }
      })
      .catch((err: unknown) => {
        if (active) {
          setWorkState({ actorId: requestActor, data: null, loading: false, error: err })
        }
      })
    return () => {
      active = false
    }
  }, [workId, actorId, reloadToken])

  useEffect(() => {
    setSubmitting(false)
    setFormError(null)
    setJob(null)
    setDownloadingPart(null)
    setDownloadError(null)
    setLastDownload(null)
  }, [actorId, workId])

  const workViewData = actorScopedView(actorId, workState, null)
  const work = workViewData.data
  const [receipts, setReceipts] = useState<ExportJob[]>([])
  const [historyError, setHistoryError] = useState(false)
  useEffect(() => {
    if (!actorId) return
    let active = true
    const token = getSessionToken()
    const current = () => active && actorId === getActorId() && token === getSessionToken()
    setReceipts([])
    setCreatedId('')
    setJob(null)
    setLastDownload(null)
    setHistoryError(false)
    apiRequest<{ jobs: ExportJob[] }>('annotation/works/' + encodeURIComponent(workId) + '/exports')
      .then(data => {
        if (!current()) return
        if (!Array.isArray(data.jobs)) throw new Error('服务未返回作业清单')
        const jobs = data.jobs
        setReceipts(previous => [...previous.filter(r => !jobs.some(j => j.jobId === r.jobId)), ...jobs])
        setJob(previous => {
          if (previous) return previous
          return jobs.reduce<ExportJob | null>((latest, item) => {
            if (!latest) return item
            const latestTime = Date.parse(latest.exportedAt ?? '') || 0
            const itemTime = Date.parse(item.exportedAt ?? '') || 0
            return itemTime >= latestTime ? item : latest
          }, null)
        })
      })
      .catch(() => {
        if (!current()) return
        setHistoryError(true)
      })
    return () => { active = false }
  }, [actorId, workId, reloadToken])

  const ready = !!(work && work.workId === workId && work.state === 'FINALIZED' && work.gRev &&
    work.activePRev && work.rRev && work.finalId && !workViewData.loading && !workViewData.error)
  function clearResult() {
    setFormError(null)
    setCreatedId('')
  }
  function chooseContent(key: string) {
    setContentItem(key)
    const supported = formatsFor(key)
    setFormat(key === 'DIAGRAM' ? 'SVG' : supported.includes(format) ? format : supported[0])
    clearResult()
  }
  const onSubmit = async (event: FormEvent) => {
    event.preventDefault()
    if (!work || !ready || submitting || downloadingPart !== null || !formatsFor(contentItem).includes(format)) return
    const requestActor = actorId
    const body = {
      range, format, contentItem,
      versions: {gRev:work.gRev, pRev:work.activePRev, rRev:work.rRev, finalId:work.finalId},
    }
    const token = getSessionToken()
    const accepted = await confirmAction(
      '将导出' + (range === 'WHOLE_TASK' ? '任务内已定稿文书' : '当前定稿文书') +
      '的' + contentLabels[contentItem] + '（' + format + '）。本次导出会记入审计日志，文件可从导出记录重新下载。', {
        title: '确认导出范围', confirmLabel: '确认导出', cancelLabel: '返回修改',
      })
    if (!accepted || requestActor !== getActorId() || token !== getSessionToken()) return
    setSubmitting(true)
    setCreatedId('')
    setFormError(null)
    setDownloadError(null)
    setLastDownload(null)
    try {
      const outcome = await submitExportJob({ workId, body, requestActor })
      if (token !== getSessionToken() || outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setFormError(outcome.error)
        return
      }
      const receipt = outcome.data as ExportJob
      setReceipts(previous => [receipt, ...previous.filter(item => item.jobId !== receipt.jobId)])
      setJob(receipt)
      setCreatedId(receipt.jobId)
    } finally {
      if (requestActor === getActorId()) {
        setSubmitting(false)
      }
    }
  }

  const picker = typeof window !== 'undefined' ? (window as SavePickerWindow).showSaveFilePicker : undefined
  const files = job?.files ?? []
  const suggested = job?.range === 'SINGLE_DOCUMENT' && files.length === 1 && files[0].filename
    ? suggestedDocumentName(files[0].filename, documentName) : ''
  const extension = suggested.match(/\.[a-z0-9]+$/i)?.[0] ?? ''
  const originalStem = suggested.slice(0, suggested.length - extension.length)
  const stem = localName && job?.jobId === localName.jobId ? localName.value : originalStem
  const nameError = extension ? localNameIssue(stem, extension) : ''
  const downloadFile = async (file: ExportFile, saveAs = false, includeGuide = false) => {
    if (!job || nameError || !file.part || downloadingPart !== null) {
      return
    }
    const requestActor = actorId
    const token = getSessionToken()
    const current = () => requestActor === getActorId() && token === getSessionToken()
    const saveName = (name: string) => {
      const local = extension ? stem + extension : localExportName(name, job)
      return includeGuide ? local.replace(/\.zip$/i, '_with_guide.zip') : local
    }
    setDownloadingPart(file.part)
    setDownloadError(null)
    setLastDownload(null)
    try {
      // 文件选择器需要用户手势，选定路径后再向服务端复验下载权限。
      let handle: FileSystemFileHandle | undefined
      if (saveAs && picker && file.filename) {
        try {
          handle = await picker.call(window, { suggestedName: saveName(file.filename), startIn: 'downloads' })
        } catch (error) {
          if (error instanceof DOMException && error.name === 'AbortError') return
          throw new Error('无法打开保存窗口，请使用浏览器下载。')
        }
      }
      if (!current()) return
      const outcome = await fetchExportFile({
        jobId: job.jobId,
        part: file.part,
        requestActor,
        fallbackFilename: file.filename,
      })
      if (token !== getSessionToken() || outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setDownloadError(outcome.error)
        return
      }
      if (!current()) return
      if (file.sha256 && outcome.sha256 && file.sha256.toLowerCase() !== outcome.sha256.toLowerCase()) {
        throw new Error('分卷与原回执不匹配，已停止下载。请核对作业编号。')
      }
      let sha256 = file.sha256 ?? outcome.sha256
      let blob = outcome.blob
      if (includeGuide) {
        if (!job.gRev || !sha256 || job.range !== 'WHOLE_TASK') throw new Error('缺少指南版本或分卷校验值。')
        const guide = await apiRequest<BoundGuide>('annotation/guides/' + encodeURIComponent(job.gRev))
        if (!current()) return
        blob = await withGuide(blob, sha256, guide, job.gRev)
        sha256 = await digest(blob)
      } else if (!handle && sha256 && await digest(blob) !== sha256.toLowerCase()) {
        throw new Error('分卷校验失败，已停止下载。')
      }
      if (!current()) return
      if (handle) {
        const saved = await saveVerifiedExport(handle, blob, requestActor, sha256)
        if (!saved || !current()) return
        setLastDownload({ ...saved, verifiedBytes: saved.size, part: file.part })
      } else {
        const filename = saveName(file.filename ?? outcome.filename)
        triggerBrowserDownload(blob, filename)
        setLastDownload({ filename, part: file.part })
      }
    } catch (error) {
      if (requestActor === getActorId()) setDownloadError(error)
    } finally {
      if (requestActor === getActorId()) {
        setDownloadingPart(null)
      }
    }
  }

  const base = `/platform/works/${encodeURIComponent(workId)}`

  return (
    <div className="page output-page">
      <PageHeader
        title="导出成果"
        subtitle={
          <>
            <Link to={base} className="text-link" data-back>
              返回工作项概览
            </Link>
            <span className="work-heading-meta">
              {taskName && taskName !== documentName && <span>任务 {taskName}</span>}
              <span title={workId}>{documentName || '工作项 ' + shortWorkId(workId)}</span>
            </span>
          </>
        }
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={workViewData.loading || submitting || downloadingPart !== null}
            onClick={() => setReloadToken((value) => value + 1)}
          >
            刷新
          </button>
        }
      />

      <ErrorNotice error={workViewData.error} />
      {workViewData.loading && <LoadingLine />}

      {work && <section className="panel export-main">
        <div className="section-head">
          <h2>导出设置</h2>
          <span className={work.state === 'FINALIZED' ? 'badge badge-ok' : 'badge badge-warn'}>
            {work.stateName || work.state}
          </span>
        </div>
        <form className="export-form" onSubmit={event => void onSubmit(event)}>
          <div className="export-choices">
            <fieldset className="export-line" disabled={submitting}>
              <legend>导出范围</legend>
              {(['SINGLE_DOCUMENT','WHOLE_TASK'] as const).map(option =>
                <label key={option}>
                  <input type="radio" name="export-range" checked={range === option} value={option}
                    onChange={() => { setRange(option); clearResult() }} />
                  <span>{option === 'SINGLE_DOCUMENT' ? '当前文书' : '整个任务'}</span>
                </label>)}
            </fieldset>
            <fieldset className="export-content" disabled={submitting}>
              <legend>选择成果</legend>
              {outputChoices.map(choice =>
                <label key={choice.key} data-active={choice.key === contentItem}>
                  <input name="export-content" type="radio" value={choice.key} checked={contentItem === choice.key}
                    onChange={() => chooseContent(choice.key)} />
                  <span><b>{contentLabels[choice.key]}</b><small>{choice.description}</small></span>
                </label>)}
            </fieldset>
            <fieldset className="export-line" disabled={submitting}>
              <legend>文件格式</legend>
              {formatsFor(contentItem).map(item => <label key={item}>
                <input type="radio" name="export-format" checked={format === item} value={item}
                  onChange={() => {setFormat(item); clearResult()}} />
                <span>{item}</span>
              </label>)}
              <p>{formatNotes[format]}</p>
            </fieldset>
          </div>
          <aside className="export-check">
            <h3>导出前核对</h3>
            <div className="output-target">
              <strong>{contentLabels[contentItem]} · {format}</strong>
              <p>{range === 'WHOLE_TASK'
                ? '任务「' + (taskName || work.taskId) + '」的已定稿文书，按卷打包为 ZIP。未定稿的工作项会列入跳过清单。'
                : documentName || work.docId}</p>
            </div>
            <dl>
              <div><dt>指南版本</dt><dd>{work.gRev || '—'}</dd></div>
              <div><dt>命题版本</dt><dd>{work.activePRev || '—'}</dd></div>
              <div><dt>关系版本</dt><dd>{work.rRev || '—'}</dd></div>
              <div><dt>定稿编号</dt><dd>{work.finalId || '—'}</dd></div>
            </dl>
            <p className="hint">{range === 'WHOLE_TASK' ? '以上为当前文书的版本，各文书使用自己的定稿版本。' : '使用当前定稿版本。'}本次导出将记入审计日志。</p>
            {!ready && !workViewData.loading && <p role="alert" className="notice action-required">
              {work.state !== 'FINALIZED' ? '关系定稿后才能导出。' : '定稿版本信息不完整，请刷新后再试。'}</p>}
            <div className="form-actions">
              <button type="submit" className="btn btn-primary" disabled={!ready || submitting || downloadingPart !== null}>
                {submitting ? '生成中…' : '生成 ' + format + (range === 'WHOLE_TASK' ? ' 导出包' : ' 文件')}
              </button>
              <Link to={base + '/graph'} className="text-link">查看正式图示 →</Link>
            </div>
            <ErrorNotice inline error={formError} />
            {createdId && job?.jobId === createdId && <div className="notice notice-ok" role="status">
              {job.status === 'COMPLETED' && files.length ? (job.partial ? '部分文件已生成' : '文件已生成') + '，请在下方下载。' : '已收到导出回执，请核对下方状态。'}
            </div>}
          </aside>
        </form>
      </section>}

      {historyError && <p className="notice action-required" role="status">历史导出记录读取失败，请刷新后再试。</p>}
      {!!receipts.length && <section className="panel output-history">
        <div className="section-head">
          <h2>导出记录与下载</h2>
          <label className="output-record">共 {receipts.length} 条
            <select aria-label="选择导出记录" value={receipts.some(r => r.jobId === job?.jobId) ? job?.jobId : ''}
              disabled={submitting || downloadingPart !== null}
              onChange={event => {
                setLastDownload(null)
                setDownloadError(null)
                setFormError(null)
                setCreatedId('')
                setJob(receipts.find(r => r.jobId === event.target.value) ?? null)
              }}>
              <option value="">选择记录查看可下载文件</option>
              {receipts.map(r => <option key={r.jobId} value={r.jobId} title={r.jobId}>
                {r.exportedAt ? new Date(r.exportedAt).toLocaleString() : r.jobId} · {r.range === 'WHOLE_TASK' ? '整任务' : '单文书'} · {r.format} · {contentLabels[r.contentItem ?? ''] ?? r.contentItem}
              </option>)}
            </select>
          </label>
        </div>
        {job && <div className="export-receipt">
          <div className="badge-row">
            <span className="badge badge-ok">{job.status === 'COMPLETED' ? '已完成' : job.status || '状态未知'}</span>
            <span className="muted">编号 {job.jobId}</span>
            {job.partial && <span className="badge badge-warn">部分完成</span>}
            <span className="badge badge-muted">{job.volumeCount ?? files.length} 卷</span>
            {(job.skippedCount ?? 0) > 0 && (
              <span className="badge badge-warn">已跳过 {job.skippedCount} 项</span>
            )}
          </div>
          {job.message && <div className="notice notice-warn">{job.message}</div>}
          {!!job.skipped?.length && <details open><summary>查看跳过的工作项（{job.skipped.length}）</summary>
            <ul>{job.skipped.map(id => <li key={String(id)}>{String(id)}</li>)}</ul></details>}
          <dl className="meta-grid">
            <div>
              <dt>范围 / 格式 / 内容项</dt>
              <dd>
                {rangeLabels[job.range ?? ''] || job.range || '—'} · {job.format || '—'} · {contentLabels[job.contentItem ?? ''] || job.contentItem || '—'}
              </dd>
            </div>
            <div>
              <dt>定稿编号</dt>
              <dd>{job.finalId || '—'}</dd>
            </div>
            <div>
              <dt>导出时间</dt>
              <dd><LocalTime value={job.exportedAt}/></dd>
            </div>
          </dl>

          <h3 className="sub-heading">{job.range === 'WHOLE_TASK' ? '分卷文件' : '下载文件'}</h3>
          {job.range === 'WHOLE_TASK' && <p className="hint">{job.guideIncluded
            ? '每卷已附绑定指南快照 guide.json，可通过 manifest.json 核对版本及校验值。'
            : '原卷未附指南。可尝试另存同版本解析章节副本，原卷保持不变。'}</p>}
          {!!downloadError && <ErrorNotice target={actionTarget} error={downloadError} />}
          {lastDownload && (
        <ActionFeedback target={actionTarget} error={lastDownload}>
            <div className={lastDownload.verifiedBytes !== undefined ? 'notice notice-ok' : 'notice notice-info'} role="status" style={{ overflowWrap: 'anywhere' }}>
              <strong>{lastDownload.verifiedBytes !== undefined ? '文件已保存并校验通过' : '已交给浏览器下载，尚未确认保存'}</strong>
              <p>{lastDownload.filename} · 分卷 {lastDownload.part}</p>
              {lastDownload.verifiedBytes !== undefined ? (
                <p>请在所选文件夹中查看 · {lastDownload.verifiedBytes} 字节 · SHA-256 {lastDownload.sha256}</p>
              ) : (
                <p>按 Ctrl + J 查看下载记录。若找不到文件，请在支持选择保存位置的浏览器中使用“保存并校验”。</p>
              )}
            </div>
        </ActionFeedback>
          )}
          {files.length > 0 && picker && (
            <p className="hint">选择“保存并校验”可指定文件夹，保存后会重新读取文件并核对内容。</p>
          )}
          {downloadingPart !== null && <p role="status">正在处理分卷 {downloadingPart}…</p>}
          {files.length === 0 ? (
            <p className="muted empty-line">该作业没有可下载文件</p>
          ) : (
            <div className="table-wrap">
              <table className="data-table">
                <thead>
                  <tr>
                    <th>分卷</th>
                    <th>{extension ? '本地文件名（可修改）' : '建议保存名称'}</th>
                    <th>大小</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  {files.map((file, index) => (
                    <tr key={`${file.part}-${index}`}>
                      <td>{file.part ?? index + 1}</td>
                      <td>
                        {extension ? <>
                          <div className="output-filename">
                            <input aria-label="本地文件名" aria-invalid={!!nameError}
                              aria-describedby={nameError ? 'output-name-error' : undefined}
                              disabled={downloadingPart !== null || submitting}
                              value={stem} onChange={event => {
                                const raw = event.target.value
                                setLocalName({jobId:job.jobId, value:raw.toLowerCase().endsWith(extension.toLowerCase())
                                  ? raw.slice(0, -extension.length) : raw})
                                setDownloadError(null)
                                setLastDownload(null)
                              }}/>
                            <span>{extension}</span>
                            {stem !== originalStem && <button type="button" className="text-link"
                              disabled={downloadingPart !== null || submitting} onClick={() => {
                                setLocalName(null)
                                setLastDownload(null)
                                setDownloadError(null)
                              }}>恢复</button>}
                          </div>
                          {nameError && <div id="output-name-error" className="notice notice-error" role="alert">{nameError}</div>}
                        </> : file.filename ? localExportName(file.filename, job) : '—'}
                        {file.sha256 && <details><summary>校验值</summary><code>{file.sha256}</code></details>}
                      </td>
                      <td>{formatSize(file.sizeBytes)}</td>
                      <td>
                        <div className="btn-row">
                          {picker && file.filename && (
                            <button
                              type="button"
                              className="btn btn-primary"
                              disabled={downloadingPart !== null || !file.part || submitting || !!nameError}
                              onClickCapture={actionTarget.capture} onClick={() => void downloadFile(file, true)}
                            >保存并校验</button>
                          )}
                          <button
                            type="button"
                            className="btn btn-secondary"
                            disabled={downloadingPart !== null || !file.part || submitting || !!nameError}
                            onClickCapture={actionTarget.capture} onClick={() => void downloadFile(file)}
                          >浏览器下载</button>
                          {job.range === 'WHOLE_TASK' && !job.guideIncluded && <button type="button" className="btn btn-secondary"
                            disabled={downloadingPart !== null || !file.part || submitting || !!nameError}
                            onClickCapture={actionTarget.capture} onClick={() => void downloadFile(file, !!picker, true)}>另存含指南副本</button>}
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <JsonDetails value={job} label="查看导出回执与技术详情" />
        </div>}
      </section>}
    </div>
  )
}
