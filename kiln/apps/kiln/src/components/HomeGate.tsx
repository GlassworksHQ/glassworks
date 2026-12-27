'use client';
// Home entry gate: renders the Android phone/tablet landing page on Android devices (or ?demo=android in dev/demo builds),
// and the desktop/browser device picker everywhere else — without modifying Picker.tsx.
import { useEffect, useState } from 'react';
import type { Release } from '../device/onDevice/model';
import { AndroidLanding } from './AndroidLanding';
import { Picker } from './Picker';

const DEMO_ON = process.env.NODE_ENV === 'development' || process.env.NEXT_PUBLIC_KILN_DEMO === '1';

const demoLoad = async (): Promise<Release> => ({
  state: 'out',
  tag: 'v1.0.0',
  version: '1.0.0',
  assets: ['glassworks-arm64-v8a-1.0.0.apk'],
});

export function HomeGate() {
  const [mode, setMode] = useState<'picker' | 'android' | 'android-demo' | 'android-got'>('picker');

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const demo = DEMO_ON ? params.get('demo') : null;
    if (demo === 'android') {
      setMode('android-demo');
      return;
    }
    if (demo === 'android-got') {
      setMode('android-got');
      return;
    }
    if (params.get('picker') === '1') return;
    if (/Android/i.test(navigator.userAgent)) {
      setMode('android');
    }
  }, []);

  if (mode === 'picker') return <Picker />;
  return (
    <AndroidLanding
      onBrowseAll={() => { setMode('picker'); }}
      initialGot={mode === 'android-got'}
      load={mode === 'android-demo' || mode === 'android-got' ? demoLoad : undefined}
    />
  );
}
