import en from '../i18n/catalogs/kiln/en.json';

// Both the preview and the route render these fixed sentences. Only a code crosses the wire.
// Never include log lines, exception messages, device properties, file paths or network details.
export const DIAGNOSTICS = {
  download: en['problem.diagnostic.download'],
  mismatch: en['problem.diagnostic.mismatch'],
  downloading: en['problem.diagnostic.downloading'],
  verified: en['problem.diagnostic.verified'],
  imageWrite: en['problem.diagnostic.imageWrite'],
  firstBoot: en['problem.diagnostic.firstBoot'],
  restore: en['problem.diagnostic.restore'],
  restoreRestart: en['problem.diagnostic.restoreRestart'],
  connection: en['problem.diagnostic.connection'],
  release: en['problem.diagnostic.release'],
  apkReady: en['problem.diagnostic.apkReady'],
  apkCopy: en['problem.diagnostic.apkCopy'],
  apkInstall: en['problem.diagnostic.apkInstall'],
  grants: en['problem.diagnostic.grants'],
  launch: en['problem.diagnostic.launch'],
  backup: en['problem.diagnostic.backup'],
  patch: en['problem.diagnostic.patch'],
  flash: en['problem.diagnostic.flash'],
  verify: en['problem.diagnostic.verify'],
  wifi: en['problem.diagnostic.wifi'],
  setup: en['problem.diagnostic.setup'],
  done: en['problem.diagnostic.done'],
} as const;

export type Diagnostic = keyof typeof DIAGNOSTICS;

export function isDiagnostic(value: unknown): value is Diagnostic {
  return typeof value === 'string' && Object.hasOwn(DIAGNOSTICS, value);
}
