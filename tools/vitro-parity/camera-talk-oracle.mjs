#!/usr/bin/env node
// HA's more-info-camera.ts at the pinned frontend, with the same events a WebRTC player sends.
// This exercises the real dialog without opening a microphone. Redirect stdout to camera-talk.json.
// With --badge, capture ha-camera-player's stream status button into camera-badge.json instead.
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
      if (process.argv.includes('--badge')) {
        const player = camera.locator('ha-camera-player');
        await player.locator('ha-camera-stream-badge').waitFor({ state: 'attached' });
        // 20261125.5 (#56270): the badge says whether the stream is live, and why not (unavailable, disconnected).
        for (const s of [{}, { type: 'web_rtc' }, { type: 'hls' }, { type: 'mjpeg' }, { type: 'hls', upgrading: 'web_rtc' },
          { unavailable: true }, { disconnected: 'home_assistant' }, { disconnected: 'stream_failed' }]) {
          const row = await player.evaluate(async (el, status) => {
            const badge = el.shadowRoot.querySelector('ha-camera-stream-badge');
            badge.status = status;
            await badge.updateComplete;
            await document.fonts.ready;
            const button = badge.shadowRoot.querySelector('button');
            const dot = button.querySelector('.dot');
            const box = button.getBoundingClientRect();
            const origin = el.getBoundingClientRect();
            const label = button.querySelector('.label').textContent.trim();
            // Its accessible name is the label (an aria-label where a build has one); aria-describedby adds what it does.
            const details = badge.shadowRoot.getElementById(button.getAttribute('aria-describedby') || '');
            return { label, aria: button.getAttribute('aria-label') ?? label, details: details?.textContent.trim() ?? null,
              color: getComputedStyle(dot).backgroundColor, width: box.width, height: box.height,
              x: box.x - origin.x, y: box.y - origin.y, size: parseFloat(getComputedStyle(button).fontSize),
              dot: dot.getBoundingClientRect().width, spinner: !!button.querySelector('ha-spinner') };
          }, { connecting: !s.type && !s.unavailable && !s.disconnected, type: null, ...s });
          assert.ok(row.aria && row.width > 0);
          cases.push({ dark, type: s.type ?? null, upgrading: s.upgrading, unavailable: s.unavailable, disconnected: s.disconnected, ...row });
        }
        await page.close();
        continue;
      }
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
