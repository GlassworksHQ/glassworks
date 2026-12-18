// An engine's result in the device run keeps what the fake's camera transports served (#2880, lib/camerarecord.mjs).
import test from 'node:test';
import assert from 'node:assert/strict';
import { cameraRecord } from '../lib/camerarecord.mjs';

test('a result keeps the fake\'s camera streams, and gains nothing on a screen without one', () => {
  assert.equal(cameraRecord({ mjpeg: [], hls: [], webrtc: [], mjpeg_sent: {}, hls_fetched: {}, webrtc_available: false }), null);
  assert.equal(cameraRecord(null), null);
  const hls = [{ token: 'clarity000001', camera: 'camera.clarity_hls_1', playlists: 3, segments: 0, idle_s: 0.4 }];
  assert.deepEqual(cameraRecord({ mjpeg: [], hls, webrtc: [], hls_fetched: { 'camera.clarity_hls_1': 3 } }), { hls, mjpeg: [], webrtc: [] });
});
