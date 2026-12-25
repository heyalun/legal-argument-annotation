import { useState, type ChangeEvent, type FormEvent } from 'react'
import { apiRequest } from '../../../api/client'
import { ErrorNotice, JsonDetails, PageHeader } from '../ui'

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
  if (!value || typeof value !== 'object') return null
  return value as BackupSummary
}

function downloadJson(filename: string, value: unknown) {
  const blob = new Blob([JSON.stringify(value, null, 2)], { type: 'application/json;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  anchor.click()
  URL.revokeObjectURL(url)
}

export function BackupPage() {
  const [currentSha, setCurrentSha] = useState<string | null>(null)
  const [currentSummary, setCurrentSummary] = useState<BackupSummary | null>(null)
  const [fileName, setFileName] = useState<string | null>(null)
  const [restoreBackup, setRestoreBackup] = useState<unknown>(null)
  const [restoreSummary, setRestoreSummary] = useState<BackupSummary | null>(null)
  const [confirmed, setConfirmed] = useState(false)
  const [result, setResult] = useState<RestoreResponse | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)

  const fetchCurrent = async (): Promise<BackupSummary> => {
    const envelope = await apiRequest<BackupSummary>('annotation/system/backup')
    setCurrentSummary(envelope)
    setCurrentSha(envelope.stateSha256 ?? null)
    return envelope
  }

  const handleRefresh = async () => {
    setError(null)
    setBusy(true)
    try {
      await fetchCurrent()
    } catch (err) {
      setError(err)
    } finally {
      setBusy(false)
    }
  }

  const handleDownload = async () => {
    setError(null)
    setBusy(true)
    try {
      const envelope = await fetchCurrent()
      const stamp = (envelope.stateSha256 ?? 'current').slice(0, 12)
      downloadJson(`system-backup-${stamp}.json`, envelope)
    } catch (err) {
      setError(err)
    } finally {
      setBusy(false)
    }
  }

  const handleFile = async (event: ChangeEvent<HTMLInputElement>) => {
    setError(null)
    setResult(null)
    setConfirmed(false)
    const file = event.target.files?.[0]
    if (!file) {
      setFileName(null)
      setRestoreBackup(null)
      setRestoreSummary(null)
      return
    }
    setFileName(file.name)
    try {
      const parsed: unknown = JSON.parse(await file.text())
      if (!parsed || typeof parsed !== 'object') {
        throw new Error('备份文件内容须为 JSON 对象')
      }
      setRestoreBackup(parsed)
      setRestoreSummary(summarize(parsed))
    } catch (err) {
      setRestoreBackup(null)
      setRestoreSummary(null)
      setError(err instanceof Error ? new Error(`无法读取备份文件：${err.message}`) : err)
    }
  }

  const handleRestore = async (event: FormEvent) => {
    event.preventDefault()
    setError(null)
    setResult(null)
    if (!restoreBackup) {
      setError(new Error('请先选择完整备份 JSON 文件'))
      return
    }
    if (!confirmed) {
      setError(new Error('请先勾选确认：恢复将整体替换当前全场状态'))
      return
    }
    setBusy(true)
    try {
      const expected = currentSha ?? (await fetchCurrent()).stateSha256
      if (!expected) {
        throw new Error('当前全场状态摘要为空，无法建立恢复前置')
      }
      const response = await apiRequest<RestoreResponse>('annotation/system/restore', {
        method: 'POST',
        autoIdempotency: true,
        body: {
          confirm: true,
          expectedStateSha256: expected,
          backup: restoreBackup,
        },
      })
      setResult(response)
      setCurrentSha(null)
      setCurrentSummary(null)
      setRestoreBackup(null)
      setRestoreSummary(null)
      setFileName(null)
      setConfirmed(false)
    } catch (err) {
      setError(err)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="page">
      <PageHeader
        title="整场备份与恢复"
        subtitle="FR-F16-08 / UC31：导出整场运行态快照，或在显式确认且当前状态摘要匹配时恢复；须系统权限 BACKUP_RESTORE，失败保留原状态并记录审计。"
        actions={
          <button type="button" className="btn btn-ghost" disabled={busy} onClick={handleRefresh}>
            读取当前状态摘要
          </button>
        }
      />

      <ErrorNotice error={error} />

      <section className="panel">
        <div className="section-head">
          <h2>当前全场状态</h2>
          <button type="button" className="btn btn-primary" disabled={busy} onClick={handleDownload}>
            下载完整备份 JSON
          </button>
        </div>
        {currentSummary ? (
          <>
            <dl className="detail-grid">
              <dt>stateSha256</dt>
              <dd>
                <code>{currentSummary.stateSha256}</code>
              </dd>
              <dt>部署侧</dt>
              <dd>{currentSummary.side ?? '—'}</dd>
              <dt>契约版本</dt>
              <dd>{currentSummary.contractVersion ?? '—'}</dd>
              <dt>生成时间</dt>
              <dd>{currentSummary.createdAt ?? '—'}</dd>
              <dt>操作人</dt>
              <dd>{currentSummary.createdBy ?? '—'}</dd>
            </dl>
            <JsonDetails value={currentSummary.counts} label="查看对象计数" />
          </>
        ) : (
          <p className="muted">
            读取当前状态摘要可获取恢复前置 expectedStateSha256；下载完整备份只读且不改变全场状态。
          </p>
        )}
      </section>

      <section className="panel">
        <div className="section-head">
          <h2>从备份恢复</h2>
        </div>
        <p className="muted">
          恢复会先校验备份格式、部署侧、迁移、引用完整性与当前状态摘要，再整体替换运行态并读回核验；校验或写入失败不会声称成功。
        </p>
        <form onSubmit={handleRestore}>
          <label className="field">
            <span>选择完整备份 JSON 文件</span>
            <input type="file" accept=".json,application/json" onChange={handleFile} />
          </label>
          {fileName && <p className="muted">已选择：{fileName}</p>}
          {restoreSummary && (
            <dl className="detail-grid">
              <dt>格式</dt>
              <dd>
                {restoreSummary.format ?? '—'} / {restoreSummary.formatVersion ?? '—'}
              </dd>
              <dt>部署侧</dt>
              <dd>{restoreSummary.side ?? '—'}</dd>
              <dt>契约版本</dt>
              <dd>{restoreSummary.contractVersion ?? '—'}</dd>
              <dt>备份时间</dt>
              <dd>{restoreSummary.createdAt ?? '—'}</dd>
              <dt>备份 stateSha256</dt>
              <dd>
                <code>{restoreSummary.stateSha256 ?? '—'}</code>
              </dd>
            </dl>
          )}
          {currentSha && (
            <p className="muted">
              当前状态摘要：<code>{currentSha}</code>
            </p>
          )}
          <label>
            <input
              type="checkbox"
              checked={confirmed}
              onChange={(event) => setConfirmed(event.target.checked)}
            />{' '}
            我已知晓：恢复将整体替换当前全场状态并保留恢复前审计记录
          </label>
          <div className="form-actions">
            <button type="submit" className="btn btn-primary" disabled={busy || !restoreBackup}>
              {busy ? '处理中…' : '确认恢复全场状态'}
            </button>
          </div>
        </form>
      </section>

      {result && (
        <section className="panel">
          <div className="section-head">
            <h2>恢复结果</h2>
            <span className="badge badge-ok">已读回核验</span>
          </div>
          <div className="notice notice-ok" role="status">
            已于 {result.restoredAt ?? '—'} 恢复（部署侧 {result.side ?? '—'}）。
          </div>
          <dl className="detail-grid">
            <dt>恢复前状态摘要</dt>
            <dd>
              <code>{result.previousStateSha256 ?? '—'}</code>
            </dd>
            <dt>备份状态摘要</dt>
            <dd>
              <code>{result.backup?.stateSha256 ?? '—'}</code>
            </dd>
          </dl>
          <JsonDetails value={result.counts} label="查看恢复后对象计数" />
        </section>
      )}
    </div>
  )
}
