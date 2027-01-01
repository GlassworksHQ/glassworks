'use client';
// What goes on the device (issue 579): the choice between Glassworks and the community images, a community
// image's download, its warning, and both Done screens' way back. The approved round-three design
// (docs/design/kiln/community-images.md): Glassworks first and picked with no badge, the community
// images one quiet click away, who makes a community image on every one of its screens, and a failed
// download shown as Kiln's bug with Try again and Report this, never as a file to fetch by hand.
import { Outcome } from '../../components/Outcome';
import type { DeviceFrame, ImageRecipe } from '@glassworks/kiln-core';
import { fmtSize } from '@glassworks/kiln-core';
import { cap, useText } from '../../i18n/I18n';
import { kilnText as t, useKilnT } from '../../i18n/kiln';
import { rich } from '../../i18n/rich';
import * as RadioGroup from '@radix-ui/react-radio-group';
import type { FileCheck, ImageSession, ImageState } from '../imageSession';
import { ReportProblem } from '../../report/ProblemDialog';
import { browserLine, whereLine } from '../../report/problem';
import { TestOnly } from '../ReleaseApk';
import { Foot } from '../../components/Nav';
import { Usually } from '../../components/Kit';
import { StarOnGitHub } from '../../components/StarOnGitHub';
import { totalTime, word } from '../words';
import { choiceTruth } from '../../wizard/truth';
import c from './choice.module.css';

type P = { f: ImageSession; s: ImageState; d?: DeviceFrame };

/** Split a trade-off note at the end of its first sentence so the key truth leads in bold. */
function splitLeadSentence(text: string): [string, string] {
  const idx = text.indexOf('. ');
  if (idx < 0) return [text, ''];
  return [text.slice(0, idx + 1), text.slice(idx + 1)];
}

/** Display title on the choice card: concise mode titles for Glassworks' own options, recipe name for community images. */
function cardTitle(r: ImageRecipe, t: ReturnType<typeof useKilnT>): string {
  if (r.community) return r.name;
  return r.mode === 'in-place' ? t('choice.mode.inPlace') : t('choice.mode.replace');
}

const Out = ({ l }: { l: { name: string; href: string } }) => <a className="link" href={l.href} target="_blank" rel="noopener">{l.name}</a>;

/**
 * Who makes the image and where questions about it go: on every screen of a community install, above
 * the heading. It is the image's credit too (frame.json `credits`), so the screens carry no second one.
 */
export function Whose({ r }: { r: ImageRecipe }) {
  const t = useKilnT();
  return (
    <div className={c.whose}>
      <span className="pill soon">{t('choice.community')}</span>
      <span className="small">{rich(t, 'choice.whose', { name: <b className={c.fg}>{r.name}</b>, by: <Out l={r.by} />, project: <Out l={{ name: t('choice.whose.project'), href: r.project.href }} /> })}</span>
    </div>
  );
}

/**
 * Which release of the image goes on (recipe `release`): on the card and on the download screen, so the version is
 * plain before anything is written. Linked to the release on the download screen only: two cards on one release would
 * link the same address twice.
 */
export function ImageRelease({ r, link = false }: { r: ImageRecipe; link?: boolean }) {
  const t = useKilnT();
  if (!r.release) return null;
  const name = <code>{r.release.name}</code>;
  return <span className={c.release}>{rich(t, 'choice.release', { release: link ? <a className="link" href={r.release.href} target="_blank" rel="noopener">{name}</a> : name })}</span>;
}

/**
 * One image. The radio is the card's whole face (stretched over it), and the project's link sits above it, beside the
 * radio rather than inside it: a link inside a button is neither a valid control nor one a screen reader can reach.
 */
function Card({ d, r, picked, time }: { d: Pick<DeviceFrame, 'words'>; r: ImageRecipe; picked: boolean; time?: string }) {
  const t = useKilnT();
  const id = `image-${r.id}`;
  const truth = choiceTruth(r);
  const title = cardTitle(r, t);
  const summary = word(d, `choice.${r.id}.summary`) ?? r.summary;
  const rawTrade = word(d, `choice.${r.id}.trade`) ?? r.advice?.trade;
  const trade = rawTrade ? splitLeadSentence(rawTrade) : undefined;
  const licence = word(d, `choice.${r.id}.licence`) ?? r.licence;
  return (
    <div className={c.card} data-state={picked ? 'checked' : 'unchecked'}>
      <RadioGroup.Item value={r.id} className={c.pick} aria-labelledby={`${id}-name`} aria-describedby={[`${id}-sum`, trade && `${id}-trade`, time && `${id}-time`].filter(Boolean).join(' ')} />
      <span className={c.head}>
        <span className="rd" aria-hidden="true" />
        <b className={c.name} id={`${id}-name`}>{title}</b>
        {r.community && <span className={`pill ${c.badge}`}>{t('choice.community')}</span>}
        {!r.community && r.advice?.tag === 'recommended' && <span className={`pill ${c.rec}`}>{t('choice.recommended')}</span>}
      </span>
      <span className={c.summary} id={`${id}-sum`}>{summary}</span>
      {(time || trade) && (
        <div className={c.meta}>
          <Usually time={time} id={`${id}-time`} />
          {trade && (
            <span className={c.trade} id={`${id}-trade`}>
              <i className={`${c.dot} ${truth.keepsSystem ? '' : c.dotWarn}`} aria-hidden="true" />
              <span>
                <b>{trade[0]}</b>
                {trade[1]}
              </span>
            </span>
          )}
        </div>
      )}
      <div className={c.metaFoot}>
        <ImageRelease r={r} />
        <p className={c.facts}>
          <span>{t('choice.by', { name: r.by.name })}</span>
          {r.community && <span>{licence}</span>}
          {r.community && <span>{t('choice.support.community')}</span>}
          <span><a className={`link ${c.above}`} href={r.project.href} target="_blank" rel="noopener">{r.project.name}</a></span>
        </p>
      </div>
    </div>
  );
}

/** The page's first screen. Community images stay hidden until asked for; hiding them again goes back to Glassworks. */
export function Choose({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const r = f.recipe;
  const from = s.from ? f.recipeOf(s.from) : undefined;
  // the recommended way first, then the alternative, then the rest in the frame's order
  const rank = (x: ImageRecipe) => (x.advice?.tag === 'recommended' ? 0 : x.advice?.tag === 'alternative' ? 1 : 2);
  const shown = f.recipes.filter((x) => s.open || !x.community).map((x, i) => ({ x, i })).sort((a, b) => rank(a.x) - rank(b.x) || a.i - b.i).map(({ x }) => x);
  const others = f.recipes.filter((x) => x.community).length;
  return (
    <section className="card" aria-labelledby="h">
      <TestOnly f={f.frame} />
      <h2 id="h">{t('choice.title', { the: f.frame.the })}</h2>
      <p className="lede">{s.open ? t('choice.lede') : t('picker.lede')}</p>
      {from && (
        <p className={`small ${c.from}`} role="status">
          {t('choice.replaces', { name: r.name, from: from.name, the: f.frame.the })}
        </p>
      )}
      <RadioGroup.Root id="images" className={c.cards} value={r.id} onValueChange={(v) => { f.pick(v); }} aria-labelledby="h">
        {shown.map((x) => <Card key={x.id} d={d} r={x} picked={x.id === r.id} time={totalTime(d, x.id)} />)}
      </RadioGroup.Root>
      <div className={c.acts}>
        <button type="button" className="btn ember" onClick={() => { f.choose(); }}>{t('common.continue')}</button>
        {others > 0 && (
          <button type="button" className={c.quietLink} aria-expanded={s.open} aria-controls="images" onClick={() => { f.showCommunity(!s.open); }}>
            {s.open ? t('choice.hide') : t('choice.show', { count: others })}
          </button>
        )}
      </div>
      <div className={c.footRow}>
        <Foot back={{ href: '/' }} />
      </div>
    </section>
  );
}

// The suggested GitHub issue text stays English, just like the diagnostic the route adds.
function downloadProblem(file: FileCheck, name: string) {
  return file.state === 'bad'
    ? t('file.couldNotVerify', { file: file.name, name })
    : t('file.couldNotDownload', { file: file.name, name });
}

/** One file's progress, its check, or what went wrong, with the report a failure needs. */
export function FileRow({ f, file }: { f: ImageSession; file: FileCheck }) {
  const t = useKilnT();
  const pct = Math.floor(file.progress * 100);
  const failed = file.state === 'bad' || file.state === 'error';
  const before = f.state.files[f.state.files.indexOf(file) - 1];
  const started = f.state.files.some((x) => x.state !== 'waiting');
  return (
    <div className="well">
      <div className="grow">
        <span className={c.fileHead}><code>{file.name}</code><span className="small">{fmtSize(file.size)}</span></span>
        {file.state === 'downloading' && (
          <div className={c.progress} role="status">
            <span className="small">{t('file.downloading', { pct })}</span>
            <div className="bar" role="progressbar" aria-label={t('file.downloadingName', { name: file.name })} aria-valuemin={0} aria-valuemax={100} aria-valuenow={pct}><i style={{ width: `${Math.max(2, pct)}%` }} /></div>
          </div>
        )}
        {file.state === 'waiting' && <span className="small">{started && before && before.state !== 'ok' ? t('file.waiting', { name: before.name }) : t('file.ready')}</span>}
        {file.state === 'ok' && <span className="status ok">{t('file.verified')}</span>}
        {failed && (
          <span className="status err" role="alert">
            {/* the error itself goes to the technical log only, not on the screen (issue 672) */}
            {file.state === 'bad' ? t('file.bad') : t('file.failed')}
            {' '}{f.state.changed ? t('file.failed.earlier', { the: f.frame.the }) : t('file.failed.nothing', { the: f.frame.the })}
          </span>
        )}
        {failed && (
          <ReportProblem
            label={t('file.reportProblem')} demos={false}
            where={() => whereLine(document.title, 'Download', true)} browser={() => browserLine()}
            what={downloadProblem(file, f.recipe.name)}
            diagnostic={file.state === 'bad' ? 'mismatch' : 'download'}
          />
        )}
      </div>
    </div>
  );
}

/** The ember button of a download screen: download, Try again after a failure, Continue once every file checks out. */
export function DownloadButton({ f, s, label }: P & { label: string }) {
  const t = useKilnT();
  const idle = s.files.every((x) => x.state === 'waiting');
  const failed = s.files.some((x) => x.state === 'bad' || x.state === 'error');
  const busy = s.files.some((x) => x.state === 'downloading') || (!idle && !failed && s.files.some((x) => x.state === 'waiting'));
  if (idle) return <button type="button" className="btn ember" onClick={() => void f.download()}>{label}</button>;
  if (failed) return <button type="button" className="btn ember" onClick={() => void f.download()}>{t('common.tryAgain')}</button>;
  return <button type="button" className="btn ember" disabled={busy || !!f.blocked()} onClick={() => f.toFastboot()}>{busy ? t('file.downloadingButton') : t('common.continue')}</button>;
}

/**
 * A community image's download. Arriving by the image's link (`?image=<id>`) this is the page's first
 * screen: nothing starts until the click, and the switch to Glassworks sits in the foot.
 */
export function Download({ f, s }: P) {
  const t = useKilnT();
  const r = f.recipe;
  const idle = s.files.every((x) => x.state === 'waiting');
  return (
    <section className="card" aria-labelledby="h">
      <Whose r={r} />
      <h2 id="h">{idle ? t('download.title', { name: r.name, the: f.frame.the }) : t('download.downloading', { name: r.name })}</h2>
      <p className="lede">{t('download.lede')}</p>
      {s.files.map((x) => <FileRow key={x.name} f={f} file={x} />)}
      {r.steps.some((x) => x.do === 'wifi') && <WifiFields f={f} s={s} r={r} />}
      {r.release && <p className="small"><ImageRelease r={r} link /></p>}
      {r.vendor && <p className="small">{r.vendor}</p>}
      <Foot>
        <DownloadButton f={f} s={s} label={t('download.button', { name: r.name })} />
        <button type="button" className="btn ghost" onClick={() => { f.toGlassworks(); }}>{t('choice.glassworksInstead')}</button>
      </Foot>
    </section>
  );
}

/**
 * A community image whose recipe saves the Wi-Fi: an optional network, so it joins by itself after its
 * first start with nothing opened in its Settings. Empty: it goes on as published.
 */
function WifiFields({ f, s, r }: P & { r: ImageRecipe }) {
  const t = useKilnT();
  const tx = useText();
  const blocked = s.wifi.ssid || s.wifi.password ? f.blocked() : undefined;
  return (
    <div className="well">
      <div className="grow">
        <span className="small">{t('download.wifi.title')}</span>
        <span className="small">{cap(t('download.wifi.body', { the: f.frame.the, name: r.name }))}</span>
        <div className="fields">
          <label className="field"><span>{t('download.wifi.network')}</span>
            <input className="input" autoComplete="off" value={s.wifi.ssid} onChange={(e) => f.setWifi({ ssid: e.target.value })} />
          </label>
          <label className="field"><span>{t('download.wifi.password')}</span>
            <input className="input" type="password" autoComplete="off" value={s.wifi.password} onChange={(e) => f.setWifi({ password: e.target.value })} />
          </label>
        </div>
        {/* blocked is made in English (i18n/made.ts): a file still to download isn't this form's to say */}
        {blocked && !blocked.startsWith('Download') && <span className="status err" role="alert">{tx(blocked)}</span>}
      </div>
    </div>
  );
}

/** Kiln's checks and the wipe warning before a community image is written: its safety steps, as for Glassworks. */
export function ConfirmCommunity({ f, s, reversible, vendor = f.frame.words['community.ifVendor'] }: P & { reversible?: string; vendor?: string }) {
  const t = useKilnT();
  const tx = useText();
  const r = f.recipe;
  return (
    <section className="card" aria-labelledby="h">
      <Whose r={r} />
      <h2 id="h">{t('confirm.community.title', { the: f.frame.the })}</h2>
      <ol className="join">{s.fastboot!.checks.map((x) => <li key={x.what} className="done">{t('image.check', { what: tx(x.what), found: tx(x.found) })}</li>)}</ol>
      <p className="lede">
        {`${t('confirm.community.lede', { the: f.frame.the })} ${vendor}`}
      </p>
      {reversible && <p className="small">{reversible}.</p>}
      <label className="check"><input type="checkbox" checked={s.understood} onChange={(e) => f.understand(e.target.checked)} />{' '}{t('confirm.community.understand', { the: f.frame.the })}</label>
      <Foot>
        <button type="button" className="btn ghost" onClick={() => f.toGlassworks()}>{t('choice.glassworksInstead')}</button>
        <button type="button" className="btn ember" disabled={!s.understood} onClick={() => void f.flash()}>{t('confirm.community.install', { name: r.name })}</button>
      </Foot>
    </section>
  );
}

/** The way back, on both Done screens: the other image is one install away, on this same page. */
/** `then`: after the way back is taken (the standard flow's Done leaves for the install's first screen). */
export function WayBack({ f, other, then }: { f: ImageSession; other: ImageRecipe; then?: () => void }) {
  const t = useKilnT();
  const now = f.recipe;
  return (
    <div className="well">
      <div className="grow">
        <span className="small">{t('image.wayBack')}</span>
        <span>{now.community ? t('wayBack.replacesCommunity', { other: other.name, name: now.name }) : t('wayBack.replacesGlassworks', { other: other.name })}</span>
      </div>
      <button type="button" className="btn ghost" onClick={() => { f.wayBack(other.id); then?.(); }}>{other.community ? t('wayBack.installInstead', { name: other.name }) : t('wayBack.install', { name: other.name })}</button>
    </div>
  );
}

/** A community image's Done: Kiln's part is over; what's next is in its own project. */
export function DoneCommunity({ f, log }: { f: ImageSession; log: React.ReactNode }) {
  const t = useKilnT();
  const r = f.recipe;
  return (
    <section className="card" aria-labelledby="h">
      <Whose r={r} />
      <Outcome>{t('done.community.title', { name: r.name, the: f.frame.the })}</Outcome>
      <p className="lede">{f.state.communityWifi === 'on' ? cap(t('done.community.wifi', { the: f.frame.the })) : t('done.community.firstStart')}</p>
      {f.state.communityWifi === 'unconfirmed' && <p className="small" role="status">{t('done.community.unconfirmed', { name: r.name })}</p>}
      <div className="well">
        <div className="grow">
          <span className="small">{t('done.community.next', { name: r.name })}</span>
          <span>{r.next ? t('done.community.follow', { name: r.next.name }) : t('done.community.followProject')}</span>
        </div>
      </div>
      <WayBack f={f} other={f.recipes[0]!} />
      <StarOnGitHub />
      {log}
    </section>
  );
}
