'use client';
// Kiln's provider: both namespaces, in the browser's language or the one picked here.
import type { ReactNode } from 'react';
import { loadFrameNames } from './frameNames';
import { I18nProvider } from './I18n';
import { loadKiln } from './kiln';
import { loadSetup } from './setup';

const loaders = { setup: loadSetup, kiln: loadKiln, names: loadFrameNames };

export function KilnI18n({ children }: { children: ReactNode }) {
  return <I18nProvider loaders={loaders}>{children}</I18nProvider>;
}
