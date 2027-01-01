import { useEffect, useLayoutEffect, useRef } from 'react'

const ease = 'cubic-bezier(.2,.8,.3,1)'
const enabled = () => window.matchMedia?.('(prefers-reduced-motion: no-preference) and (forced-colors: none)').matches

export function usePaperMotion(path: string) {
  const previous = useRef(new Map<Element, HTMLElement>())
  const origin = useRef<DOMRect | undefined>(undefined)
  const lastCard = useRef<string | undefined>(undefined)
  useLayoutEffect(() => {
    const current = new Map<Element, HTMLElement>()
    for (const link of document.querySelectorAll<HTMLElement>('.mode-tab.active,.nav-link.active')) {
      const group = link.parentElement!
      current.set(group, link)
      const old = previous.current.get(group)
      if (old === link) continue
      if (old?.isConnected && enabled() && link.animate) {
        const a = old.getBoundingClientRect(), b = link.getBoundingClientRect()
        link.animate([
          { transform: 'translate('+(a.x-b.x)+'px,'+(a.y-b.y)+'px) scaleX('+a.width/b.width+')' },
          { transform: 'scaleX(1.055)', offset: .75 },
          { transform: 'none' }
        ], { pseudoElement: '::before', duration: 310, easing: ease })
      }
      if (group.scrollTo && group.scrollWidth > group.clientWidth)
        group.scrollTo({left: group.scrollLeft + link.getBoundingClientRect().left - group.getBoundingClientRect().left - 8,
          behavior: enabled() ? 'smooth' : 'instant'})
    }
    previous.current = current
    const main = document.querySelector<HTMLElement>('.main-content')
    const card = origin.current
    origin.current = undefined
    if (!main || !enabled() || !main.animate) return
    const box = main.getBoundingClientRect()
    const back = path === '/platform' && lastCard.current
      ? Array.from(main.querySelectorAll('a')).find(a => a.href === lastCard.current)?.getBoundingClientRect() : undefined
    const rect = card ?? back
    const pivot = rect ? (rect.x+rect.width/2-box.x)+'px '+(rect.y+rect.height/2-box.y)+'px' : '50% 0'
    main.animate([{opacity:.45, transformOrigin:pivot, transform:card?'scale(.94)':back?'scale(1.035)':'translateY(8px)'},
      {opacity:1, transformOrigin:pivot, transform:'none'}], {duration:300,easing:ease})
  }, [path])

  useEffect(() => {
    const header = document.querySelector<HTMLElement>('.topbar')!
    let y = window.scrollY
    function scroll() {
      const next = window.scrollY
      if (Math.abs(next-y)<14 && next>40) return
      header.classList.toggle('compact', next>60 && next>y)
      header.classList.toggle('raised', next>20)
      y = next
    }
    function remember(event: MouseEvent) {
      const el = event.target instanceof Element && event.target.closest('button,a')
      if (!el) return
      // React may remove the clicked button before the next frame. Check its
      // origin now so navigating inside a dialog never replays its entrance.
      if (el.closest('dialog')) return
      const rect = el.getBoundingClientRect()
      if (el instanceof HTMLAnchorElement && el.matches('.entry-card,.flow-card,.main-content a') && !event.ctrlKey && !event.metaKey) {
        origin.current = rect
        if (el.matches('.entry-card,.flow-card')) lastCard.current = el.href
      } else origin.current = undefined
      const existing = document.querySelector('dialog[open]')
      requestAnimationFrame(() => {
        const dialog = document.querySelector('dialog[open]')
        if (!dialog || dialog === existing || dialog.hasAttribute('data-own-motion') || !enabled() || !dialog.animate) return
        const box = dialog.getBoundingClientRect()
        dialog.animate([{opacity:0,transform:'translate('+(rect.x+rect.width/2-box.x-box.width/2)+'px,'+(rect.y+rect.height/2-box.y-box.height/2)+'px) scale(.35)'},
          {opacity:1,transform:'none'}],{duration:270,easing:ease})
      })
    }
    scroll()
    window.addEventListener('scroll',scroll,{passive:true})
    document.addEventListener('click',remember,true)
    return () => {
      window.removeEventListener('scroll',scroll)
      document.removeEventListener('click',remember,true)
    }
  },[])
}
