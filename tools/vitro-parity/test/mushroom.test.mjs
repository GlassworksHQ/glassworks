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

test('a late first event after acknowledgement still supplies the title', (t) => {
  let now = 100;
  t.mock.method(performance, 'now', () => now);
  const rec = wsRecorder({ fake: true });
  const socket = rec.socket();
  const variables = { config: { type: 'custom:mushroom-title-card' }, user: 'Sam' };
  socket.sent({ id: 1, type: 'render_template', template: 'Hi {{ user }}', variables, strict: true });
  socket.received({ id: 1, type: 'result', success: true, result: null });
  now += 1500;
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
  socket.received({ id: 1, type: 'event', event: { result: 'Hi Sam' } });
  assert.deepEqual(pendingFirstEvents(rec.calls), []);
  assert.deepEqual(rec.calls[0].events, [{ result: 'Hi Sam' }]);
});

test('a silent strict render waits two seconds from acknowledgement unless it reports errors', (t) => {
  let now = 100;
  t.mock.method(performance, 'now', () => now);
  const rec = wsRecorder({ fake: true });
  const socket = rec.socket();
  const variables = { config: { type: 'custom:mushroom-title-card' } };
  const request = { type: 'render_template', template: '{{ area }}', variables, strict: true };
  socket.sent({ ...request, id: 1 });
  now += 3000;
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
  socket.received({ id: 1, type: 'result', success: true, result: null });
  now += 1999;
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
  now += 1;
  assert.deepEqual(pendingFirstEvents(rec.calls), []);
  assert.deepEqual(rec.calls, [{ request, result: null, events: [] }]);
  socket.sent({ ...request, id: 2, report_errors: true });
  socket.received({ id: 2, type: 'result', success: true, result: null });
  now += 3000;
  assert.deepEqual(pendingFirstEvents(rec.calls), ['render_template']);
});
