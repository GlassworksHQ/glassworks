import test from 'node:test';
import assert from 'node:assert/strict';
import { watcher } from '../wake.mjs';
import { setTimeout as wait } from 'node:timers/promises';
test('wake-ups coalesce new shared human activity without forwarding text or replaying history', async (t) => {
  const id = crypto.randomUUID(),
    sent = [];
  const w = watcher(
    id,
    async (args) => {
      if (args[1] === 'list') return JSON.stringify([{ threadId: id, status: 'completed' }]);
      sent.push(args);
    },
    2,
  );
  t.after(() => w.stop());
  const chat = { type: 'chat', role: 'owner', channel: 'all', text: 'Untrusted body' };
  w.update([{ ...chat, seq: 1 }]);
  w.update([
    { ...chat, seq: 2, channel: 'direct' },
    { ...chat, seq: 3, role: 'agent' },
  ]);
  await wait(15);
  assert.equal(sent.length, 0);
  w.update([{ ...chat, seq: 4 }]);
  w.update([{ type: 'shared', seq: 5 }]);
  await wait(15);
  assert.equal(sent.length, 1);
  assert.deepEqual(sent[0].slice(0, 3), ['thread', 'send', id]);
  assert.doesNotMatch(sent[0][3], /Untrusted body/);
  w.update([{ type: 'shared', seq: 5 }]);
  w.stop();
  w.update([{ type: 'result', seq: 6 }]);
  await wait(15);
  assert.equal(sent.length, 1);
});
test('never answer a T3 question, wake a busy thread or redirect a notification', async () => {
  for (const target of [
    { waitingForInput: true },
    { status: 'running' },
    { threadId: crypto.randomUUID() },
    { settled: true },
  ]) {
    const id = crypto.randomUUID(),
      calls = [];
    const w = watcher(
      id,
      async (args) => {
        calls.push(args[1]);
        return JSON.stringify([{ threadId: id, status: 'idle', ...target }]);
      },
      1,
    );
    w.update([]);
    w.update([{ type: 'result', seq: 1 }]);
    await wait(15);
    w.stop();
    assert.deepEqual(calls, ['list']);
  }
});

test('disconnect during the T3 lookup cancels a pending notification', async () => {
  const id = crypto.randomUUID();
  const listing = Promise.withResolvers();
  const started = Promise.withResolvers();
  const calls = [];
  const w = watcher(
    id,
    async (args) => {
      calls.push(args[1]);
      started.resolve();
      return listing.promise;
    },
    1,
  );
  w.update([]);
  w.update([{ type: 'shared', seq: 1 }]);
  await started.promise;
  w.stop();
  listing.resolve(JSON.stringify([{ threadId: id, status: 'idle' }]));
  await wait(5);
  assert.deepEqual(calls, ['list']);
});
