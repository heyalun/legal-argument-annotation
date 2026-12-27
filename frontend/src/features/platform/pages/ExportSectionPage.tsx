import { LocalTime } from '../ui'
import { useContext, useEffect, useState, type FormEvent } from 'react'
import { Link } from '../../../router'
import { shortWorkId, workLabel } from '../stages'
import { WorkContext } from '../workNavigation'
import { apiRequest, getActorId, getSessionToken } from '../../../api/client'
import { digest, withGuide, type BoundGuide } from '../../relation-render/exportRecovery'
import { useActorId } from '../../../api/useActor'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import {
  FORMAT_CONTENT_ITEMS,
  fetchExportFile,
  localExportName,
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
  const readableName = workLabel(workView?.work?.assignment)
  const taskName = workView?.work?.assignment?.taskName
  const [range, setRange] = useState<'SINGLE_DOCUMENT' | 'WHOLE_TASK'>('SINGLE_DOCUMENT')
  const [format, setFormat] = useState<ExportFormat>('JSON')
  const [contentItem, setContentItem] = useState(FORMAT_CONTENT_ITEMS.JSON[0])
  const [versions, setVersions] = useState({
    gRev: '',
    pRev: '',
    rRev: '',
    finalId: '',
  })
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
  const [downloadingPart, setDownloadingPart] = useState<string | null>(null)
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
          if (previous && jobs.some(j => j.jobId === previous.jobId)) return previous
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

  const handleFormatChange = (nextFormat: ExportFormat) => {
    setFormat(nextFormat)
    setContentItem(FORMAT_CONTENT_ITEMS[nextFormat][0])
  }

  const onSubmit = async (event: FormEvent) => {
    event.preventDefault()
    const requestActor = actorId
    const versionEntries = Object.entries(versions).filter(([, value]) => value.trim())
    if (versionEntries.length > 0 && versionEntries.length < 4) {
      setFormError(new Error('版本标识四字段必须同时填写或全部留空；留空时取当前工作项定稿版本'))
      return
    }
    const body: Record<string, unknown> = {
      range,
      format,
      contentItem,
    }
    if (versionEntries.length === 4) {
      body.versions = {
        gRev: versions.gRev.trim(),
        pRev: versions.pRev.trim(),
        rRev: versions.rRev.trim(),
        finalId: versions.finalId.trim(),
      }
    }
    const token = getSessionToken()
    setSubmitting(true)
    setJob(null)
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
    } finally {
      if (requestActor === getActorId()) {
        setSubmitting(false)
      }
    }
  }

  const picker = typeof window !== 'undefined' ? (window as SavePickerWindow).showSaveFilePicker : undefined
  const downloadFile = async (file: ExportFile, saveAs = false, includeGuide = false) => {
    if (!job || !file.part || downloadingPart !== null) {
      return
    }
    const requestActor = actorId
    const token = getSessionToken()
    const current = () => requestActor === getActorId() && token === getSessionToken()
    const saveName = (name: string) => {
      const local = localExportName(name, job)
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
  const files = job?.files ?? []

  return (
    <div className="page">
      <PageHeader
        title="导出"
        subtitle={
          <>
            <Link to={base} className="text-link">
              ← 返回工作项概览
            </Link>
            <span className="work-heading-meta">
              {readableName && <span>{readableName}</span>}
              <span title={workId}>工作项 {shortWorkId(workId)}</span>
            </span>
          </>
        }
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={workViewData.loading}
            onClick={() => setReloadToken((value) => value + 1)}
          >
            刷新
          </button>
        }
      />

      <ErrorNotice error={workViewData.error} />
      {workViewData.loading && <LoadingLine />}

      {work && (
        <section className="panel">
          <div className="badge-row">
            <span className="badge badge-ok">
              {work.stateName || work.state}
            </span>
            <span className="badge badge-muted">任务 {taskName || work.taskId || '—'}</span>
          </div>
          <p className="hint">
            仅可导出已定稿的工作项，每次导出都会记录在审计日志中。
          </p>
          <details className="json-details"><summary>定稿版本详情</summary>
            指南版本 {work.gRev || '—'} · 命题版本 {work.activePRev ?? '—'} · 关系版本 {work.rRev ?? '—'} ·
            定稿编号 {work.finalId ?? '—'}
          </details>
        </section>
      )}

      <section className="panel">
        <div className="section-head">
          <h2>发起导出作业</h2>
          <span className="muted">{submitting ? '提交中…' : '默认使用当前定稿'}</span>
        </div>
        <form className="workflow-stack" onSubmit={(event) => void onSubmit(event)}>
          <div className="form-grid">
            <label className="field">
              <span>范围</span>
              <select
                value={range}
                onChange={(event) =>
                  setRange(event.target.value as 'SINGLE_DOCUMENT' | 'WHOLE_TASK')
                }
                disabled={submitting}
              >
                <option value="SINGLE_DOCUMENT">单文书</option>
                <option value="WHOLE_TASK">整任务（分卷）</option>
              </select>
            </label>
            <label className="field">
              <span>格式</span>
              <select
                value={format}
                onChange={(event) => handleFormatChange(event.target.value as ExportFormat)}
                disabled={submitting}
              >
                {FORMATS.map((item) => (
                  <option key={item} value={item}>
                    {item}
                  </option>
                ))}
              </select>
            </label>
            <label className="field">
              <span>内容项</span>
              <select
                value={contentItem}
                onChange={(event) => setContentItem(event.target.value)}
                disabled={submitting}
              >
                {FORMAT_CONTENT_ITEMS[format].map((item) => (
                  <option key={item} value={item}>
                    {contentLabels[item] ?? item}
                  </option>
                ))}
              </select>
            </label>
          </div>

          <details className="json-details">
            <summary>指定版本（可选，四项需同时填写）</summary>
            <div className="form-grid">
              <label className="field">
                <span>指南版本</span>
                <input
                  value={versions.gRev}
                  onChange={(event) => setVersions({ ...versions, gRev: event.target.value })}
                  placeholder="留空取当前定稿"
                  disabled={submitting}
                />
              </label>
              <label className="field">
                <span>命题版本</span>
                <input
                  value={versions.pRev}
                  onChange={(event) => setVersions({ ...versions, pRev: event.target.value })}
                  placeholder="如 P-01"
                  disabled={submitting}
                />
              </label>
              <label className="field">
                <span>关系版本</span>
                <input
                  value={versions.rRev}
                  onChange={(event) => setVersions({ ...versions, rRev: event.target.value })}
                  placeholder="如 R-01"
                  disabled={submitting}
                />
              </label>
              <label className="field">
                <span>定稿编号</span>
                <input
                  value={versions.finalId}
                  onChange={(event) =>
                    setVersions({ ...versions, finalId: event.target.value })
                  }
                  placeholder="定稿 ID"
                  disabled={submitting}
                />
              </label>
            </div>
            <p className="hint">
              留空将使用当前定稿版本。手动填写的版本必须与当前定稿一致。
            </p>
          </details>

          {formError ? <ErrorNotice error={formError} /> : null}
          <div className="form-actions">
            <button type="submit" className="btn btn-primary" disabled={submitting || downloadingPart !== null}>
              {submitting ? '导出中…' : '发起导出'}
            </button>
          </div>
        </form>
      </section>

      <section className="panel">
        <h2>我的导出记录</h2>
        {historyError ? <p role="status">无法读取导出记录，请确认当前权限后刷新。</p> :
          <label className="field">当前工作项 · 下载时重新验证权限
            <select value={receipts.some(r => r.jobId === job?.jobId) ? job?.jobId : ''}
              disabled={submitting || downloadingPart !== null || !receipts.length}
              onChange={event => {
                setLastDownload(null)
                setDownloadError(null)
                setFormError(null)
                setJob(receipts.find(r => r.jobId === event.target.value) ?? null)
              }}>
              <option value="">{receipts.length ? '选择历史作业查看分卷' : '暂无导出记录'}</option>
              {receipts.map(r => <option key={r.jobId} value={r.jobId}>
                {r.jobId} · {new Date(r.exportedAt!).toLocaleString()} · {r.range === 'WHOLE_TASK' ? '整任务' : '单文书'} · {r.format} · {contentLabels[r.contentItem ?? ''] ?? r.contentItem}
              </option>)}
            </select>
          </label>}
      </section>
      {job && (
        <section className="panel">
          <div className="section-head">
            <h2>导出结果</h2>
            <span className="muted">编号 {job.jobId}</span>
          </div>
          <div className="badge-row">
            <span className="badge badge-ok">{job.status === 'COMPLETED' ? '已完成' : job.status || '状态未知'}</span>
            {job.partial && <span className="badge badge-warn">部分完成</span>}
            <span className="badge badge-muted">{job.volumeCount ?? files.length} 卷</span>
            {(job.skippedCount ?? 0) > 0 && (
              <span className="badge badge-warn">已跳过 {job.skippedCount} 项</span>
            )}
          </div>
          {job.message && <div className="notice notice-warn">{job.message}</div>}
          {!!job.skipped?.length && <details><summary>查看跳过的工作项（{job.skipped.length}）</summary>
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

          <h3 className="sub-heading">分卷文件</h3>
          {job.range === 'WHOLE_TASK' && <p className="hint">{job.guideIncluded
            ? '每卷已附绑定指南快照 guide.json，可通过 manifest.json 核对版本及校验值。'
            : '原卷未附指南。可尝试另存同版本解析章节副本，原卷保持不变。'}</p>}
          {downloadError ? (
            <>
              <p className="hint">下载失败：</p>
              <ErrorNotice error={downloadError} />
            </>
          ) : null}
          {lastDownload && (
            <div className="notice" role="status" style={{ overflowWrap: 'anywhere' }}>
              <strong>{lastDownload.verifiedBytes !== undefined ? '文件已保存并校验通过' : '已交给浏览器下载，尚未确认保存'}</strong>
              <p>{lastDownload.filename} · 分卷 {lastDownload.part}</p>
              {lastDownload.verifiedBytes !== undefined ? (
                <p>请在所选文件夹中查看 · {lastDownload.verifiedBytes} 字节 · SHA-256 {lastDownload.sha256}</p>
              ) : (
                <p>按 Ctrl + J 查看下载记录。若找不到文件，请在支持选择保存位置的浏览器中使用“保存并校验”。</p>
              )}
            </div>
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
                    <th>建议保存名称</th>
                    <th>大小</th>
                    <th>SHA-256</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  {files.map((file, index) => (
                    <tr key={`${file.part}-${index}`}>
                      <td>{file.part ?? index + 1}</td>
                      <td>{file.filename ? localExportName(file.filename, job) : '—'}</td>
                      <td>{formatSize(file.sizeBytes)}</td>
                      <td>
                        <code>{file.sha256 || '—'}</code>
                      </td>
                      <td>
                        <div className="btn-row">
                          {picker && file.filename && (
                            <button
                              type="button"
                              className="btn btn-primary"
                              disabled={downloadingPart !== null || !file.part || submitting}
                              onClick={() => void downloadFile(file, true)}
                            >保存并校验</button>
                          )}
                          <button
                            type="button"
                            className="btn btn-secondary"
                            disabled={downloadingPart !== null || !file.part || submitting}
                            onClick={() => void downloadFile(file)}
                          >浏览器下载</button>
                          {job.range === 'WHOLE_TASK' && !job.guideIncluded && <button type="button" className="btn btn-secondary"
                            disabled={downloadingPart !== null || !file.part || submitting}
                            onClick={() => void downloadFile(file, !!picker, true)}>另存含指南副本</button>}
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <JsonDetails value={job} label="查看导出回执原始 JSON" />
        </section>
      )}
    </div>
  )
}
