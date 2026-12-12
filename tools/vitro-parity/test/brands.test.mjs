import assert from 'node:assert/strict';
import test from 'node:test';
import { keepCall, wsRecorder } from '../lib/wsdata.mjs';

test('only the synthetic brands answer can reach a fake panel reference', () => {
  const rec = wsRecorder();
  const socket = rec.socket();
  const type = 'brands/access_token';
  const panel = { panel: '/history' };
  for (const token of ['unrelated', 'fixture']) {
    socket.sent({ type, id: 1, extra: 'unrelated' });
    socket.received({ type: 'result', id: 1, success: true, result: { token, extra: 'unrelated' } });
    socket.received({ type: 'event', id: 1, event: 'unrelated' });
  }
  assert.equal(JSON.stringify(rec.calls).includes('unrelated'), false);
  const kept = (fake, config) => rec.calls.filter((call) => keepCall(call, fake, config));
  assert.deepEqual(kept(false, panel), []);
  assert.deepEqual(kept(true, {}), []);
  assert.deepEqual(kept(true, panel), [{ request: { type }, result: { token: 'fixture' }, events: [] }]);
});
