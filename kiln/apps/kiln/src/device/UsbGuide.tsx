import type { UsbDebugSteps, UsbPlace } from '@glassworks/kiln-core';
import { Mark } from '../components/Mark';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';

export const USB_DEBUGGING_SWITCH = 'USB debugging';

/** Where the switch is: the path to the page it is on. */
export const usbDebugPageOf = (p: UsbPlace) => (p.path.at(-1) === USB_DEBUGGING_SWITCH ? p.path.slice(0, -1) : p.path);

export function UsbSources({ sources }: Pick<UsbDebugSteps, 'sources'>) {
  const t = useKilnT();
  if (!sources.length) return null;
  return (
    <p className="small">
      {rich(t, 'usb.debug.sources', {
        sources: sources.map((src, i) => (
          <span key={src.href}>
            {i > 0 && ` ${t('usb.debug.and')} `}
            <a className="link" href={src.href} target="_blank" rel="noreferrer">{src.title.split(':')[0]}</a>
          </span>
        )),
      })}
    </p>
  );
}

export function UsbGuide() {
  return (
    <div className="usb-guide" aria-hidden="true">
      <svg viewBox="0 0 420 142" fill="none" stroke="currentColor" strokeLinejoin="round">
        <path d="M151 95h24c48 0 18-24 66-24h36" strokeWidth="4" opacity=".24" />
        <path className="usb-signal" d="M151 95h24c48 0 18-24 66-24h36" pathLength="100" strokeWidth="3" strokeLinecap="round" />
        <g fill="var(--night)" strokeOpacity=".6">
          <rect x="23" y="25" width="128" height="84" rx="7" />
          <path d="M10 109h154l-4 5H14Z" />
          <rect x="277" y="23" width="130" height="96" rx="10" />
          <rect x="151" y="91" width="12" height="8" rx="2" />
          <rect x="265" y="67" width="12" height="8" rx="2" />
        </g>
        <g fill="currentColor" fillOpacity=".065" stroke="none">
          <rect x="29" y="31" width="116" height="72" rx="3" />
          <rect x="285" y="31" width="114" height="80" rx="5" />
        </g>
        <svg x="64" y="44" width="46" height="46" stroke="none"><Mark width={46} /></svg>
        <g transform="translate(313 50)" stroke="none">
          <rect width="25" height="42" rx="5" fill="url(#gw-ember)" />
          <rect x="32" width="26" height="18" rx="4" fill="var(--sky)" opacity=".85" />
          <rect x="32" y="24" width="26" height="18" rx="4" fill="currentColor" opacity=".3" />
        </g>
      </svg>
    </div>
  );
}
