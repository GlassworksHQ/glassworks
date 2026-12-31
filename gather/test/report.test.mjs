import assert from 'node:assert/strict';
import { test } from 'node:test';
import { attempts, markdown } from '../worker/public/report.mjs';

const at = Date.UTC(2026, 11, 24, 10, 5);
const events = [
  { seq: 1, at, type: 'joined' },
  { seq: 2, at, type: 'chat', role: 'owner', channel: 'all', by: 'Sam', text: 'Hello' },
  { seq: 3, at, type: 'chat', role: 'owner', channel: 'direct', text: 'my private text' },
  { seq: 4, at, type: 'chat', role: 'maintainer', channel: 'notes', text: 'a team note' },
  {
    seq: 5,
    at,
    type: 'request',
    id: 'a',
    title: 'Stop autoboot',
    reason: 'Read the version.',
    transport: 'serial',
    impact: 'read-only',
    commands: ['\x03', 'version'],
  },
  { seq: 6, at, type: 'result', requestId: 'a', status: 'Device output', output: 'U-Boot 2022 ``` tricky' },
  {
    seq: 7,
    at,
    type: 'request',
    id: 'b',
    title: 'Write misc',
    transport: 'fastboot',
    impact: 'write',
    commands: ['x'],
  },
  { seq: 8, at, type: 'result', requestId: 'b', status: 'Unknown outcome' },
  { seq: 9, at, type: 'request', id: 'c', check: 'observers', title: 'Allow observers' },
  { seq: 10, at, type: 'result', requestId: 'c', status: 'Observers allowed' },
];
const room = {
  frame: { name: 'Smatek S8E' },
  title: 'First look',
  created: at,
  files: [{ name: 'a|b.bin', target: 'boot_a', size: 2048, sha: 'f'.repeat(64) }],
  links: [{ number: 2305, title: 'New devices' }],
};

test('a report pairs each step with what ran and what came back, and never overstates it', () => {
  const [first, second] = attempts(events);
  assert.equal(attempts(events).length, 2);
  assert.equal(first.output, 'U-Boot 2022 ``` tricky');
  assert.equal(second.status, 'Unknown outcome');
  const text = markdown(room, events);
  assert.match(text, /1\. \*\*Stop autoboot\*\* \(2026-12-24, 10:05, Serial, read-only, verified\)/);
  assert.match(text, /\$ Ctrl\+C\n {3}\$ version\n {3}U-Boot 2022/);
  assert.match(text, /2\. \*\*Write misc\*\* \(.*writes storage, inconclusive\)/);
  // Output with a fence of its own can't break out of the block.
  assert.match(text, /\n {3}````\n/);
  assert.match(text, /\| a\\\|b\.bin \| boot_a \| 2\.0 KiB \| `f{64}` \|/);
});
test('a report says when the session was filed under something else', () => {
  assert.doesNotMatch(markdown(room, events), /Refiled/);
  const move = { seq: 11, at: at + 60000, type: 'moved', title: 'Moved to Smatek S8E', from: 'Hallway panel' };
  assert.match(
    markdown(room, [...events, move]),
    /\nRefiled during the session \(UTC\): 2026-12-24 10:06 Moved to Smatek S8E \(before: Hallway panel\)\.\n/,
  );
});
test('a report names an agent as the agent, also when only its old name says so', () => {
  const chat = { type: 'chat', channel: 'all', role: 'maintainer', text: 'Done', at };
  const said = [
    { ...chat, seq: 11, by: 'robin' },
    { ...chat, seq: 12, by: 'robin (agent)', agentOf: 'robin' },
    { ...chat, seq: 13, by: 'alex (agent)' },
    { ...chat, seq: 14, role: 'owner', by: 'Sam (agent)' },
  ];
  const names = [...markdown(room, said, { chat: true }).matchAll(/\*\*(.*?):\*\* Done/g)].map((m) => m[1]);
  assert.deepEqual(names, ['robin', 'robin’s agent (AI)', 'alex’s agent (AI)', 'Sam (agent)']);
});
test('private text and team notes never reach a report, and the conversation only when asked', () => {
  for (const chat of [false, true]) {
    const text = markdown(room, events, { chat });
    assert.doesNotMatch(text, /private text|team note/);
    assert.equal(text.includes('**Sam:** Hello'), chat);
  }
});
