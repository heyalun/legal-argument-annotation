import { useEffect, useRef, useState } from 'react'

export type ConfirmOptions = {
  title?: string
  confirmLabel?: string
  cancelLabel?: string
  danger?: boolean
}

type ConfirmRequest = {
  id: number
  message: string
  title: string
  confirmLabel: string
  cancelLabel: string
  danger: boolean
  resolve: (accepted: boolean) => void
}

let sequence = 0
let pending: ConfirmRequest | null = null
const listeners = new Set<(request: ConfirmRequest | null) => void>()

function publish(request: ConfirmRequest | null) {
  pending = request
  listeners.forEach((listener) => listener(request))
}

/** 统一的应用内确认弹窗；返回 Promise，替代浏览器原生 confirm。 */
export function confirmAction(message: string, options: ConfirmOptions = {}): Promise<boolean> {
  return new Promise((resolve) => {
    if (pending) {
      pending.resolve(false)
    }
    publish({
      id: ++sequence,
      message,
      title: options.title ?? '请确认操作',
      confirmLabel: options.confirmLabel ?? '确认',
      cancelLabel: options.cancelLabel ?? '取消',
      danger: options.danger ?? false,
      resolve,
    })
  })
}

export function ConfirmHost() {
  const [request, setRequest] = useState<ConfirmRequest | null>(pending)
  const confirmRef = useRef<HTMLButtonElement>(null)
  const cancelRef = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    const listener = (next: ConfirmRequest | null) => setRequest(next)
    listeners.add(listener)
    return () => {
      listeners.delete(listener)
    }
  }, [])

  useEffect(() => {
    if (!request) return
    ;(request.danger ? cancelRef : confirmRef).current?.focus()
    const previous = typeof document !== 'undefined' ? document.activeElement as HTMLElement | null : null
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault()
        request.resolve(false)
        publish(null)
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => {
      window.removeEventListener('keydown', onKeyDown)
      if (previous && previous.isConnected) previous.focus()
    }
  }, [request])

  if (!request) return null

  const close = (accepted: boolean) => {
    request.resolve(accepted)
    publish(null)
  }

  return (
    <div className="confirm-backdrop" role="presentation" onMouseDown={() => close(false)}>
      <div
        className="confirm-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby={`confirm-title-${request.id}`}
        aria-describedby={`confirm-message-${request.id}`}
        onMouseDown={(event) => event.stopPropagation()}
      >
        <h2 id={`confirm-title-${request.id}`}>{request.title}</h2>
        <p id={`confirm-message-${request.id}`}>{request.message}</p>
        <div className="form-actions confirm-actions">
          <button ref={cancelRef} type="button" className="btn btn-secondary" onClick={() => close(false)} data-back={request.cancelLabel.startsWith('返回') || undefined}>
            {request.cancelLabel}
          </button>
          <button
            ref={confirmRef}
            type="button"
            className={request.danger ? 'btn btn-danger' : 'btn btn-primary'}
            onClick={() => close(true)}
          >
            {request.confirmLabel}
          </button>
        </div>
      </div>
    </div>
  )
}
