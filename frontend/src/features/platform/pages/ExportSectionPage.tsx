import { useEffect, useState, type FormEvent } from 'react'
import { apiRequest, getActorId } from '../../../api/client'
import { useActorId } from '../../../api/useActor'
import { Link } from '../../../router'
import { actorScopedView, type ActorScopedLoad } from '../actorScoped'
import {
  FORMAT_CONTENT_ITEMS,
  fetchExportFile,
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
  partial?: boolean
  message?: string
  skippedCount?: number
  skipped?: unknown[]
  volumeCount?: number
  files?: ExportFile[]
}

type DownloadState = {
  filename: string
  sha256?: string
  part: string
}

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

  const workView = actorScopedView(actorId, workState, null)
  const work = workView.data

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
    setSubmitting(true)
    setFormError(null)
    setJob(null)
    setDownloadError(null)
    setLastDownload(null)
    try {
      const outcome = await submitExportJob({ workId, body, requestActor })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setFormError(outcome.error)
        return
      }
      setJob(outcome.data as ExportJob)
    } finally {
      if (requestActor === getActorId()) {
        setSubmitting(false)
      }
    }
  }

  const downloadFile = async (file: ExportFile) => {
    if (!job || !file.part) {
      return
    }
    const requestActor = actorId
    setDownloadingPart(file.part)
    setDownloadError(null)
    setLastDownload(null)
    try {
      const outcome = await fetchExportFile({
        jobId: job.jobId,
        part: file.part,
        requestActor,
        fallbackFilename: file.filename,
      })
      if (outcome.kind === 'stale') {
        return
      }
      if (outcome.kind === 'error') {
        setDownloadError(outcome.error)
        return
      }
      triggerBrowserDownload(outcome.blob, outcome.filename)
      setLastDownload({
        filename: outcome.filename,
        sha256: outcome.sha256 ?? file.sha256,
        part: file.part,
      })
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
        title={`导出 · ${workId}`}
        subtitle={
          <>
            <Link to={base} className="text-link">
              ← 返回工作项概览
            </Link>
            {work?.taskId ? ` · 任务 ${work.taskId}` : ''}
          </>
        }
        actions={
          <button
            type="button"
            className="btn btn-ghost"
            disabled={workView.loading}
            onClick={() => setReloadToken((value) => value + 1)}
          >
            刷新
          </button>
        }
      />

      <ErrorNotice error={workView.error} />
      {workView.loading && <LoadingLine />}

      {work && (
        <section className="panel">
          <div className="badge-row">
            <span className="badge badge-ok">
              {work.state}
              {work.stateName ? ` · ${work.stateName}` : ''}
            </span>
            <span className="badge badge-muted">task {work.taskId || '—'}</span>
          </div>
          <p className="hint">
            导出前必须已定稿（未定稿返回 409 STAGE_CLOSED）；每次发起都带 Idempotency-Key 并写审计。
            当前指针：gRev={work.gRev || '—'} · pRev={work.activePRev ?? '—'} · rRev={work.rRev ?? '—'} ·
            finalId={work.finalId ?? '—'}
          </p>
        </section>
      )}

      <section className="panel">
        <div className="section-head">
          <h2>发起导出作业</h2>
          <span className="muted">{submitting ? '提交中…' : 'POST /annotation/exports'}</span>
        </div>
        <form className="workflow-stack" onSubmit={(event) => void onSubmit(event)}>
          <div className="form-grid">
            <label className="field">
              <span>范围 range</span>
              <select
                value={range}
                onChange={(event) =>
                  setRange(event.target.value as 'SINGLE_DOCUMENT' | 'WHOLE_TASK')
                }
                disabled={submitting}
              >
                <option value="SINGLE_DOCUMENT">SINGLE_DOCUMENT · 单文书</option>
                <option value="WHOLE_TASK">WHOLE_TASK · 整任务（分卷）</option>
              </select>
            </label>
            <label className="field">
              <span>格式 format</span>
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
              <span>内容项 contentItem</span>
              <select
                value={contentItem}
                onChange={(event) => setContentItem(event.target.value)}
                disabled={submitting}
              >
                {FORMAT_CONTENT_ITEMS[format].map((item) => (
                  <option key={item} value={item}>
                    {item}
                  </option>
                ))}
              </select>
            </label>
          </div>

          <fieldset className="fieldset">
            <legend>版本标识 versions（可选，四字段全填或全空）</legend>
            <div className="form-grid">
              <label className="field">
                <span>gRev</span>
                <input
                  value={versions.gRev}
                  onChange={(event) => setVersions({ ...versions, gRev: event.target.value })}
                  placeholder="留空取当前定稿"
                  disabled={submitting}
                />
              </label>
              <label className="field">
                <span>pRev</span>
                <input
                  value={versions.pRev}
                  onChange={(event) => setVersions({ ...versions, pRev: event.target.value })}
                  placeholder="如 P-01"
                  disabled={submitting}
                />
              </label>
              <label className="field">
                <span>rRev</span>
                <input
                  value={versions.rRev}
                  onChange={(event) => setVersions({ ...versions, rRev: event.target.value })}
                  placeholder="如 R-01"
                  disabled={submitting}
                />
              </label>
              <label className="field">
                <span>finalId</span>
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
              留空则由服务端取当前工作项定稿版本；提供时必须与当前定稿一致，否则 409/422。
            </p>
          </fieldset>

          {formError ? <ErrorNotice error={formError} /> : null}
          <div className="form-actions">
            <button type="submit" className="btn btn-primary" disabled={submitting}>
              {submitting ? '导出中…' : '发起导出'}
            </button>
          </div>
        </form>
      </section>

      {job && (
        <section className="panel">
          <div className="section-head">
            <h2>导出结果</h2>
            <span className="muted">job {job.jobId}</span>
          </div>
          <div className="badge-row">
            <span className="badge badge-ok">{job.status || 'UNKNOWN'}</span>
            {job.partial && <span className="badge badge-warn">partial</span>}
            <span className="badge badge-muted">{job.volumeCount ?? files.length} 卷</span>
            {(job.skippedCount ?? 0) > 0 && (
              <span className="badge badge-warn">skipped {job.skippedCount}</span>
            )}
          </div>
          {job.message && <div className="notice notice-warn">{job.message}</div>}
          <dl className="meta-grid">
            <div>
              <dt>范围 / 格式 / 内容项</dt>
              <dd>
                {job.range || '—'} · {job.format || '—'} · {job.contentItem || '—'}
              </dd>
            </div>
            <div>
              <dt>版本标识</dt>
              <dd>
                gRev={job.gRev || '—'} · pRev={job.pRev || '—'} · rRev={job.rRev || '—'} · finalId=
                {job.finalId || '—'}
              </dd>
            </div>
            <div>
              <dt>导出时间</dt>
              <dd>{job.exportedAt || '—'}</dd>
            </div>
          </dl>

          <h3 className="sub-heading">分卷文件</h3>
          {downloadError ? (
            <>
              <p className="hint">下载失败：</p>
              <ErrorNotice error={downloadError} />
            </>
          ) : null}
          {lastDownload && (
            <div className="notice">
              <strong>已开始下载</strong>
              <p>
                {lastDownload.filename} · part {lastDownload.part}
                {lastDownload.sha256 ? ` · SHA-256 ${lastDownload.sha256}` : ''}
              </p>
            </div>
          )}
          {files.length === 0 ? (
            <p className="muted empty-line">该作业没有可下载文件</p>
          ) : (
            <div className="table-wrap">
              <table className="data-table">
                <thead>
                  <tr>
                    <th>分卷</th>
                    <th>文件名</th>
                    <th>大小</th>
                    <th>SHA-256</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  {files.map((file, index) => (
                    <tr key={`${file.part}-${index}`}>
                      <td>{file.part ?? index + 1}</td>
                      <td>{file.filename || '—'}</td>
                      <td>{formatSize(file.sizeBytes)}</td>
                      <td>
                        <code>{file.sha256 || '—'}</code>
                      </td>
                      <td>
                        <button
                          type="button"
                          className="btn btn-secondary"
                          disabled={downloadingPart !== null || !file.part}
                          onClick={() => void downloadFile(file)}
                        >
                          {downloadingPart === file.part ? '下载中…' : '下载分卷'}
                        </button>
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
