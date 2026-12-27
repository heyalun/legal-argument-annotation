import './highlights.css'
import './motion.css'

const motion = matchMedia('(hover: hover) and (prefers-reduced-motion: no-preference) and (forced-colors: none)')
const controls = '.btn,.flow-card,.entry-card,.case-shelf button,.case-cover,.mode-tab,.nav-link,.rr-editor button,.rr45 button,.learning > nav button,.learning .case-cover button,.wg-page button'
let active: HTMLElement | null = null
let frame = 0

function clear() {
  cancelAnimationFrame(frame)
  frame = 0
  if (!active) return
  active.removeAttribute('data-glint')
  active.style.removeProperty('--gx')
  active.style.removeProperty('--gy')
  active.style.removeProperty('--tilt')
  active = null
}

function highlight(event: PointerEvent) {
  if (!motion.matches || event.pointerType === 'touch' || !(event.target instanceof Element)) return
  const target = event.target.closest<HTMLElement>(controls)
  if (target !== active) clear()
  if (!target || target.matches(':disabled,[aria-disabled=true]')) return
  active = target
  cancelAnimationFrame(frame)
  frame = requestAnimationFrame(() => {
    const rect = target.getBoundingClientRect()
    target.style.setProperty('--gx', (event.clientX - rect.left) + 'px')
    target.style.setProperty('--gy', (event.clientY - rect.top) + 'px')
    if (target.matches('.flow-card,.entry-card,.case-shelf button,.case-cover')) {
      const x = (event.clientX - rect.left) / rect.width - .5
      const y = (event.clientY - rect.top) / rect.height - .5
      target.style.setProperty('--tilt', 'perspective(900px) translateY(-3px) rotateX('+(-2*y)+'deg) rotateY('+(2*x)+'deg)')
    }
    target.dataset.glint = ''
  })
}

document.addEventListener('pointermove', highlight, { passive: true })
document.addEventListener('pointerleave', clear)
window.addEventListener('blur', clear)
motion.addEventListener('change', clear)
if (import.meta.hot) import.meta.hot.dispose(() => {
  document.removeEventListener('pointermove', highlight)
  document.removeEventListener('pointerleave', clear)
  window.removeEventListener('blur', clear)
  motion.removeEventListener('change', clear)
  clear()
})
