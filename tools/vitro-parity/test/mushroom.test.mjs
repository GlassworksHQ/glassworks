import { test } from 'node:test';
import assert from 'node:assert/strict';
import { keepCall, pendingFirstEvents, wsRecorder } from '../lib/wsdata.mjs';

test('only fake Mushroom title and chip renders with context go into the recording', () => {
  const sub = { id: 1, type: 'render_template', template: '{{ user }}', variables: { user: 'Sam', config: { type: 'template' } } };
  const real = wsRecorder();
  real.socket().sent(sub);
  assert.deepEqual(real.calls, []);
  const rec = wsRecorder({ fake: true });
  const socket = rec.socket();
  socket.sent({ ...sub, id: 2, template: '{{ username }}' });
  socket.sent({ ...sub, id: 3, variables: { user: 'Sam' } });
  socket.sent(sub);
  assert.equal(rec.calls.length, 1);
  assert.equal(keepCall(rec.calls[0], false, {}), false);
  assert.equal(keepCall(rec.calls[0], true, {}), true);
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
  socket.received({ id: 1, type: 'event', event: { result: 'Sam' } });
  assert.deepEqual(pendingFirstEvents(rec.calls), []);
  socket.sent({ ...sub, id: 4, template: '{{ config.title }}', variables: { config: { type: 'custom:mushroom-title-card' } } });
  assert.equal(rec.calls.length, 2);
});

test('a chip can use its entity as the default for the missing area', () => {
  const rec = wsRecorder({ fake: true });
  const variables = { entity: 'light.desk', config: { type: 'template' } };
  rec.socket().sent({ id: 1, type: 'render_template', template: '{{ area | default(entity) }}', variables });
  assert.equal(rec.calls.length, 1);
  assert.deepEqual(rec.calls[0].request.variables, variables);
});

test('an accepted strict Mushroom render may never send an event for an undefined variable', () => {
  const rec = wsRecorder({ fake: true });
  const socket = rec.socket();
  const variables = { config: { type: 'custom:mushroom-title-card' } };
  const request = { type: 'render_template', template: '{{ area }}', variables, strict: true };
  socket.sent({ ...request, id: 1 });
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
  socket.received({ id: 1, type: 'result', success: true, result: null });
  assert.deepEqual(pendingFirstEvents(rec.calls), []);
  assert.deepEqual(rec.calls[0].events, []);
  socket.sent({ ...request, id: 2, report_errors: true });
  socket.received({ id: 2, type: 'result', success: true, result: null });
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
});
