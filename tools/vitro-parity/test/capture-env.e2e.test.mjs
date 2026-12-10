// The reference capture's browser, measured (lib/browser.mjs, #1869): launched as capture.mjs launches it, a box with
// HA's More Info `.content` scrollbar style gives its scrollbar no room, and "国" is a full 12 px at 12 px, so the
// check capture.mjs runs first passes. Needs Chromium and a CJK font (Ubuntu: fonts-noto-cjk), so it runs only with
// GW_VITRO_CAPTURE_ENV_E2E=1 (CI's Node step has no browser and skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { captureEnvProblems, checkCaptureEnv, launchForCapture, measureCaptureEnv } from '../lib/browser.mjs';

const run = process.env.GW_VITRO_CAPTURE_ENV_E2E === '1';
const skip = !run && 'GW_VITRO_CAPTURE_ENV_E2E=1 runs it';

test('the capture\'s browser draws as a panel: no scrollbar gutter, a CJK font', { skip }, async () => {
  const browser = await launchForCapture();
  try {
    const page = await browser.newPage();
    const env = await measureCaptureEnv(page);
    await page.close();
    assert.deepEqual(captureEnvProblems(env), [], JSON.stringify(env));
    await checkCaptureEnv(browser);
  } finally {
    await browser.close();
  }
});
