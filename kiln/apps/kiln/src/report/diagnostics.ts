// Both the preview and the route render these fixed sentences. Only a code crosses the wire.
// Never include log lines, exception messages, device properties, file paths or network details.
export const DIAGNOSTICS = {
  download: 'The image download failed before Kiln could verify the file.',
  mismatch: 'The file downloaded, failed verification and was discarded.',
  downloading: 'Kiln was downloading and checking the image.',
  verified: 'All image downloads passed verification.',
  imageWrite: 'Kiln stopped while writing the image.',
  firstBoot: 'Kiln stopped during the first startup.',
  restore: 'Kiln stopped while restoring the device.',
  connection: 'Kiln couldn’t connect to the device.',
  release: 'Kiln couldn’t load the release.',
  apkReady: 'The app download passed verification.',
  apkCopy: 'The last step Kiln reached was copying the app.',
  apkInstall: 'The last step Kiln reached was installing the app.',
  grants: 'The last step Kiln reached was setting app permissions.',
  launch: 'The last step Kiln reached was starting the app.',
  backup: 'The last step Kiln reached was backing up the panel.',
  patch: 'The last step Kiln reached was preparing the update.',
  flash: 'The last step Kiln reached was writing the update.',
  verify: 'The last step Kiln reached was verifying the update.',
  wifi: 'The panel couldn’t join Wi-Fi during setup.',
  setup: 'Kiln reached device setup.',
  done: 'Kiln reached the end of the wizard.',
} as const;

export type Diagnostic = keyof typeof DIAGNOSTICS;

export function isDiagnostic(value: unknown): value is Diagnostic {
  return typeof value === 'string' && Object.hasOwn(DIAGNOSTICS, value);
}
