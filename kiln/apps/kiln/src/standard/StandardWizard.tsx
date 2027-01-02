'use client';
// The standard flow's page for a frame whose install ran on its own screens (a device frame's page): the same Uplight
// shell, rail, set-up screens, Done, error screen and "your turn" sheet as the wizard's (wizard/screens.tsx), on any
// frame's StandardSession. The routes are useRouteSync's, as the wizard's are: /<frame>/set-up, /set-up/wifi, …, /done.
import { useDisplayFrame } from '../i18n/frameNames';
import { usePathname, useRouter } from 'next/navigation';
import { useEffect, useMemo, useSyncExternalStore, type ReactNode } from 'react';
import { wizardDiagnostic } from '../report/sessionDiagnostic';
import { Shell, useBrowserChip } from '../components/Shell';
import { useInstallSupport } from '../components/browserSupport';
import { SetupReadingGuide } from '../components/ReadingGuide';
import { DevicePreviewStage, PanelStage, StackStage } from '../components/UplightStage';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { announce, benchOf } from '../wizard/Wizard';
import type { HomeActions } from '../wizard/Installed';
import type { Entry } from '../wizard/registry';
import { ROUTES, status } from '../wizard/routes';
import { Browser, Done, Failure, SetUp, Waiting, SamePanelScreen, WrongFrameScreen, YourTurn } from '../wizard/screens';
import { stackLevel, standardRail } from '../wizard/state';
import { useRouteSync } from '../wizard/useRouteSync';
import type { StandardSession } from './session';

/**
 * `before`: the rail's steps of the frame's install, all done here. `outcome`: what the install itself left to say on
 * Done (Home Assistant's key, the way back), under the standard flow's own lines. `home`: what finishes a home screen that
 * isn't Glassworks' yet.
 */
export function StandardWizard({ session, base, before, outcome, home }: { session: StandardSession; base: string; before: readonly string[]; outcome?: ReactNode; home?: HomeActions }) {
  const s = useSyncExternalStore(session.store.subscribe, session.store.get, session.store.get);
  const chip = useBrowserChip();
  const bench = benchOf(s);
  const f = useDisplayFrame(session.standard);
  const t = useKilnT();
  const tx = useText();
  useEffect(() => {
    document.title = s.ask ? t('wizard.title.ask', { name: f.name }) : t('wizard.title', { name: f.name });
  }, [s.ask, f, t]);
  const sp = { s, session, frame: f };
  const setupPath = `${base}/set-up`;
  const support = useInstallSupport(f.id, setupPath);
  const unsupported = chip?.kind === 'bad' || (support !== undefined && !support.canInstall);
  if (unsupported) {
    return <SetupReadingGuide frame={f} base={base} pathname={setupPath} support={support} />;
  }
  const wifiSsid = s.screen === 'setup' && s.setup.phase === 'wifi'
    ? (s.setup.joining
        ? (s.setup.joining.step === 'ok' ? s.setup.joining.ssid : undefined)
        : s.setup.on?.ssid)
    : undefined;
  const hasConfirmedErrorBackup = Boolean(
    s.failure?.backup &&
    !s.failure.backup.diagnostic &&
    s.backup &&
    !s.backup.checkpoint,
  );
  const stage = s.wrongFrame
    ? <DevicePreviewStage frameId={s.wrongFrame.id} dim off label={s.wrongFrame.name} />
    : s.screen === 'error'
    ? <StackStage lamp={{ off: true }} ember={[0, 0, 0]} aside={hasConfirmedErrorBackup ? 'kept' : 'none'} asideLabel={t('stage.yourBackup')} />
    : s.screen === 'done'
    ? <PanelStage frameId={f.id} awake lamp={{ height: 1, cool: true }} />
    : <PanelStage frameId={f.id} awake={false} subtitle={wifiSsid ? t('stage.connectedTo', { ssid: wifiSsid }) : undefined} lamp={{ height: 1 }} />;

  return (
    <Shell
      bench={bench}
      diagnostic={wizardDiagnostic(s)}
      steps={standardRail(s, before, f.steps)}
      level={stackLevel(s)}
      error={s.screen === 'error' || !!s.wrongFrame}
      chip={s.ask ? { kind: 'work', text: t('wizard.yourTurn') } : chip}
      stage={stage}
      href={status(s) === 'idle' ? (r) => base + ROUTES[r] : undefined}
    >
      {s.wrongFrame ? (
          <WrongFrameScreen
            detected={s.wrongFrame}
            expectedName={f.name}
            onSwitch={() => { session.close(); }}
            onDismiss={() => { session.dismissWrongFrame(); }}
            onHome={() => { session.dismissWrongFrame(); }}
          />
        )
        : s.samePanel ? <SamePanelScreen ask={s.samePanel} session={session} base={base} />
        : s.screen === 'setup' ? <SetUp {...sp} base={base} />
        : s.screen === 'done' ? <Done {...sp} home={home}>{outcome}</Done>
        : s.screen === 'error' ? <Failure s={s} session={session} />
        : <Waiting setup={{ phase: 'waiting', note: '' }} />}
      <YourTurn s={s} session={session} asks={{ connect: f.connect }} the={f.the} named={!!f.listed} />
      <p className="visually-hidden" aria-live="polite">{announce(t, tx, s, f.connect, undefined, f.silent, undefined, session.canUndo)}</p>
    </Shell>
  );
}

/** The standard flow on a frame's routes: its session's entry in the registry, kept in step with the address bar. */
export function StandardRoutes({ entry, renew, before, outcome, home }: { entry: Entry; renew: () => Entry; before: readonly string[]; outcome?: ReactNode; home?: HomeActions }) {
  const router = useRouter();
  const path = usePathname();
  const nav = useMemo(() => ({
    replace: (url: string) => router.replace(url, { scroll: false }),
    push: (url: string) => router.push(url, { scroll: false }),
  }), [router]);
  useRouteSync(entry, path, nav, renew);
  return <StandardWizard session={entry.session} base={entry.base} before={before} outcome={outcome} home={home} />;
}
