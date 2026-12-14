#!/usr/bin/env node
// HA 20261125.1 more-info-camera.ts, with the same events a WebRTC player sends.
// This exercises the real dialog without opening a microphone. Redirect stdout to camera-talk.json.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkCaptureEnv, launchForCapture } from './lib/browser.mjs';
import { startFake } from './lib/fake.mjs';

const root = fileURLToPath(new URL('../../', import.meta.url));
const entity = 'camera.front_door';
const fixture = { states: { [entity]: { state: 'idle', attributes: { friendly_name: 'Front door' } } } };
const cases = [];
const browser = await launchForCapture();
try {
  await checkCaptureEnv(browser);
  const fake = await startFake(root, join(root, 'engines/engine-vitro/src/test/parity'), {
    fixture, cards: [{ type: 'tile', entity }],
  });
  try {
    for (const dark of [false, true]) {
      const page = await browser.newPage({ colorScheme: dark ? 'dark' : 'light', reducedMotion: 'reduce', locale: 'en-US' });
      await page.addInitScript((origin) => {
        localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9,
          hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
      }, fake.origin);
      await page.goto(fake.origin + fake.path);
      await page.locator('hui-tile-card').first().waitFor();
      await page.evaluate((entityId) => document.querySelector('home-assistant').dispatchEvent(
        new CustomEvent('hass-more-info', { detail: { entityId }, bubbles: true, composed: true })), entity);
      const camera = page.locator('more-info-camera').first();
      await camera.locator('ha-camera-player').waitFor();
      for (const [width, height] of [[960, 800], [395, 800], [640, 360], [1280, 720]]) {
        await page.setViewportSize({ width, height });
        for (const state of ['off', 'connecting', 'on', 'denied', 'hls', 'unavailable']) {
          const row = await camera.evaluate(async (el, mode) => {
            const player = el.shadowRoot.querySelector('ha-camera-player');
            const emit = (name, detail) => player.dispatchEvent(new CustomEvent(name, { detail }));
            el.stateObj = { ...el.stateObj, state: mode === 'unavailable' ? 'unavailable' : 'idle' };
            await el.updateComplete;
            emit('camera-capabilities-changed', { capabilities: { two_way_audio: true } });
            emit('stream-type-changed', { type: mode === 'hls' ? 'hls' : 'web_rtc' });
            emit('microphone-changed', { state: ['unavailable', 'hls'].includes(mode) ? 'off' : mode });
            await el.updateComplete;
            const button = el.shadowRoot.querySelector('ha-button');
            await button.updateComplete;
            await document.fonts.ready;
            await new Promise(requestAnimationFrame);
            const box = button.getBoundingClientRect();
            const bar = el.shadowRoot.querySelector('.buttons').getBoundingClientRect();
            const icon = button.querySelector('[slot=start]');
            const indicator = icon.shadowRoot?.querySelector('.indicator');
            const stroke = indicator ? parseFloat(getComputedStyle(indicator).strokeWidth) : 0;
            const round = Math.round;
            return { label: button.textContent.trim(), disabled: button.disabled, accent: button.appearance === 'accent',
              waves: !!el.shadowRoot.querySelector('.microphone-waves'), spinner: icon.localName === 'ha-spinner',
              icon: round(icon.getBoundingClientRect().width), stroke, h: round(box.height), top: round(box.top - bar.top),
              end: round(bar.right - box.right), row: round(bar.height) };
          }, state);
          assert.ok(row.label && row.h > 0);
          cases.push({ dark, width, height, state, ...row });
        }
      }
      await page.close();
    }
  } finally { fake.stop(); }
} finally { await browser.close(); }
console.log('[\n' + cases.map((row) => '  ' + JSON.stringify(row)).join(',\n') + '\n]');
