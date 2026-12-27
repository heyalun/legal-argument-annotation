import { useEffect, useRef, useState } from 'react'

export function Count({ value }: { value: number }) {
  const last = useRef(0)
  const [shown, setShown] = useState(value)
  useEffect(() => {
    const from = last.current

    if (typeof window === "undefined" || !window.matchMedia?.('(prefers-reduced-motion: no-preference)').matches) {
      last.current = value
      setShown(value)
      return
    }
    const start = performance.now()
    let frame = requestAnimationFrame(step)
    function step(now: number) {
      const fraction = Math.max(0, Math.min(1,(now-start)/320))
      last.current = Math.round(value+(from-value)*(1-fraction)**3)
      setShown(last.current)
      if (fraction<1) frame = requestAnimationFrame(step)
    }
    return () => cancelAnimationFrame(frame)
  },[value])
  if (shown === value) return value
  return <span aria-label={String(value)} role="img"><span aria-hidden="true">{shown}</span></span>
}
