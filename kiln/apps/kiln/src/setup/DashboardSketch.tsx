import s from './Dashboard.module.css';

// DashboardOutline.kt. Treat every symbol as an instruction to draw a fixed shape, never as text or a URL.
const heights = { o: 1, '2': 1, g: 2, d: 2.5, w: 1.5, m: 1.5, p: 2.5, e: 2 };
type Kind = keyof typeof heights;
export const WINDOW_SIZE = 16;

export function readableOutlines(raw: Record<number, string[]> | undefined, count: number) {
  const outlines = new Map<number, string[]>();
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return outlines;
  for (let i = 0; i < count && outlines.size < WINDOW_SIZE; i++) {
    const columns = raw[i];
    if (Array.isArray(columns) && columns.length >= 1 && columns.length <= 3 &&
        columns.every(column => typeof column === 'string' && /^[o2gdwmpe]{1,6}$/.test(column))) {
      outlines.set(i, columns);
    }
  }
  return outlines;
}

function Tile({ x, width, dim = false }: { x: number; width: number; dim?: boolean }) {
  return <g transform={`translate(${x} 0)`}>
    <rect width={width} height="14" rx="3" fill="currentColor" opacity=".1"/>
    <circle cx="7" cy="7" r="4" fill={dim ? 'currentColor' : 'var(--sky)'} opacity={dim ? '.25' : '.8'}/>
    <path d={`M14 5.5h${Math.min(20, width - 18)}M14 9h${Math.min(11, width - 20)}`} stroke="currentColor" opacity=".38" strokeWidth="2" strokeLinecap="round"/>
  </g>;
}

function Face({ kind }: { kind: Kind }) {
  switch (kind) {
    case 'g': return <path d="M2 21Q10 24 16 17T31 14T45 11L55 5" fill="none" stroke="var(--ink-sky)" strokeWidth="2.3"/>;
    case 'd': return <>
      <path d="M19 30a14 14 0 1 1 20 0" stroke="currentColor" opacity=".22" strokeWidth="3" fill="none"/>
      <path d="M19 30a14 14 0 0 1 15-23" stroke="var(--amber)" strokeWidth="3" fill="none"/>
      <rect x="23" y="18" width="12" height="3" rx="1.5" opacity=".55"/>
    </>;
    case 'p': return <>
      <path d="M2 37L21 14L33 26L41 20L56 37Z" fill="var(--ink-sky)" opacity=".5"/>
      <circle cx="43" cy="10" r="4" opacity=".5"/>
    </>;
    case 'w': return <>
      <circle cx="10" cy="8" r="5" fill="var(--amber)"/>
      <path d="M20 8h18M8 17h3m9 0h3m9 0h3m9 0h3" stroke="currentColor" opacity=".45" strokeWidth="3" strokeLinecap="round"/>
    </>;
    case 'm': return <>
      <rect x="3" y="3" width="16" height="16" rx="3" fill="var(--violet)" opacity=".8"/>
      <path d="M23 6h25M23 11h16M23 16h30" stroke="currentColor" strokeWidth="2" opacity=".42"/>
    </>;
    case 'e': return [7, 15, 23].map(y => <g key={y}>
      <circle cx="7" cy={y} r="2" fill="var(--ink-sky)"/>
      <path d={`M13 ${y}h20m8 0h10`} stroke="currentColor" opacity=".4" strokeWidth="2"/>
    </g>);
  }
}

function Card({ kind, width, height }: { kind: Kind; width: number; height: number }) {
  if (kind === 'o') return <Tile x={0} width={width}/>;
  if (kind === '2') return <><Tile x={0} width={(width - 4) / 2}/><Tile x={(width + 4) / 2} width={(width - 4) / 2} dim/></>;
  const fixed = kind === 'd' || kind === 'w';
  return <>
    <rect width={width} height={height} rx="3" fill="currentColor" opacity=".1"/>
    <g fill="currentColor" transform={fixed ? `translate(${(width - 58) / 2} 0)` : `scale(${width / 58} 1)`}>
      <Face kind={kind}/>
    </g>
  </>;
}

export function DashboardSketch({ columns }: { columns: string[] }) {
  const width = (184 - 4 * (columns.length - 1)) / columns.length;
  return <svg className={s.art} viewBox="0 0 208 90" aria-hidden="true">
    <rect x="5" y="6" width="198" height="94" rx="10" fill="currentColor" fillOpacity=".045" stroke="currentColor" strokeOpacity=".18"/>
    {columns.map((column, i) => {
      let y = 14;
      return <g key={i} transform={`translate(${12 + i * (width + 4)} 0)`}>
        {Array.from(column, (symbol, j) => {
          const kind = symbol as Kind;
          const top = y;
          if (top >= 90) return null;
          y += 18 * heights[kind];
          return <g key={j} transform={`translate(0 ${top})`}><Card kind={kind} width={width} height={y - top - 4}/></g>;
        })}
      </g>;
    })}
  </svg>;
}
