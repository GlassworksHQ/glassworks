'use client';
// Home entry gate: renders the Android phone/tablet landing page on Android devices (or ?demo=android* in dev/demo builds),
// and the desktop/browser device picker everywhere else.
import type { BrowserFacts } from '@glassworks/kiln-core';
import { useEffect, useRef, useState } from 'react';
import type { Release } from '../device/onDevice/model';
import { AndroidLanding } from './AndroidLanding';
import { Picker } from './Picker';

const DEMO_ON = process.env.NODE_ENV === 'development' || process.env.NEXT_PUBLIC_KILN_DEMO === '1';

const demoLoad = async (): Promise<Release> => ({
  state: 'out',
  tag: 'v1.0.0',
  version: '1.0.0',
  assets: ['glassworks-arm64-v8a-1.0.0.apk', 'glassworks-armeabi-v7a-1.0.0.apk'],
});

const demo32BitRead = async (): Promise<BrowserFacts> => ({
  userAgent: '',
  platform: '',
  hints: { platform: `${String.fromCharCode(65)}ndroid`, platformVersion: '8.1', bitness: '32' },
  maxTouchPoints: 10,
  screen: { width: 1280, height: 800, dpr: 1.5 },
});

const demoOldAndroidRead = async (): Promise<BrowserFacts> => ({
  userAgent: '',
  platform: '',
  hints: { platform: `${String.fromCharCode(65)}ndroid`, platformVersion: '5.1.1', bitness: '32' },
  maxTouchPoints: 5,
  screen: { width: 1280, height: 800, dpr: 1 },
});

export function HomeGate() {
  const [mode, setMode] = useState<'picker' | 'android' | 'android-demo' | 'android-got' | 'android-32bit' | 'android-old'>('picker');
  const focusPickerRef = useRef(false);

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
    if (demo === 'android-32bit') {
      setMode('android-32bit');
      return;
    }
    if (demo === 'android-old') {
      setMode('android-old');
      return;
    }
    if (params.get('picker') === '1') return;
    if (/Android/i.test(navigator.userAgent)) {
      setMode('android');
    }
  }, []);

  useEffect(() => {
    if (mode !== 'picker' || !focusPickerRef.current) return;
    focusPickerRef.current = false;
    const heading = document.getElementById('pick');
    if (!heading) return;
    if (!heading.hasAttribute('tabindex')) heading.setAttribute('tabindex', '-1');
    heading.focus();
  }, [mode]);

  if (mode === 'picker') return <Picker />;
  const isDemo = mode === 'android-demo' || mode === 'android-got' || mode === 'android-32bit' || mode === 'android-old';
  const readOverride = mode === 'android-32bit' ? demo32BitRead : mode === 'android-old' ? demoOldAndroidRead : undefined;
  return (
    <AndroidLanding
      onBrowseAll={() => {
        focusPickerRef.current = true;
        setMode('picker');
      }}
      initialGot={mode === 'android-got'}
      load={isDemo ? demoLoad : undefined}
      read={readOverride}
    />
  );
}
