import type { ReactNode } from 'react'

type HintProps = {
  id?: string
  state?: 'attention' | 'pending' | 'ready' | 'readonly' | 'info'
  children: ReactNode
}

/** Keep the next required step next to its action, including for keyboard users. */
export function ActionHint({id, state = 'attention', children}: HintProps) {
  return <span id={id} className="action-hint" role="status" aria-atomic="true" data-state={state}>
    <span>{children}</span>
  </span>
}

export function DraftActions({id, state, hint, children}: HintProps & {hint: string}) {
  return <div className="btn-row draft-actions">
    <ActionHint id={id} state={state}>{hint}</ActionHint>
    <div className="draft-buttons">{children}</div>
  </div>
}
