import { useEffect, useRef, useState, type ChangeEvent, type FormEvent } from 'react'
import { ActionHint } from '../ActionHint'
import {
  ApiError,
  apiRequest,
  authHeaders,
  clearSession,
  getSessionToken,
  newIdempotencyKey,
} from '../../../api/client'
import { Link } from '../../../router'
import { useAccount } from '../access'
import { ErrorNotice, JsonDetails, LocalTime, PageHeader } from '../ui'
import { confirmAction } from '../confirm'

type BackupSummary = {
  format?: string
  formatVersion?: string
  contractVersion?: string
  side?: string
  createdAt?: string
  createdBy?: string
  stateSha256?: string
  counts?: Record<string, number>
  state?: unknown
}

type RestoreResponse = {
  restored?: boolean
  side?: string
  restoredAt?: string
  backup?: BackupSummary
  previousStateSha256?: string
  counts?: Record<string, number>
}

function summarize(value: unknown): BackupSummary | null {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return null
  return value as BackupSummary
}

function countRows(current?: Record<string, number>, incoming?: Record<string, number>) {
  const keys = [...new Set([...Object.keys(current ?? {}), ...Object.keys(incoming ?? {})])].sort()
  return keys.map((key) => {
    const before = current?.[key]
    const after = incoming?.[key]
    const changed = before !== after
    const delta = typeof before === 'number' && typeof after === 'number' ? after - before : null
    return { key, before, after, changed, delta }
  })
}

function downloadText(filename: string, text: string) {
  const blob = new Blob([text], { type: 'application/json;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  anchor.click()
  URL.revokeObjectURL(url)
}

function toApiError(status: number, text: string): ApiError {
  let payload: unknown = null
  if (text) {
    try {
      payload = JSON.parse(text)
    } catch {
      payload = text
    }
  }
  let code: string | undefined
  let message = `HTTP ${status}`
  let details: unknown
  if (payload && typeof payload === 'object' && 'error' in payload) {
    const rawError = (payload as { error?: unknown }).error
    if (rawError && typeof rawError === 'object') {
      const record = rawError as Record<string, unknown>
      if (typeof record.code === 'string') code = record.code
      if (typeof record.message === 'string') message = record.message
      details = record.details
    }
  } else if (typeof payload === 'string' && payload.trim()) {
    message = payload
  }
  return new ApiError(status, message, code, details)
}

/**
 * 备份响应原始文本必须原样保留：浏览器 JSON.parse/stringify 会把 0.0 规整为 0，
 * 导致服务端按规范化 state 计算的摘要不一致而拒绝恢复。
 */
async function rawBackupRequest(
  path: string,
  method: 'GET' | 'POST',
  body?: string,
): Promise<{ text: string; payload: unknown }> {
  const headers: Record<string, string> = { Accept: 'application/json', ...authHeaders() }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    headers['Idempotency-Key'] = newIdempotencyKey()
  }
  let response: Response
  try {
    response = await fetch(`/api/v1/${path.replace(/^\/+/, '')}`, { method, headers, body })
  } catch (error) {
    throw new ApiError(
      0,
      error instanceof Error ? `网络请求失败：${error.message}` : '网络请求失败',
    )
  }
  const text = await response.text()
  if (!response.ok) {
    const apiError = toApiError(response.status, text)
    if (response.status === 401 && apiError.code === 'UNAUTHENTICATED' && getSessionToken()) {
      clearSession()
      try {
        if (typeof window !== 'undefined' && window.location && window.location.hash !== '#/login') {
          window.location.hash = '#/login'
        }
      } catch {
        // 无浏览器环境（测试）时不跳转
      }
    }
    throw apiError
  }
  let payload: unknown = null
  if (text) {
    try {
      payload = JSON.parse(text)
    } catch {
      payload = text
    }
  }
  return { text, payload }
}

export function BackupPage() {
  const me = useAccount()
  const [currentSha, setCurrentSha] = useState<string | null>(null)
  const [currentSummary, setCurrentSummary] = useState<BackupSummary | null>(null)
  const [fileName, setFileName] = useState<string | null>(null)
  const [restoreBackup, setRestoreBackup] = useState<unknown>(null)
  const [restoreRawText, setRestoreRawText] = useState<string | null>(null)
  const [restoreSummary, setRestoreSummary] = useState<BackupSummary | null>(null)
  const [confirmed, setConfirmed] = useState(false)
  const [result, setResult] = useState<RestoreResponse | null>(null)
  const [currentError, setCurrentError] = useState<unknown>(null)
  const [restoreError, setRestoreError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)
  const fileInputRef = useRef<HTMLInputElement>(null)
  const resultRef = useRef<HTMLElement>(null)

  useEffect(() => {
    if (!result) return
    resultRef.current?.scrollIntoView({ block: 'nearest' })
  }, [result])

  const fetchCurrent = async (): Promise<BackupSummary> => {
    const envelope = await apiRequest<BackupSummary>('annotation/system/backup')
    setCurrentSummary(envelope)
    setCurrentSha(envelope.stateSha256 ?? null)
    return envelope
  }

  const handleRefresh = async () => {
    setCurrentError(null)
    setBusy(true)
    try {
      await fetchCurrent()
    } catch (err) {
      setCurrentError(err)
    } finally {
      setBusy(false)
    }
  }

  const handleDownload = async () => {
    setCurrentError(null)
    setBusy(true)
    try {
      const { text, payload } = await rawBackupRequest('annotation/system/backup', 'GET')
      const envelope = summarize(payload)
      if (!envelope) {
        throw new Error('备份响应格式无法识别')
      }
      setCurrentSummary(envelope)
      setCurrentSha(envelope.stateSha256 ?? null)
      const stamp = (envelope.stateSha256 ?? 'current').slice(0, 12)
      downloadText(`system-backup-${stamp}.json`, text)
    } catch (err) {
      setCurrentError(err)
    } finally {
      setBusy(false)
    }
  }

  const clearRestoreSelection = () => {
    setFileName(null)
    setRestoreBackup(null)
    setRestoreRawText(null)
    setRestoreSummary(null)
    setConfirmed(false)
    setRestoreError(null)
    if (fileInputRef.current) fileInputRef.current.value = ''
  }

  const handleFile = async (event: ChangeEvent<HTMLInputElement>) => {
    setRestoreError(null)
    setResult(null)
    setConfirmed(false)
    const file = event.target.files?.[0]
    if (!file) {
      setFileName(null)
      setRestoreBackup(null)
      setRestoreRawText(null)
      setRestoreSummary(null)
      return
    }
    setFileName(file.name)
    try {
      const text = (await file.text()).replace(/^\uFEFF/, '')
      const parsed: unknown = JSON.parse(text)
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        throw new Error('备份文件内容须为 JSON 对象')
      }
      setRestoreBackup(parsed)
      setRestoreRawText(text)
      setRestoreSummary(summarize(parsed))
    } catch (err) {
      setRestoreBackup(null)
      setRestoreRawText(null)
      setRestoreSummary(null)
      setRestoreError(err instanceof Error ? new Error(`无法读取备份文件：${err.message}`) : err)
    }
  }

  const handleRestore = async (event: FormEvent) => {
    event.preventDefault()
    if (busy) return
    setRestoreError(null)
    setResult(null)
    if (!restoreBackup || !restoreRawText) {
      setRestoreError(new Error('请先选择完整备份 JSON 文件'))
      return
    }
    if (!confirmed) {
      setRestoreError(new Error('请先勾选确认：恢复将整体替换当前全场状态'))
      return
    }
    const summaryLines = [
      fileName ? `备份文件：${fileName}` : '',
      restoreSummary?.stateSha256 ? `备份摘要：${restoreSummary.stateSha256.slice(0, 12)}…` : '',
      currentSha ? `当前摘要：${currentSha.slice(0, 12)}…` : '',
    ].filter(Boolean)
    const accepted = await confirmAction(
      [
        `将使用备份 ${fileName || '文件'} 整体覆盖当前全场状态，此操作会立即替换所有运行数据。`,
        ...summaryLines,
        '请确认已下载当前数据备份并核对摘要。',
      ].join('\n'),
      { title: '确认恢复全场状态', confirmLabel: '覆盖并恢复', cancelLabel: '取消', danger: true },
    )
    if (!accepted) return
    setBusy(true)
    try {
      const expected = currentSha ?? (await fetchCurrent()).stateSha256
      if (!expected) {
        throw new Error('当前全场状态摘要为空，无法建立恢复前置')
      }
      const rawBody = `{"confirm":true,"expectedStateSha256":${JSON.stringify(expected)},"backup":${restoreRawText}}`
      const { payload } = await rawBackupRequest('annotation/system/restore', 'POST', rawBody)
      const response = payload as RestoreResponse
      setResult(response)
      setCurrentSha(null)
      setCurrentSummary(null)
      setRestoreBackup(null)
      setRestoreRawText(null)
      setRestoreSummary(null)
      setFileName(null)
      setConfirmed(false)
      setCurrentError(null)
      setRestoreError(null)
      if (fileInputRef.current) fileInputRef.current.value = ''
    } catch (err) {
      if (err instanceof ApiError && err.status === 403) setCurrentError(err)
      else setRestoreError(err)
    } finally {
      setBusy(false)
    }
  }

  const forbidden = currentError instanceof ApiError && currentError.status === 403
  if (forbidden || (!!me && !(me.systemPermissions ?? []).includes('BACKUP_RESTORE'))) {
    return (
      <div className="page">
        <PageHeader title="整场备份与恢复" subtitle="下载当前完整备份；按需校验并恢复全场数据。" />
        <section className="panel">
          <div className="notice notice-warn" role="alert">
            <strong>当前账号没有备份与恢复权限</strong>
            <p>访问此页面需要系统权限「全场备份与恢复」（BACKUP_RESTORE）。如需开通，请联系管理员为你的账号分配该权限。</p>
          </div>
          <div className="form-actions">
            <Link to="/platform" className="btn btn-secondary" data-back>返回系统首页</Link>
            <button type="button" className="btn btn-ghost" onClick={handleRefresh} disabled={busy}>
              重新检查权限
            </button>
          </div>
        </section>
      </div>
    )
  }

  const diffRows = currentSummary?.counts && restoreSummary?.counts
    ? countRows(currentSummary.counts, restoreSummary.counts)
    : []
  const changedRows = diffRows.filter((row) => row.changed)
  const restoreConflict = restoreError instanceof ApiError && restoreError.status === 412

  return (
    <div className="page">
      <PageHeader
        title="整场备份与恢复"
        subtitle="下载当前完整备份；按需校验并恢复全场数据。"
      />

      <section className="panel">
        <div className="section-head">
          <h2>当前全场状态</h2>
          <div className="form-actions">
            <button type="button" className="btn btn-secondary" disabled={busy} onClick={handleRefresh}>
              {currentSummary ? '刷新状态摘要' : '读取当前状态摘要'}
            </button>
            <button type="button" className="btn btn-primary" disabled={busy} onClick={handleDownload}>
              下载完整备份 JSON
            </button>
          </div>
        </div>
        <p className="hint" style={{ marginTop: -6 }}>下载只读取并导出当前数据，不会改动全场状态。</p>

        {!!currentError && (
          <>
            <ErrorNotice error={currentError} />
            <div className="form-actions">
              <button type="button" className="btn btn-secondary" disabled={busy} onClick={handleRefresh}>
                重试读取
              </button>
            </div>
          </>
        )}

        {currentSummary ? (
          <>
            <dl className="detail-grid">
              <dt>状态摘要</dt>
              <dd><code>{currentSummary.stateSha256 ?? '—'}</code></dd>
              <dt>生成时间</dt>
              <dd>{currentSummary.createdAt ? <LocalTime value={currentSummary.createdAt} /> : '—'}</dd>
            </dl>
            <details className="utility-details">
              <summary><h2>部署与契约信息</h2></summary>
              <dl className="detail-grid">
                <dt>部署侧</dt>
                <dd>{currentSummary.side ?? '—'}</dd>
                <dt>契约版本</dt>
                <dd>{currentSummary.contractVersion ?? '—'}</dd>
                <dt>操作人</dt>
                <dd>{currentSummary.createdBy ?? '—'}</dd>
              </dl>
              <JsonDetails value={currentSummary.counts} label="查看对象计数" />
            </details>
          </>
        ) : (
          <p className="muted">
            尚未读取状态摘要。点击「读取当前状态摘要」或「下载完整备份 JSON」可获取最新状态摘要与对象计数。
          </p>
        )}
      </section>

      <section className="panel">
        <div className="section-head">
          <h2>从备份恢复</h2>
          <span className="badge badge-warn">危险操作 · 整体替换</span>
        </div>
        <p className="hint" style={{ marginTop: -6 }}>
          恢复会先校验备份格式、部署侧与当前状态摘要，再整体替换当前数据；校验或写入失败不会改动现有数据。
        </p>
        <form onSubmit={handleRestore} aria-busy={busy}>
          <label className="field">
            <span>选择完整备份 JSON 文件</span>
            <input
              ref={fileInputRef}
              type="file"
              accept=".json,application/json"
              onChange={handleFile}
              disabled={busy}
            />
          </label>
          {fileName && (
            <div className="form-actions" style={{ marginTop: 8 }}>
              <span className="muted">已选择：<strong>{fileName}</strong></span>
              <button
                type="button"
                className="btn btn-ghost btn-sm"
                onClick={clearRestoreSelection}
                disabled={busy}
              >
                移除文件
              </button>
            </div>
          )}
          {restoreSummary && (
            <>
              <dl className="detail-grid">
                <dt>备份时间</dt>
                <dd>{restoreSummary.createdAt ? <LocalTime value={restoreSummary.createdAt} /> : '—'}</dd>
                <dt>部署侧</dt>
                <dd>{restoreSummary.side ?? '—'}</dd>
                <dt>备份状态摘要</dt>
                <dd><code>{restoreSummary.stateSha256 ?? '—'}</code></dd>
              </dl>
              <details className="utility-details">
                <summary><h2>备份文件格式信息</h2></summary>
                <dl className="detail-grid">
                  <dt>格式</dt>
                  <dd>{restoreSummary.format ?? '—'} / {restoreSummary.formatVersion ?? '—'}</dd>
                  <dt>契约版本</dt>
                  <dd>{restoreSummary.contractVersion ?? '—'}</dd>
                </dl>
              </details>
              {currentSummary?.side && restoreSummary.side && currentSummary.side !== restoreSummary.side && (
                <div className="notice notice-warn" role="alert" style={{ marginTop: 10 }}>
                  备份部署侧（{restoreSummary.side}）与当前部署侧（{currentSummary.side}）不一致，恢复可能被服务端拒绝。
                </div>
              )}
              {currentSha && restoreSummary.stateSha256 === currentSha && (
                <div className="notice notice-warn" role="status" style={{ marginTop: 10 }}>
                  备份摘要与当前全场状态一致，恢复不会改变数据。
                </div>
              )}
              {diffRows.length > 0 && (
                <div className="backup-diff">
                  <h3 className="sub-heading">恢复前后对象计数对比</h3>
                  {changedRows.length === 0 ? (
                    <p className="hint" style={{ margin: '4px 0 0' }}>
                      对象计数与当前一致（{diffRows.length} 项均无变化）。
                    </p>
                  ) : (
                    <div className="table-wrap" tabIndex={0} aria-label="发生变化的对象计数，可横向滚动">
                      <table className="data-table" style={{ minWidth: 420 }}>
                        <thead>
                          <tr><th>对象</th><th>当前</th><th>备份</th><th>变化</th></tr>
                        </thead>
                        <tbody>
                          {changedRows.map((row) => (
                            <tr key={row.key} className="row-changed">
                              <td><code>{row.key}</code></td>
                              <td>{row.before ?? '—'}</td>
                              <td>{row.after ?? '—'}</td>
                              <td>{row.delta === null ? '有变化' : row.delta > 0 ? `+${row.delta}` : String(row.delta)}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                  <details className="utility-details" style={{ marginTop: 10 }}>
                    <summary><h2>查看全部 {diffRows.length} 项对象计数</h2></summary>
                    <div className="table-wrap" tabIndex={0} aria-label="全部对象计数，可横向滚动">
                      <table className="data-table" style={{ minWidth: 420 }}>
                        <thead>
                          <tr><th>对象</th><th>当前</th><th>备份</th><th>变化</th></tr>
                        </thead>
                        <tbody>
                          {diffRows.map((row) => (
                            <tr key={row.key} className={row.changed ? 'row-changed' : undefined}>
                              <td><code>{row.key}</code></td>
                              <td>{row.before ?? '—'}</td>
                              <td>{row.after ?? '—'}</td>
                              <td>{row.changed ? (row.delta === null ? '有变化' : row.delta > 0 ? `+${row.delta}` : String(row.delta)) : '不变'}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  </details>
                </div>
              )}
              {!currentSha && (
                <p className="hint" style={{ marginTop: 10 }}>
                  当前状态摘要尚未读取；确认恢复时会自动读取最新状态摘要作为恢复前置。
                </p>
              )}
              <label style={{ marginTop: 12 }}>
                <input
                  type="checkbox"
                  checked={confirmed}
                  disabled={busy}
                  onChange={(event) => setConfirmed(event.target.checked)}
                />
                {' '}我已知晓，<strong className="lock-warning">恢复将整体替换当前全场状态</strong>，并保留恢复前审计记录
              </label>
              <div className="form-actions" style={{ marginTop: 12 }}>
                {!confirmed && <ActionHint>请先勾选确认恢复</ActionHint>}
                <button type="submit" className="btn btn-danger" disabled={busy || !restoreBackup || !confirmed}>
                  {busy ? '正在处理…' : '确认恢复全场状态'}
                </button>
              </div>
            </>
          )}
          {!restoreBackup && !restoreError && (
            <p className="hint" style={{ marginTop: 10 }}>
              选择由本页下载的完整备份 JSON 后，会先展示备份摘要与对象计数差异，再允许确认恢复。
            </p>
          )}
      {result && (
        <section
          ref={resultRef}
          className="panel"
          style={{ scrollMarginTop: 96 }}
          aria-label="恢复结果"
        >
          <div className="section-head">
            <h2>恢复结果</h2>
            <span className="badge badge-ok">已读回核验</span>
          </div>
          <div className="notice notice-ok" role="status" aria-live="polite">
            <p>
              已于 {result.restoredAt ? <LocalTime value={result.restoredAt} /> : '—'} 恢复（部署侧 {result.side ?? '—'}）。
            </p>
          </div>
          <dl className="detail-grid">
            <dt>恢复前状态摘要</dt>
            <dd><code>{result.previousStateSha256 ?? '—'}</code></dd>
            <dt>备份状态摘要</dt>
            <dd><code>{result.backup?.stateSha256 ?? '—'}</code></dd>
          </dl>
          <JsonDetails value={result.counts} label="查看恢复后对象计数" />
        </section>
      )}

          {!!restoreError && (
            <div style={{ marginTop: 10 }}>
              <ErrorNotice inline error={restoreError} />
              {restoreConflict && (
                <div className="form-actions" style={{ marginTop: 8 }}>
                  <button
                    type="button"
                    className="btn btn-secondary"
                    disabled={busy}
                    onClick={async () => {
                      setRestoreError(null)
                      await handleRefresh()
                    }}
                  >
                    刷新当前状态摘要后重试
                  </button>
                </div>
              )}
            </div>
          )}
        </form>
      </section>
    </div>
  )
}
