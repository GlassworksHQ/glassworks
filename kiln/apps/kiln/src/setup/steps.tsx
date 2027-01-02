// The setup steps on the Kiln design: Wi-Fi, Home Assistant, the radio role and what to do next in Home
// Assistant. Kiln's wizard shows them over USB, the panel's own page over the LAN or the panel's setup
// hotspot (#34, issue 197); `steps` is the wizard's Session or the page's controller.
import { DEFAULT_PANEL } from '@glassworks/frames/words';
import { type PaneCard, type PaneChanges, validHaUrl } from '@glassworks/setup-channel';
import * as Collapsible from '@radix-ui/react-collapsible';
import * as RadioGroup from '@radix-ui/react-radio-group';
import { useEffect, useId, useState } from 'react';
import type { Network, RadioStep, Setup } from '../wizard/state';
import { Dashboard } from './Dashboard';
import type { SetupSteps, WifiSteps } from './channelSetup';
import { copy } from '../components/copy';
import { Foot } from '../components/Nav';
import { Note, Progress, rowsAt } from '../components/Kit';
import { cap, useText } from '../i18n/I18n';
import { madeFrom } from '../i18n/made';
import { rich } from '../i18n/rich';
import { useSetupT } from '../i18n/setup';
import r from './Radio.module.css';

/** A step's props: a button's work is running (`busy`), what runs it, and the step's state. */
export type StepProps<K extends Setup['phase']> = { busy: boolean; steps: SetupSteps; setup: Extract<Setup, { phase: K }> };

function Signal({ rssi }: { rssi: number }) {
  const t = useSetupT();
  const level = rssi >= -55 ? 4 : rssi >= -67 ? 3 : rssi >= -78 ? 2 : 1;
  return <span className="sig" aria-label={t('wifi.signal', { level })}>{[1, 2, 3, 4].map((i) => <i key={i} style={{ height: i * 3 + 2, opacity: i <= level ? 1 : 0.25 }} />)}</span>;
}
function Lock() {
  const t = useSetupT();
  return <svg className="lock" viewBox="0 0 24 24" aria-label={t('wifi.secure')}><rect x="5" y="11" width="14" height="9" rx="2" /><path d="M8 11V8a4 4 0 0 1 8 0v3" /></svg>;
}

/** A network's password, hidden until somebody asks to see it. Shown, it stays away from the browser's spelling check, which can send it out. */
function Password({ value, onChange, problem, hint }: { value: string; onChange: (value: string) => void; problem?: string; hint?: string }) {
  const t = useSetupT();
  const id = useId();
  const [show, setShow] = useState(false);
  const below = problem ?? hint;
  return (
    <div className="field">
      <span><label htmlFor={id}>{t('wifi.password')}</label></span>
      <div className="pw">
        <input id={id} className="input" type={show ? 'text' : 'password'} value={value} onChange={(e) => { onChange(e.target.value); }} autoComplete="off"
          autoCapitalize="none" autoCorrect="off" spellCheck={false} aria-invalid={!!problem} aria-describedby={below ? `${id}-b` : undefined} />
        <button type="button" className="link eye" aria-label={show ? t('wifi.password.hide') : t('wifi.password.show')} onClick={() => { setShow(!show); }}>{show ? t('wifi.hide') : t('wifi.show')}</button>
      </div>
      {below && <p id={`${id}-b`} className={problem ? 'status err' : 'small'} role={problem ? 'alert' : undefined}>{below}</p>}
    </div>
  );
}

/** The shortest password a WPA network can have (core's WifiNetwork.tooShort). */
const SHORTEST = 8;

/**
 * Wi-Fi: which network, the password, connect. The list is what the panel can see. Kiln's wizard sends it
 * over USB (Improv Serial); the panel's own page over its setup channel, reached on the panel's setup hotspot
 * (issue 197), where the join ends this page's connection, so the panel's screen gives the outcome.
 */
export function Wifi({ busy, steps, setup }: { busy: boolean; steps: WifiSteps; setup: Extract<Setup, { phase: 'wifi' }> }) {
  const t = useSetupT();
  const tx = useText();
  const the = steps.the ?? DEFAULT_PANEL;
  const nets: Network[] = setup.networks ?? [];
  const [pick, setPick] = useState('');
  const [other, setOther] = useState('');
  const [psk, setPsk] = useState('');
  // what Connect still needs: it goes as soon as somebody types or picks again
  const [missing, setMissing] = useState<'name' | 'password' | 'short'>();
  const nameId = useId();
  // a pick that a rescan no longer lists goes too: Connect must not send a network the panel can't see,
  // nor the dropped network's password to the one that replaces it
  useEffect(() => {
    const nets = setup.networks;
    if (!nets) return;
    if (!pick || (pick !== '\u0000other' && !nets.some((n) => n.ssid === pick))) {
      setPick(nets[0]?.ssid ?? '\u0000other');
      setPsk('');
      setMissing(undefined);
    }
  }, [setup.networks, pick]);
  const isOther = pick === '\u0000other';
  const chosen = nets.find((n) => n.ssid === pick);
  const secure = isOther || !!chosen?.secure;
  const connect = () => {
    const ssid = isOther ? other : pick;
    // A network from the list says that it has a password. One typed by hand may be open, or hidden and of any kind.
    const lacks = !ssid ? 'name' as const : isOther || !secure ? undefined : !psk ? 'password' as const : psk.length < SHORTEST ? 'short' as const : undefined;
    setMissing(lacks);
    if (!lacks) void steps.click('join', () => steps.joinWifi(ssid, secure ? psk : ''));
  };
  const j = setup.joining;

  // On the panel's own page the join closes the setup Wi-Fi, and this page's connection with it, within moments: no
  // step can follow, so the page says so once and stops (issue 460). The 45 s check can still turn it into an error.
  if (j && setup.over === 'lan' && j.step !== 'err') {
    return (
      <section className="card" aria-labelledby="h">
        {/* One polite region from "Sending…" on, so a screen reader hears the change to the last word (CodeRabbit on PR 470). */}
        <div role="status" aria-live="polite">
          <h1 id="h">{j.step === 'sent' ? t('wifi.lan.sending', { the }) : t('wifi.lan.sent', { the })}</h1>
          {setup.joinNote && <p className="lede">{tx(setup.joinNote)}</p>}
        </div>
      </section>
    );
  }
  if (j) {
    const order = ['sent', 'join', 'ok'] as const;
    const at = j.step === 'err' ? (j.unsent ? 0 : 1) : order.indexOf(j.step);
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{j.step === 'ok' ? t('wifi.join.connected', { ssid: j.ssid }) : j.step === 'err' ? t('wifi.join.failed', { ssid: j.ssid }) : t('wifi.join.joining', { ssid: j.ssid })}</h1>
        <Progress label={t('wifi.join.label', { ssid: j.ssid })} rows={rowsAt([
          { id: 'sent', label: setup.over === 'lan' ? t('wifi.join.send', { the }) : t('wifi.join.sendUsb', { the }) },
          { id: 'join', label: cap(t('wifi.join.joins', { the })), note: t('wifi.join.joinsNote') },
          { id: 'ok', label: t('wifi.join.check') },
        ], j.step === 'ok' ? 3 : at, j.step === 'err' ? 'bad' : 'now')} />
        {j.error && <Note tone="bad">{tx(j.error)}</Note>}
        {setup.joinNote && <p className="lede">{tx(setup.joinNote)}</p>}
        <Foot>
          {/* without touch the panel can't take Wi-Fi from its own screen: no skip to it */}
          {j.step === 'err' && steps.touch !== false ? <button type="button" className="btn ghost" disabled={busy} onClick={() => void steps.click('ha', () => steps.homeAssistant())}>{t('wifi.skip', { the })}</button> : <span />}
          {j.step === 'ok' && <button type="button" className="btn ember" disabled={busy} onClick={() => void steps.click('ha', () => steps.homeAssistant())}>{t('common.continue')}</button>}
          {j.step === 'err' && <button type="button" className="btn ember" disabled={busy} onClick={() => void steps.click('wifi', () => steps.wifi())}>{t('common.tryAgain')}</button>}
        </Foot>
      </section>
    );
  }
  if (setup.on && !setup.changing) {
    const { ssid, ip } = setup.on;
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{ssid ? t('wifi.join.connected', { ssid }) : t('wifi.on.title')}</h1>
        <p className="lede">{cap(t('wifi.on.body', { the, ip }))}</p>
        <Foot>
          <button type="button" className="btn ghost" disabled={busy} onClick={() => void steps.click('wifi-scan', () => steps.scanWifi())}>{t('wifi.on.another')}</button>
          <button type="button" className="btn ember" disabled={busy} onClick={() => void steps.click('ha', () => steps.homeAssistant())}>{t('common.continue')}</button>
        </Foot>
      </section>
    );
  }
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('wifi.title')}</h1>
      {setup.hint && <p className="lede">{tx(setup.hint)}</p>}
      {setup.networks === undefined && !setup.unreachable ? (
        <><p className="status" role="status">{tx(setup.status)}</p><div className="bar wait"><i /></div></>
      ) : setup.unreachable ? (
        <p className="status err" role="alert">{tx(setup.status)} {steps.touch !== false ? t('wifi.unreachable.onPanel', { the }) : t('wifi.unreachable.tryAgain')}</p>
      ) : (
        <>
          <RadioGroup.Root className="list" value={pick} onValueChange={(value) => { setPick(value); setPsk(''); setMissing(undefined); }} aria-label={t('wifi.networks')}>
            {nets.map((n) => (
              <RadioGroup.Item key={n.ssid} value={n.ssid} className="opt" title={`${n.rssi} dBm`}>
                <span className="rd" /><span className="t">{n.ssid}</span>{n.secure && <Lock />}<Signal rssi={n.rssi} />
              </RadioGroup.Item>
            ))}
            <RadioGroup.Item value={'\u0000other'} className="opt"><span className="rd" /><span className="t">{t('wifi.other')}</span></RadioGroup.Item>
          </RadioGroup.Root>
          <p className="small">{tx(setup.status)}</p>
          {isOther && (
            <div className="field">
              <span><label htmlFor={nameId}>{t('wifi.otherName')}</label></span>
              <input id={nameId} className="input" value={other} onChange={(e) => { setOther(e.target.value); setMissing(undefined); }} autoComplete="off"
                aria-invalid={missing === 'name'} aria-describedby={missing === 'name' ? `${nameId}-b` : undefined} />
              {missing === 'name' && <p id={`${nameId}-b`} className="status err" role="alert">{t('wifi.error.noNetwork')}</p>}
            </div>
          )}
          {secure && <Password key={pick} value={psk} onChange={(value) => { setPsk(value); setMissing(undefined); }} hint={isOther ? t('wifi.password.optional') : undefined}
            problem={missing === 'password' ? t('wifi.password.needed') : missing === 'short' ? t('wifi.password.short') : undefined} />}
        </>
      )}
      <Foot>
        {setup.on || steps.touch !== false ? (
          <button type="button" className="btn ghost" disabled={busy} onClick={() => void steps.click('ha', () => steps.homeAssistant())}>
            {setup.on ? (setup.on.ssid ? t('wifi.keep', { ssid: setup.on.ssid }) : t('wifi.keepIts')) : t('wifi.skip', { the })}
          </button>
        ) : <span />}
        {setup.unreachable
          ? <button type="button" className="btn ember" disabled={busy} onClick={() => void steps.click('wifi', () => steps.wifi())}>{t('common.tryAgain')}</button>
          : <button type="button" className="btn ember" disabled={!setup.networks || busy} onClick={connect}>{t('wifi.connect')}</button>}
      </Foot>
    </section>
  );
}

/** 6 · Home Assistant: the address it found, and sign-in on the panel's own page (no token in this browser). */
export function HomeAssistant({ busy, steps, setup }: StepProps<'ha'>) {
  const t = useSetupT();
  const tx = useText();
  const the = steps.the ?? DEFAULT_PANEL;
  const suggested = setup.ha.url || setup.ha.discovered || 'http://homeassistant.local:8123';
  // kept in the session as it is typed, so another set-up step and back doesn't lose it
  const [typed, setTyped] = useState<string | undefined>(() => steps.haAddress);
  const uses = setup.ha.url || setup.ha.discovered;
  const host = uses && validHaUrl(uses) ? new URL(uses).host : undefined;
  const url = typed ?? suggested; // follows what the panel finds until the person types
  const edit = (value: string) => { setTyped(value); steps.haAddress = value; };
  const message = setup.error ? madeFrom(setup.error) : undefined;
  const address = message?.key === 'ha.error.serverAddress' ? message.args?.address : undefined;
  const dashboards = setup.ha.dashboards;
  const showDashboard = setup.ha.signedIn && !!dashboards && dashboards.length > 1;
  const currentDashboard = setup.ha.dashboard ?? dashboards?.[0] ?? 'Default';
  const [pickedDashboard, setPickedDashboard] = useState<string | undefined>(undefined);
  if (setup.ha.signedIn && setup.ha.engine) return <Dashboard busy={busy} steps={steps} setup={setup} initial={setup.ha.engine} current={currentDashboard} />;
  const dashboard = pickedDashboard && dashboards?.includes(pickedDashboard) ? pickedDashboard : currentDashboard;
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{setup.ha.signedIn ? t('ha.signedIn.title') : t('ha.title')}</h1>
      {setup.ha.signedIn
        ? host && <p className="lede">{t('ha.signedIn.lede', { host })}</p>
        : <p className="lede">{setup.ha.discovered ? t('ha.found', { host: new URL(setup.ha.discovered).host }) : t('ha.notFound')}</p>}
      <label className="field"><span>{t('ha.address')}</span><input className="input" value={url} onChange={(e) => { edit(e.target.value); }} inputMode="url" autoComplete="off" /></label>
      {showDashboard && (
        <label className="field">
          <span>{t('ha.dashboard')}</span>
          <select className="select" value={dashboard} disabled={setup.busy || busy} onChange={(e) => setPickedDashboard(e.target.value)}>
            {dashboards.map((name) => <option key={name} value={name}>{name}</option>)}
          </select>
          <span className="small">{t('ha.dashboard.hint')}</span>
        </label>
      )}
      {setup.note && !setup.error && <p className="status" role="status">{tx(setup.note)}</p>}
      {setup.error && <p className="status err" role="alert">{typeof address === 'string'
        ? <span>{rich(t, 'ha.error.serverAddress', { address: <button type="button" className="link" onClick={() => { edit(address); }}>{address}</button> })}</span>
        : tx(setup.error)}</p>}
      {/* One way on: Sign in until the panel is signed in, Continue after. */}
      {setup.ha.signedIn ? (
        <Foot>
          <span />
          <button type="button" className="btn ember" disabled={setup.busy || busy} onClick={() => void steps.click('save-ha', () => steps.saveHa(url.trim(), showDashboard ? dashboard : undefined))}>{t('common.continue')}</button>
        </Foot>
      ) : (
        <Foot>
          <button type="button" className="btn ghost" disabled={setup.busy || busy} onClick={() => void steps.click('skip-ha', () => steps.skipHa(url.trim()))}>{steps.touch !== false ? t('ha.skip', { the }) : t('ha.skipLater')}</button>
          <button type="button" className="btn ember" disabled={setup.busy || setup.signingIn || busy} onClick={() => void steps.click('sign-in', () => steps.signIn(url.trim()))}>{t('ha.signIn')}</button>
        </Foot>
      )}
    </section>
  );
}

/**
 * A pane's icon: an SVG of 24 × 24 strokes in currentColor, from the page's `icons` (Kiln's: the pane catalog, each pane's
 * own icon.svg as glassworks.dev draws it). Never anything the device sent. The panel's own page has none: its bundle
 * goes into the shared app, which names no frame's pane (DeviceNamesTest).
 */
function PaneIcon({ svg }: { svg?: string }) {
  return svg ? <span className="ic" aria-hidden="true" dangerouslySetInnerHTML={{ __html: svg }} /> : null;
}

/**
 * Panes: what the device does, one switch per pane its app offers (the panel's own Panes step, its cards and words;
 * Kiln's sketch, docs/design/kiln: "Panes are switches"). Continue applies them; a pane that is on and has a step of its
 * own (the radio) comes next.
 */
export function Panes({ busy, steps, setup, icons }: StepProps<'panes'> & { icons?: (id: string) => string | undefined }) {
  // What the person set survives the screen going (pairing again on the panel's page): kept by the steps. Everything else is
  // as the app says, and only what's different from that is sent.
  const [set, setSet] = useState<PaneChanges>(() => steps.panesDraft ?? {});
  const on = (p: PaneCard) => set[p.id] ?? p.on;
  const flip = (p: PaneCard, to: boolean) => { const next = { ...set, [p.id]: to }; setSet(next); steps.panesDraft = next; };
  // What was refused is sent again, also where the panel already says so: it may have stored a switch that didn't work. Only
  // while the person still has it set here: a page that started over shows what the panel has, which nobody asked for.
  const send = setup.panes.filter((p) => on(p) !== p.on || (set[p.id] !== undefined && setup.refused?.[p.id] !== undefined));
  const t = useSetupT();
  const tx = useText();
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('panes.title', { the: steps.the ?? DEFAULT_PANEL })}</h1>
      <p className="lede">{t('panes.lede')}</p>
      <ul className="panes" aria-label={t('panes.label')}>
        {setup.panes.map((p) => (
          <li key={p.id}>
            <label className={on(p) ? 'pn on' : 'pn'}>
              <PaneIcon svg={icons?.(p.id)} />
              <span className="t"><span>{p.title}</span><small>{p.detail}</small></span>
              <input type="checkbox" role="switch" className="sw" checked={on(p)} disabled={setup.busy}
                onChange={(e) => { flip(p, e.target.checked); }} />
            </label>
          </li>
        ))}
      </ul>
      {setup.error && <p className="status err" role="alert">{tx(setup.error)}</p>}
      {setup.busy && <p className="status work" role="status">{t('panes.saving')}</p>}
      <Foot>
        <span />
        <button type="button" className="btn ember" disabled={setup.busy || busy}
          onClick={() => void steps.click('panes', () => steps.applyPanes(Object.fromEntries(send.map((p) => [p.id, on(p)]))))}>{t('common.continue')}</button>
      </Foot>
    </section>
  );
}

function RadioChoiceIcon({ kind }: { kind: 'join' | 'connect' | 'off' }) {
  // Exact LineIcon.kt paths (THREAD, PLUS, CLOCK) so the panel and Kiln share the same visual cue.
  return (
    <svg className={r.icon} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      {kind === 'join' && (
        <path d="M6 4.5a2.5 2.5 0 1 1 0 5a2.5 2.5 0 0 1 0 -5z M18 6.5a2.5 2.5 0 1 1 0 5a2.5 2.5 0 0 1 0 -5z M10 15.5a2.5 2.5 0 1 1 0 5a2.5 2.5 0 0 1 0 -5z M8.4 7.6l7.2 1M7 9.3l2.3 6.3M16.2 10.8L11.7 16" />
      )}
      {kind === 'connect' && <path d="M12 5v14M5 12h14" />}
      {kind === 'off' && <path d="M12 7v5l3.5 2M21 12a9 9 0 1 1 -18 0a9 9 0 0 1 18 0z" />}
    </svg>
  );
}

function RadioCheck() {
  return (
    <span className={r.check} aria-hidden="true">
      <RadioGroup.Indicator>
        <svg width="12" height="12" viewBox="0 0 16 16" fill="none">
          <path d="M3 8l3 3 7-7" stroke="currentColor" strokeLinecap="round" strokeLinejoin="round" strokeWidth="2.2" />
        </svg>
      </RadioGroup.Indicator>
    </span>
  );
}

type RadioCardKind = 'join' | 'connect' | 'off';
type RadioProtocol = 'zigbee' | 'thread';
type ActiveRadioMode = 'zigbee_router' | 'thread_router' | 'zigbee_tcp' | 'thread';

interface RadioCardSpec {
  id: RadioCardKind;
  modes?: { zigbee: ActiveRadioMode; thread: ActiveRadioMode };
}

/**
 * The three cards and the exact five panel mode ids behind them:
 *   join    + zigbee -> zigbee_router
 *   join    + thread -> thread_router
 *   connect + zigbee -> zigbee_tcp
 *   connect + thread -> thread
 *   off              -> off
 */
const RADIO_CARDS: readonly RadioCardSpec[] = [
  { id: 'join', modes: { zigbee: 'zigbee_router', thread: 'thread_router' } },
  { id: 'connect', modes: { zigbee: 'zigbee_tcp', thread: 'thread' } },
  { id: 'off' },
];

function cardCopy(t: ReturnType<typeof useSetupT>, id: RadioCardKind): [name: string, about: string] {
  switch (id) {
    case 'join': return [t('radio.choice.join'), t('radio.choice.join.about')];
    case 'connect': return [t('radio.choice.new'), t('radio.choice.new.about')];
    case 'off': return [t('radio.choice.off'), t('radio.choice.off.about')];
  }
}

function modeDetail(t: ReturnType<typeof useSetupT>, mode: ActiveRadioMode): string {
  switch (mode) {
    case 'zigbee_router': return t('radio.detail.zigbee_router');
    case 'thread_router': return t('radio.detail.thread_router');
    case 'zigbee_tcp': return t('radio.detail.zigbee_tcp');
    case 'thread': return t('radio.detail.thread');
  }
}

type RadioPick = { card?: RadioCardKind; protocol?: RadioProtocol };

/**
 * The cards' answer for the mode the panel is in. Empty when they have none (a mode this page doesn't know, or one the
 * panel no longer offers): nothing is chosen then, as any choice would change what the radio does.
 */
function panelPick(mode: string, offeredIds: ReadonlySet<string>): RadioPick {
  if (mode === 'off') return { card: 'off' };
  for (const { id, modes } of RADIO_CARDS) {
    const protocol = (['zigbee', 'thread'] as const).find((p) => modes?.[p] === mode);
    if (protocol && offeredIds.has(mode)) return { card: id, protocol };
  }
  return {};
}

function offeredProtocols(spec: RadioCardSpec, offeredIds: ReadonlySet<string>): RadioProtocol[] {
  if (!spec.modes) return [];
  const list: RadioProtocol[] = [];
  if (offeredIds.has(spec.modes.zigbee)) list.push('zigbee');
  if (offeredIds.has(spec.modes.thread)) list.push('thread');
  return list;
}

/** The radio pane's one choice: three cards, with Zigbee | Thread inside the two active ones. */
export function Radio({ busy, steps, setup }: StepProps<'radio'>) {
  const t = useSetupT();
  const tx = useText();
  const pickHintId = useId();
  const ids = useId();
  const offeredIds = new Set(setup.radio.options.map((o) => o.id));
  const cards = RADIO_CARDS.filter((c) => c.id === 'off' || offeredProtocols(c, offeredIds).length > 0);
  const now = panelPick(setup.radio.mode, offeredIds);
  // Without the radio's agent Not now is the one answer there is, whatever role the panel has stored.
  const [pick, setPick] = useState<RadioPick>(setup.radio.helper ? now : { card: 'off' });
  // Another pick after a failure is a fresh question: nothing is left to try again.
  const [fresh, setFresh] = useState(false);
  const failed = fresh || setup.busy || !setup.radio.helper ? undefined : setup.failed;

  const activeCard = cards.find((c) => c.id === pick.card);
  const resolvedMode = activeCard?.id === 'off' ? 'off' : pick.protocol && activeCard?.modes?.[pick.protocol];
  const needsProtocol = !!activeCard && !resolvedMode;
  const possible = setup.radio.helper || resolvedMode === 'off';

  const chooseCard = (next: string) => {
    const spec = cards.find((c) => c.id === next);
    if (!spec) return;
    setFresh(true);
    // Back on the card of the panel's own mode: its half is chosen again. Else two protocols wait for a pick, and one is the answer.
    if (spec.id === now.card) { setPick(now); return; }
    const protos = offeredProtocols(spec, offeredIds);
    setPick({ card: spec.id, protocol: protos.length === 1 ? protos[0] : undefined });
  };

  const error = fresh && setup.failed ? undefined : setup.error;
  // A raw status ("error …: cpcd socket missing") tells nobody what to do: it stands small under a sentence that does, for
  // whoever helps. Any other refusal is a sentence already.
  const raw = error && setup.failed && /^\s*error\b/.test(error) ? (setup.failed === 'off' ? t('radio.failed.off') : t('radio.failed.start')) : undefined;
  const said = error ?? (!setup.radio.helper || setup.busy ? setup.note : undefined);
  const ask = (mode: string) => { setFresh(false); void steps.click('radio', () => steps.applyRadio(mode)); };
  const goOn = () => {
    if (failed) ask(failed);
    // "Not now" asks nothing of the radio, whatever it does.
    else if (resolvedMode === 'off') void steps.click('radio', () => steps.answerRadio());
    else if (resolvedMode) ask(resolvedMode);
  };

  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('radio.title')}</h1>
      <p className="lede">{t('radio.lede')}</p>
      <RadioGroup.Root className={r.choices} value={activeCard?.id ?? ''} onValueChange={chooseCard} aria-label={t('radio.label')} disabled={setup.busy}>
        {cards.map((c) => {
          const selected = activeCard?.id === c.id;
          const disabled = !setup.radio.helper && c.id !== 'off';
          const protos = offeredProtocols(c, offeredIds);
          const single = protos.length === 1 ? protos[0] : undefined;
          const pickedMode = selected && pick.protocol ? c.modes?.[pick.protocol] : undefined;
          const id = `${ids}${c.id}`;
          const [title, about] = cardCopy(t, c.id);
          return (
            <div key={c.id} className={r.card} data-selected={selected ? '' : undefined} data-disabled={disabled || setup.busy ? '' : undefined}>
              <RadioGroup.Item
                value={c.id}
                className={r.cardBtn}
                disabled={disabled}
                aria-labelledby={`${id}-name`}
                aria-describedby={single && pickedMode ? `${id}-about ${id}-means` : `${id}-about`}
              >
                <RadioChoiceIcon kind={c.id} />
                <span className={r.copy}>
                  <span id={`${id}-name`} className={r.name}>{title}</span>
                  <span id={`${id}-about`} className={r.detail}>{about}</span>
                </span>
                <RadioCheck />
              </RadioGroup.Item>
              {selected && c.modes && (
                <div className={r.sub}>
                  {single ? (
                    <p id={`${id}-means`} className={r.only}>
                      {pickedMode
                        ? rich(t, 'radio.only', { protocol: <b>{t(`radio.protocol.${single}`)}</b> }, { detail: modeDetail(t, pickedMode) })
                        : <b>{t(`radio.protocol.${single}`)}</b>}
                    </p>
                  ) : (
                    <>
                      <RadioGroup.Root
                        className={r.halves}
                        value={pick.protocol ?? ''}
                        onValueChange={(v) => { setFresh(true); setPick({ card: c.id, protocol: v as RadioProtocol }); }}
                        aria-label={t('radio.protocol.label')}
                        aria-describedby={needsProtocol ? pickHintId : undefined}
                        disabled={setup.busy || disabled}
                      >
                        {protos.map((proto) => (
                          <RadioGroup.Item key={proto} value={proto} className={r.half} aria-describedby={pick.protocol === proto ? `${id}-means` : undefined}>
                            <span className={r.dot} aria-hidden="true"><RadioGroup.Indicator /></span>
                            <span>{t(`radio.protocol.${proto}`)}</span>
                          </RadioGroup.Item>
                        ))}
                      </RadioGroup.Root>
                      {pickedMode && <p id={`${id}-means`} className={r.subHint}>{modeDetail(t, pickedMode)}</p>}
                    </>
                  )}
                </div>
              )}
            </div>
          );
        })}
      </RadioGroup.Root>
      {/* always there, so a screen reader hears what comes into it; empty it takes no room */}
      <p className={`status ${error ? 'err ' : ''}${r.said}`} role="status">
        {raw ? <span><span className={r.plain}>{raw}</span><span className={r.exact}>{error}</span></span> : said && tx(said)}
      </p>
      <Foot>
        {failed && failed !== 'off' && <button type="button" className="btn ghost" disabled={busy} onClick={() => { ask('off'); }}>{t('radio.turnOff')}</button>}
        {needsProtocol && <span id={pickHintId} className="small foot-why">{t('radio.pickProtocol')}</span>}
        <button
          type="button"
          className="btn ember"
          disabled={setup.busy || busy || !possible || !(failed ?? resolvedMode)}
          aria-describedby={needsProtocol ? pickHintId : undefined}
          onClick={goOn}
        >
          {failed ? t('common.tryAgain') : activeCard?.id === 'off' ? t('common.finish') : t('common.continue')}
        </button>
      </Foot>
    </section>
  );
}

function Copy({ value }: { value: string }) {
  const t = useSetupT();
  const [said, setSaid] = useState<'copy' | 'copied' | 'manually'>('copy');
  return <button type="button" className="link" onClick={async () => {
    setSaid((await copy(value)) ? 'copied' : 'manually');
    setTimeout(() => setSaid('copy'), 1600);
  }}>{said === 'copied' ? t('radioPlan.copied') : said === 'manually' ? t('radioPlan.copyManually') : t('radioPlan.copy')}</button>;
}

function PlanStep({ st }: { st: RadioStep }) {
  const t = useSetupT();
  const tx = useText();
  return (
    <li style={{ display: 'grid', gap: 6, border: '1px solid var(--edge)', borderRadius: 14, padding: '12px 14px' }}>
      <b style={{ fontWeight: 500 }}>{tx(st.title)}</b>
      <span className="small" style={{ color: 'var(--muted)' }}>{tx(st.body)}</span>
      {st.kv && <dl className="kv">{st.kv.map(([k, v, copy]) => <span key={k} style={{ display: 'contents' }}><dt>{tx(k)}</dt><dd>{copy ? <><code>{v}</code><Copy value={v} /></> : tx(v)}</dd></span>)}</dl>}
      {st.link && (st.primary
        ? <a className="btn ember" style={{ justifySelf: 'start' }} href={st.link} target="_blank" rel="noopener">{tx(st.primary)}</a>
        : <a className="link" href={st.link} target="_blank" rel="noopener">{t('radioPlan.openInHa')}</a>)}
      {st.how && (
        <div className="how">
          <b>{tx(st.how.title)}</b>
          <span className="small">{tx(st.how.body)}</span>
          <a className="link" href={st.how.link} target="_blank" rel="noopener">{tx(st.how.linkText)}</a>
        </div>
      )}
    </li>
  );
}

export function RadioNext({ busy, steps, setup }: StepProps<'radio-next'>) {
  const t = useSetupT();
  const tx = useText();
  const { plan } = setup;
  const led = plan.steps.some((st) => st.primary);
  const [more, setMore] = useState(false);
  const list = { listStyle: 'none', margin: 0, padding: 0 } as const;
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{tx(plan.title)}</h1>
      <p className="lede">{tx(plan.lead)}</p>
      <ol className="next" style={list}>{plan.steps.map((st) => <PlanStep key={st.title} st={st} />)}</ol>
      {plan.more && (
        <Collapsible.Root open={more} onOpenChange={setMore} className="tech">
          <Collapsible.Trigger className="link" style={{ justifySelf: 'start' }}>{more ? t('radioPlan.lessHelp') : t('radioPlan.moreHelp')}</Collapsible.Trigger>
          <Collapsible.Content><ol className="next" style={list}>{plan.more.map((st) => <PlanStep key={st.title} st={st} />)}</ol></Collapsible.Content>
        </Collapsible.Root>
      )}
      <Foot><span /><button type="button" className={`btn ${led ? 'ghost' : 'ember'}`} disabled={busy} onClick={() => steps.finish()}>{t('common.finish')}</button></Foot>
    </section>
  );
}
