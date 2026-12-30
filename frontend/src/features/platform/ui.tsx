import { ActionFeedback, revealNotice, type useActionTarget } from './ActionFeedback'
import { useLayoutEffect, useRef } from 'react'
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
        {subtitle && <div className="page-subtitle">{subtitle}</div>}
      </div>
      {actions && <div className="page-actions">{actions}</div>}
    </header>
  )
}

export function ErrorNotice({ error, target, inline = false }: {
  error: unknown
  target?: ReturnType<typeof useActionTarget>
  inline?: boolean
}) {
  const local = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    if (inline && error) revealNotice(local.current)
  }, [inline, error])
  if (!error) return null
  const notice = <ErrorContent error={error}/>
  if (target) return <ActionFeedback target={target} error={error}>{notice}</ActionFeedback>
  return inline ? <div className="action-feedback" ref={local}>{notice}</div> : notice
}

function ErrorContent({error}: {error: unknown}) {
  if (!error) {
    return null
  }
  if (error instanceof ApiError) {
    const detailList = Array.isArray(error.details) ? error.details : []
    const people = detailList.filter(item => item && typeof item === 'object' &&
      typeof item.reason === 'string' && /人员|角色|注册/.test(item.reason))
    const personnel = people.length > 0 && people.length === detailList.length
    const technical = [error.code, error.status ? `HTTP ${error.status}` : '']
      .filter(Boolean)
      .join(' · ')
    return (
      <div className="notice notice-error" role="alert">
        <strong>{personnel ? '请检查任务人员配置' : '操作失败'}</strong>
        {!personnel && <p>{error.message}</p>}
        {detailList.length > 0 && (
          <ul className="detail-list">
            {detailList.map((item, index) => (
              <li key={index}>{personnel ? personIssue(item) : formatDetail(item)}</li>
            ))}
          </ul>
        )}
        {technical && (
          <details className="json-details">
            <summary>查看技术详情</summary>
            {personnel && <><p>{error.message}</p><ul>{detailList.map((item,i) =>
              <li key={i}>{formatDetail(item)}</li>)}</ul></>}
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

function personIssue(item: { objectId?: string; expected?: string; reason: string }) {
  const roles: Record<string,string> = {
    PROPOSITION_ANNOTATOR: '命题标注员', PROPOSITION_ADJUDICATOR: '命题裁定者',
    RELATION_ANNOTATOR: '关系标注员', RELATION_ADJUDICATOR: '关系裁定者',
  }
  const role = roles[item.expected ?? '']
  if (!role || !item.objectId) return item.reason
  if (item.reason.includes('未注册')) return role + ' · ' + item.objectId + ' 未注册，请更换账号。'
  return role + ' · ' + item.reason.replace(item.expected!, role)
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
