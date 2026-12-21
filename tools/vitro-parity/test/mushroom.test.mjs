import { test } from 'node:test';
import assert from 'node:assert/strict';
import { keepCall, pendingFirstEvents, wsRecorder } from '../lib/wsdata.mjs';

test('only fake Mushroom title and chip renders go into the recording', () => {
  const sub = { id: 1, type: 'render_template', template: '{{ user }}', variables: { user: 'Sam', config: { type: 'template' } } };
  const real = wsRecorder();
  real.socket().sent(sub);
  assert.deepEqual(real.calls, []);
  const rec = wsRecorder({ fake: true });
  const socket = rec.socket();
  socket.sent({ ...sub, id: 2, variables: { config: { type: 'custom:mushroom-template-card' } } });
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

test('strict titles and chips record the full request even without a card variable', () => {
  for (const type of ['template', 'custom:mushroom-title-card']) {
    const rec = wsRecorder({ fake: true });
    const request = { type: 'render_template', template: 'Hi {{ missing }}', variables: { config: { type } }, strict: true };
    rec.socket().sent({ id: 1, ...request });
    assert.deepEqual(rec.calls, [{ request, events: [] }]);
  }
});

test('a strict render waits for its first event however late it comes', () => {
  const rec = wsRecorder({ fake: true });
  const socket = rec.socket();
  const variables = { config: { type: 'custom:mushroom-title-card' }, user: 'Sam' };
  socket.sent({ id: 1, type: 'render_template', template: 'Hi {{ user }}', variables, strict: true });
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
  // The acknowledgement alone never means an empty field: a slow result would leave a reference without its text.
  socket.received({ id: 1, type: 'result', success: true, result: null });
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
  socket.received({ id: 1, type: 'event', event: { result: 'Hi Sam' } });
  assert.deepEqual(pendingFirstEvents(rec.calls), []);
  assert.deepEqual(rec.calls[0].events, [{ result: 'Hi Sam' }]);
});

test('a render the fake HA says has no event is complete, and its recording is a plain answer', () => {
  const rec = wsRecorder({ fake: true });
  const socket = rec.socket();
  const request = { type: 'render_template', template: '{{ area }}', variables: { config: { type: 'custom:mushroom-title-card' } }, strict: true };
  socket.sent({ id: 1, ...request });
  socket.received({ id: 1, type: 'result', success: true, result: null, no_event: true });
  assert.deepEqual(pendingFirstEvents(rec.calls), []);
  assert.deepEqual(rec.calls, [{ request, result: null, events: [] }]);
});
