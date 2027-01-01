'use client';
import { useEffect, useRef, type ReactNode } from 'react';

/**
 * The part of a report's sheet that scrolls, between its title and its buttons, which are always in sight. Where there is
 * more above or below, that edge fades.
 */
export function SheetScroll({ children }: { children: ReactNode }) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const el = box.current;
    if (!el) return undefined;
    const look = () => {
      el.toggleAttribute('data-above', el.scrollTop > 2);
      el.toggleAttribute('data-below', el.scrollHeight - el.clientHeight - el.scrollTop > 2);
    };
    look();
    // Its own size, and that of what is in it: a section that opens, an error, another language.
    const sizes = new ResizeObserver(look);
    sizes.observe(el);
    if (el.firstElementChild) sizes.observe(el.firstElementChild);
    el.addEventListener('scroll', look, { passive: true });
    return () => {
      sizes.disconnect();
      el.removeEventListener('scroll', look);
    };
  }, []);
  return <div ref={box} className="sheet-scroll"><div>{children}</div></div>;
}
