/**
 * What adb's `Panel` throws when the browser's list closes with nothing picked (packages/adb/src/panel.ts): its library
 * turns the browser's NotFoundError into "no device", and Panel into this. Fakes throw it too; closed-list.test.ts holds
 * them to it. Fastboot's and FEL's lists are the browser's own and throw its NotFoundError.
 */
export const noPanel = () => new Error('no panel selected');
