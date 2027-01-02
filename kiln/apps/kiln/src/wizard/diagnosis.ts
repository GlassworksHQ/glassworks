// Local only. The progress bar is for people watching the job, not evidence of which check failed.
// Neither the support connection nor the public issue form reads this record.
import { BootImageRefused, type BootRefusal } from '@glassworks/bootpatch/diagnostics';
import { FRAMES, INSTALLERS } from '@glassworks/frames/catalog';
import { AssetError, LayoutMismatch, StartupUnconfirmed, type InstallStop } from '@glassworks/kiln-core';
import en from '../i18n/catalogs/kiln/en.json';
import { kilnText as t } from '../i18n/kiln';

type Check = InstallStop['check'] | BootRefusal['kind'] | AssetError['check'] | 'startup'
  | 'connectStopped' | 'installStopped' | 'undoStopped' | 'setupStopped';
/** What the person sees on a panel that Kiln couldn't confirm. `starting`: Android's own words, "… is starting". */
export type StartupScreen = 'home' | 'starting' | 'logo' | 'blank';

export interface Diagnosis {
  check: Check;
  during?: InstallStop['check'];
  loader?: InstallStop['loader'];
  header?: { version: number; pageSize: number; region: 'afterBlocks' | 'beforeFooter' };
  asset?: string;
  status?: number;
}

/** A parser refusal is more specific than the recipe step that called it. It says nothing about the vendor's
 * firmware version, the cause of the extra bytes, or whether the image could safely be changed. */
export function diagnose(error: unknown, stop?: InstallStop): Diagnosis | undefined {
  const context = stop && { during: stop.check, loader: stop.loader };
  if (error instanceof StartupUnconfirmed) return { check: 'startup' };
  if (error instanceof LayoutMismatch) return { ...context, check: 'layout' };
  if (error instanceof AssetError) return { ...context, check: error.check, asset: error.asset, status: error.status };
  if (error instanceof BootImageRefused && (stop?.check === 'bootInspect' || stop?.check === 'bootPrepare')) {
    const reason = error.reason;
    const header = 'version' in reason ? { version: reason.version, pageSize: reason.pageSize, region: reason.region } : undefined;
    return { ...context, check: reason.kind, header };
  }
  return stop && { ...context, check: stop.check };
}

/** These refusals need an installer change or investigation. Repeating the same install would hit the same guard. */
export function needsReview({ check }: Diagnosis): boolean {
  return check === 'bootTail' || check === 'resourceTail' || check === 'missingLogo' || check === 'missingKernelLogo';
}

export function diagnosisAdvice(d: Diagnosis) {
  if (d.loader === 'unconfirmed') return { title: t('diagnosis.loader.title'), fix: t('explain.fix.undo') };
  switch (d.check) {
    case 'bootTail':
    case 'resourceTail':
      return { title: t('diagnosis.extra.title'), fix: t('diagnosis.extra.fix') };
    case 'missingLogo':
    case 'missingKernelLogo':
      return { title: t('diagnosis.logo.title'), fix: t('diagnosis.logo.fix') };
    case 'bootInspect':
      return { title: t('diagnosis.inspect.title'), fix: t('diagnosis.inspect.fix') };
    case 'bootPrepare':
      return { title: t('diagnosis.prepare.title'), fix: t('diagnosis.prepare.fix') };
    case 'backupSave':
      return { title: t('diagnosis.save.title'), fix: t('diagnosis.save.fix') };
    case 'backupVerify':
      return { title: t('diagnosis.verify.title'), fix: t('diagnosis.verify.fix') };
    case 'bootMismatch':
      return { title: t('diagnosis.mismatch.title'), fix: t('explain.unsteady.fix') };
    case 'assetMismatch':
      return { title: t('diagnosis.downloadCheck.title'), fix: t('diagnosis.downloadCheck.fix') };
    case 'noRelease':
      return { title: t('explain.noRelease.title'), fix: t('explain.noRelease.fix') };
    case 'appDownload':
    case 'assetDownload':
      if (d.status && Number.isInteger(d.status) && d.status >= 400 && d.status <= 599)
        return { title: t('explain.download.title'), fix: t('diagnosis.httpHelp', { status: d.status }) };
      return { title: t('explain.download.title'), fix: t('explain.download.fix') };
    case 'writePlan':
      return { title: t('diagnosis.plan.title'), fix: t('diagnosis.prepare.fix') };
    case 'startup':
      return { title: t('diagnosis.startup.title'), fix: t('diagnosis.startup.question') };
    case 'flash':
      return { title: t('explain.title.writing'), fix: t('explain.fix.undo') };
    case 'verify':
      return { title: t('diagnosis.readBack.title'), fix: t('explain.fix.undo') };
    case 'restart':
      return { title: t('diagnosis.restart.title'), fix: t('explain.fix.undo') };
    default:
      // Layout checks and reads can stop with specific connection or wrong-panel advice.
      return undefined;
  }
}

// Only these static sentences, known model ids and bounded parser fields can appear in the copyable text.
// Keep this independent of Failure.raw, the technical log, browser storage, user input and any backup metadata.
function checkText(check: Check) {
  const key = `diagnosis.check.${check}` as const satisfies keyof typeof en;
  return Object.hasOwn(en, key) ? t(`diagnosis.check.${check}`) : t('diagnosis.unknown');
}

/** The preview and clipboard use the same English text, like Kiln's other reports. */
export function diagnosisReport(frame: string, d: Diagnosis, screen?: StartupScreen) {
  const title = (Object.hasOwn(INSTALLERS, frame) && FRAMES.find((f) => f.id === frame)?.name) || t('diagnosis.product');
  const lines = [checkText(d.check)];
  if (d.check === 'assetDownload' || d.check === 'assetMismatch') {
    // Match the public recipe, never a URL, response text or name from a file picker.
    const flows = Object.hasOwn(INSTALLERS, frame) ? INSTALLERS[frame]?.flows : undefined;
    const asset = d.asset;
    const known = asset && (asset === 'manifest.json' ||
      Object.values(flows ?? {}).some((flow) => flow.steps.some((step) => step.downloads?.includes(asset))));
    if (asset && known) lines.push(t('diagnosis.asset', { asset }));
    if (d.status && Number.isInteger(d.status) && d.status >= 400 && d.status <= 599)
      lines.push(t('diagnosis.http', { status: d.status }));
  }
  if (d.during === 'bootInspect' || d.during === 'bootPrepare') {
    if (d.check !== d.during && needsReview(d)) lines.push(checkText(d.during));
    if (d.check === d.during || needsReview(d)) lines.push(t('diagnosis.readsMatch'));
  }
  if ((d.check === 'bootTail' || d.check === 'resourceTail') && d.header
    && [0, 1, 2].includes(d.header.version) && [2048, 4096, 8192, 16384].includes(d.header.pageSize)) {
    lines.push(t('diagnosis.header', d.header));
    if (d.header.region === 'afterBlocks') lines.push(t('diagnosis.afterBlocks'));
    if (d.header.region === 'beforeFooter') lines.push(t('diagnosis.beforeFooter'));
  }
  if (d.loader === 'restored') lines.push(t('diagnosis.restored'));
  if (d.loader === 'kept') lines.push(t('diagnosis.kept'));
  if (d.loader === 'unconfirmed') lines.push(t('diagnosis.unconfirmed'));
  if (d.check === 'startup' && screen) {
    if (screen === 'home') lines.push(t('diagnosis.observed.home'));
    if (screen === 'starting') lines.push(t('diagnosis.observed.starting'));
    if (screen === 'logo') lines.push(t('diagnosis.observed.logo'));
    if (screen === 'blank') lines.push(t('diagnosis.observed.blank'));
  }
  return { title, body: lines.join('\n') };
}
