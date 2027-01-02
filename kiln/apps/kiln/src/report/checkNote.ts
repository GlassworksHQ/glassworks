// The note a version check's report carries (wizard/VersionCheck.tsx). A beta says that it is one, and of which change.
import type { VersionFacts } from '@glassworks/kiln-core';
import { kilnText as t } from '../i18n/kiln';
import { betaInfo } from './BetaReport';

export function checkNote({ text }: VersionFacts, beta = process.env.NEXT_PUBLIC_KILN_BETA ?? ''): string {
  const from = betaInfo(beta);
  return from ? `${t('versionCheck.fromBeta', { pr: from.pr })}\n${text}` : text;
}
