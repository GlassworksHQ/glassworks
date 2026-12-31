import s from './Dashboard.module.css';
import { docked, HEADER, layOut, type Look, type Placed, type Previews, type View } from './outline';

// The tokens with the values OutlineArt.kt has. Climate's orange isn't the brand's: the panel says it.
const MEDIA = 'var(--sky)';
const SUN = 'var(--amber)';
const ABOUT: Record<string, string> = {
  l: SUN, p: SUN, v: 'var(--violet)', m: MEDIA, w: MEDIA, a: MEDIA, k: 'var(--green)', n: 'var(--green)',
};

function Bar({ x, y, w, h, o = 0.12, fill }: { x: number; y: number; w: number; h: number; o?: number; fill: string }) {
  return w > 0 ? <rect x={x} y={y} width={w} height={h} rx={h / 2} fill={fill} opacity={o}/> : null;
}

function Face({ p: { kind, about, w, h }, look }: { p: Placed; look: Look }) {
  const color = about === 'c' ? look.climate : ABOUT[about] ?? look.primary;
  const text = look.text;
  switch (kind) {
    case 't': case 'b': return <>
      <circle cx="29" cy={h / 2} r="18" fill={kind === 'b' ? text : color} opacity={kind === 'b' ? 0.12 : 0.24}/>
      {kind === 't' && <circle cx="29" cy={h / 2} r="7" fill={color}/>}
      <Bar x={57} y={h / 2 - 11} w={Math.min(78, w - 66)} h={9} o={kind === 'b' ? 0.12 : 0.28} fill={text}/>
      <Bar x={57} y={h / 2 + 6} w={Math.min(44, w - 70)} h={7} fill={text}/>
    </>;
    case 'g': {
      const b = h - 26;
      return <>
        <Bar x={14} y={16} w={Math.min(78, w - 28)} h={9} o={0.28} fill={text}/>
        <path d={`M0 ${b}C${w * .13} ${b + 5} ${w * .2} ${b + 3} ${w * .3} ${b - 7}S${w * .5} ${b - 27} ${w * .64} ${b - 20}S${w * .87} ${b - 10} ${w} ${b - 24}`} fill="none" stroke={color} strokeWidth="5"/>
      </>;
    }
    case 'l': return <>{[27, 61, 95].map(y => <g key={y}>
      <circle cx="25" cy={y} r="9" fill={text} opacity=".12"/>
      <Bar x={46} y={y - 5} w={Math.min(78, w - 108)} h={9} o={0.28} fill={text}/>
      <Bar x={w - 48} y={y - 4} w={34} h={8} fill={text}/>
    </g>)}</>;
    case 'p': return <g fill={text} opacity=".14">
      <path d={`M0 ${h * .78}L${w * .3} ${h * .45}L${w * .52} ${h * .7}L${w * .7} ${h * .52}L${w} ${h * .8}V${h - 14}a14 14 0 0 1 -14 14H14a14 14 0 0 1 -14 -14Z`}/>
      <circle cx={w * .78} cy={h * .27} r="11"/>
    </g>;
    case 'd': {
      const r = Math.min(h * .33, w / 2 - 10);
      const at = (deg: number) => `${w / 2 + r * Math.cos(deg * Math.PI / 180)} ${h / 2 + 4 + r * Math.sin(deg * Math.PI / 180)}`;
      return <g fill="none" strokeWidth="9" strokeLinecap="round">
        <path d={`M${at(135)}A${r} ${r} 0 1 1 ${at(45)}`} stroke={text} opacity=".12"/>
        <path d={`M${at(135)}A${r} ${r} 0 0 1 ${at(285)}`} stroke={color}/>
      </g>;
    }
    case 'w': return <>
      <circle cx="38" cy="36" r="15" fill={SUN}/>
      <Bar x={68} y={24} w={Math.min(96, w - 82)} h={9} o={0.28} fill={text}/>
      {[.1, .3, .5, .7, .9].map(k => <circle key={k} cx={w * k} cy="82" r="9" fill={text} opacity=".12"/>)}
    </>;
    case 'm': return <>
      <rect x="12" y="12" width={h - 24} height={h - 24} rx="9" fill={MEDIA} opacity=".3"/>
      <Bar x={h + 2} y={22} w={Math.min(78, w - h - 14)} h={9} o={0.28} fill={text}/>
      <Bar x={h + 2} y={h - 24} w={w - h - 16} h={5} fill={text}/>
      <Bar x={h + 2} y={h - 24} w={(w - h) * .35} h={5} o={1} fill={MEDIA}/>
    </>;
    case 'r': return <>
      <circle cx={w / 2} cy="42" r="20" fill={color} opacity=".24"/>
      <rect x={w / 2 - 6} y="32" width="12" height="19" rx="1.5" fill="none" stroke={color} strokeWidth="3"/>
      <Bar x={w / 2 - 30} y={82} w={Math.min(60, w - 12)} h={9} o={0.28} fill={text}/>
    </>;
    default: return <>
      <Bar x={14} y={16} w={w * .5} h={9} fill={text}/>
      <Bar x={14} y={38} w={w - 40} h={8} fill={text}/>
      <Bar x={14} y={54} w={w * .6} h={8} fill={text}/>
    </>;
  }
}

/** The dashboard's first view as the panel's own setup draws it (OutlineArt.kt), but for the names, which stay on the panel. */
export function DashboardSketch({ view, previews }: { view: View; previews: Previews }) {
  const { look, width } = previews;
  const side = docked(previews);
  const scale = 198 / width;
  const high = 94 / scale;
  return <svg className={s.art} viewBox="0 0 208 90" aria-hidden="true">
    <svg x="5" y="6" width="198" height="94" viewBox={`0 0 ${width} ${high}`}>
      <rect width={width} height={high + 60} rx={10 / scale} fill={look.page}/>
      {layOut(view, previews).filter(p => p.y < high).map((p, i) => <g key={i} transform={`translate(${p.x} ${p.y})`}>
        {p.kind === 'h' ? <Bar x={4} y={9} w={Math.min(92, p.w - 8)} h={11} o={0.24} fill={look.text}/> : <>
          <rect width={p.w} height={p.h} rx="14" fill={look.card} stroke={look.text} strokeOpacity=".1"/>
          <Face p={p} look={look}/>
        </>}
      </g>)}
      <path d={`M0 ${HEADER}V${10 / scale}a${10 / scale} ${10 / scale} 0 0 1 ${10 / scale} ${-10 / scale}H${width - 10 / scale}a${10 / scale} ${10 / scale} 0 0 1 ${10 / scale} ${10 / scale}V${HEADER}Z`} fill={look.header}/>
      <Bar x={60 + side} y={22} w={120} h={12} o={0.6} fill={look.headerText}/>
      {side > 0 && <>
        <rect y={HEADER} width={side} height={high} fill={look.card}/>
        {[0, 1, 2, 3, 4, 5, 6].map(i => <g key={i} opacity={i ? 0.14 : 1} fill={i ? look.text : look.primary}>
          <circle cx="32" cy={HEADER + 28 + 48 * i} r="9"/><rect x="60" y={HEADER + 23 + 48 * i} width={74 + 22 * (i * 5 % 4)} height="10" rx="5"/>
        </g>)}
      </>}
    </svg>
    <rect x="5" y="6" width="198" height="94" rx="10" fill="none" stroke="currentColor" strokeOpacity=".18"/>
  </svg>;
}
