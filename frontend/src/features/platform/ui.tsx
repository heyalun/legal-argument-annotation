import type { ReactNode } from 'react'
import { ApiError } from '../../api/client'

export function PageHeader({
  title,
  subtitle,
  actions,
}: {
  title: string
  subtitle?: ReactNode
  actions?: ReactNode
}) {
  return (
    <header className="page-header">
      <div>
        <h1>{title}</h1>
        {subtitle && <p className="page-subtitle">{subtitle}</p>}
      </div>
      {actions && <div className="page-actions">{actions}</div>}
    </header>
  )
}

export function ErrorNotice({ error }: { error: unknown }) {
  if (!error) {
    return null
  }
  if (error instanceof ApiError) {
    const detailList = Array.isArray(error.details) ? error.details : []
    const technical = [error.code, error.status ? `HTTP ${error.status}` : '']
      .filter(Boolean)
      .join(' · ')
    return (
      <div className="notice notice-error" role="alert">
        <strong>操作失败</strong>
        <p>{error.message}</p>
        {detailList.length > 0 && (
          <ul className="detail-list">
            {detailList.map((item, index) => (
              <li key={index}>{formatDetail(item)}</li>
            ))}
          </ul>
        )}
        {technical && (
          <details className="json-details">
            <summary>查看技术详情</summary>
            <p>
              <code>{technical}</code>
            </p>
          </details>
        )}
      </div>
    )
  }
  return (
    <div className="notice notice-error" role="alert">
      <strong>操作失败</strong>
      <p>{error instanceof Error ? error.message : String(error)}</p>
    </div>
  )
}

function formatDetail(item: unknown): string {
  if (!item || typeof item !== 'object') {
    return String(item)
  }
  const record = item as Record<string, unknown>
  const parts = [record.field, record.objectId, record.reason, record.expected]
    .filter((value) => typeof value === 'string' && value.trim())
    .map((value) => String(value))
  return parts.length > 0 ? parts.join(' · ') : JSON.stringify(item)
}

export function JsonDetails({ value, label = '查看技术详情' }: { value: unknown; label?: string }) {
  return (
    <details className="json-details">
      <summary>{label}</summary>
      <pre>{JSON.stringify(value, null, 2)}</pre>
    </details>
  )
}

export function LoadingLine({ label = '加载中…' }: { label?: string }) {
  return <p role="status" className="muted loading-line">{label}</p>
}

export function EmptyLine({ label = '暂无数据' }: { label?: string }) {
  return <p role="status" className="muted empty-line">{label}</p>
}

export function LocalTime({value}:{value?:string|null}) {
  if (!value) return <>—</>
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return <>{value}</>
  return <time dateTime={value} title={value}>{date.toLocaleString('zh-CN', {
    year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false,
  })}</time>
}
