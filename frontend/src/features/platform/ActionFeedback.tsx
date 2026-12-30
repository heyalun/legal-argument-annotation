import { useLayoutEffect, useRef, useState, type ReactNode, type SyntheticEvent } from 'react'
import { createPortal } from 'react-dom'

// Each operation group owns its trigger. A later click elsewhere cannot move its feedback.
export function useActionTarget() {
  const ref = useRef<HTMLElement | null>(null)
  const previous = useRef<Element | null>(null)
  function capture(event: SyntheticEvent<HTMLElement>) {
    const control = event.currentTarget
    ref.current = control instanceof HTMLFormElement
      ? (event.nativeEvent as SubmitEvent).submitter ?? control.querySelector('button[type=submit]') ?? control
      : control
    previous.current = control.closest('.rr-row,[data-draft-relation-id],.tp-action-bar')?.previousElementSibling ?? null
  }
  return { ref, previous, capture }
}

type Target = ReturnType<typeof useActionTarget>

export function ActionFeedback({ target, error, children }: {
  target?: Target
  error: unknown
  children: ReactNode
}) {
  const [host, setHost] = useState<HTMLElement | null>(null)
  const ref = target?.ref
  useLayoutEffect(() => {
    const button = ref?.current?.isConnected ? ref.current : target?.previous.current
    if (!error || !button?.isConnected) {
      setHost(null)
      return
    }
    const row = button !== ref?.current ? button : button.closest('.form-actions,.page-actions,.tp-action-bar,.tp-save-row,.section-head,.rr-map-tools,.placeholder-actions,.button-row,.btn-row') ?? button
    const mount = document.createElement('div')
    mount.className = 'action-feedback'
    row.after(mount)
    setHost(mount)
    return () => mount.remove()
  }, [error, ref])
  useLayoutEffect(() => {
    if (host?.isConnected) revealNotice(host)
  }, [host])
  return host?.isConnected ? createPortal(children, host) : children
}

export function revealNotice(node: HTMLElement | null) {
  if (!node) return
  const rect = node.getBoundingClientRect()
  if (rect.bottom > window.innerHeight - 12 || rect.top < 0) {
    node.scrollIntoView?.({block: 'nearest', behavior:'instant'})
  }
}


export function SuccessNotice({ target, children }: { target?: Target; children: ReactNode }) {
  const local = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    if (!target) revealNotice(local.current)
  }, [children, target?.ref])
  if (!children) return null
  const content = <div className="notice notice-ok" role="status">{children}</div>
  return target
    ? <ActionFeedback target={target} error={children}>{content}</ActionFeedback>
    : <div ref={local} className="action-feedback">{content}</div>
}
