// Turn a session into the evidence a bring-up needs. The layout follows
// docs/research/TEMPLATE.md, and private text and team notes are left out.
import { agentName, agentOf } from './names.mjs';
const impacts = { 'read-only': 'read-only', 'ram-only': 'changes device state', write: 'writes storage' };
const names = { adb: 'ADB', serial: 'Serial', fastboot: 'Fastboot', fel: 'FEL', rockusb: 'RockUSB' };
const day = (t) => new Date(t).toISOString().slice(0, 10);
const time = (t) => new Date(t).toISOString().slice(11, 16);
const size = (n) =>
  n < 1024 ? n + ' bytes' : n < 1048576 ? (n / 1024).toFixed(1) + ' KiB' : (n / 1048576).toFixed(2) + ' MiB';
const fence = (text) => {
  const marks = '`'.repeat(Math.max(3, ...[...String(text).matchAll(/`+/g)].map((m) => m[0].length + 1)));
  return marks + '\n' + String(text).trimEnd() + '\n' + marks;
};
const indent = (text) =>
  text
    .split('\n')
    .map((l) => (l ? '   ' + l : l))
    .join('\n');
const cell = (text) =>
  String(text ?? '')
    .replaceAll('|', '\\|')
    .replaceAll('\n', ' ');

// Join each request with its decision and result, in the order they were asked.
export function attempts(events) {
  const rows = new Map();
  for (const e of events) {
    // Permissions are part of running a session, not evidence about the device.
    if (e.type === 'request' && e.id && !['observers', 'device', 'archive'].includes(e.check))
      rows.set(e.id, { ...e, asked: e.at });
    if ((e.type === 'result' || e.type === 'shared') && e.requestId) {
      const row = rows.get(e.requestId);
      if (row) Object.assign(row, { done: e.at, status: e.status, output: e.output, answer: e.reason, saved: e.saved });
    }
  }
  return [...rows.values()];
}
// A completed step was seen to work. Anything interrupted or declined was not.
const evidence = (row) =>
  /unknown|error|not verified/i.test(row.status || '')
    ? 'inconclusive'
    : /declined|canceled/i.test(row.status || '') || !row.status
      ? 'untested'
      : 'verified';

export function markdown(room, events, { chat = false } = {}) {
  const rows = attempts(events);
  const latest = events.at(-1)?.at ?? Date.now();
  const moves = events.filter((e) => e.type === 'moved');
  // eslint-disable-next-line xss/no-mixed-html -- a Markdown draft with a <version> placeholder, never parsed as HTML
  const out = [
    '---',
    'topic: hardware',
    'evidence: ' + (rows.some((r) => r.commands && evidence(r) === 'verified') ? 'verified' : 'untested'),
    '---',
    '',
    // eslint-disable-next-line xss/no-mixed-html -- a Markdown heading in that draft, never parsed as HTML
    '# ' + room.frame.name + ': ' + (room.title || 'what this session was for'),
    '',
    // eslint-disable-next-line xss/no-mixed-html -- a Markdown status line in that draft, never parsed as HTML
    '**Status (' + day(latest) + '): partly working.** Replace this with what works now and what does not.',
    '',
    // eslint-disable-next-line xss/no-mixed-html -- a Markdown draft with a <version> placeholder, never parsed as HTML
    'Device: ' + room.frame.name + ', firmware <version>. Tools: Gather.',
    '',
    // Steps from before a move were run while the session was filed under something else.
    ...(moves.length
      ? [
          'Refiled during the session (UTC): ' +
            moves.map((e) => day(e.at) + ' ' + time(e.at) + ' ' + e.title + ' (before: ' + e.from + ')').join('; ') +
            '.',
          '',
        ]
      : []),
    '## Question',
    '',
    room.title || 'What we wanted to know or make work.',
    '',
    '## What we tried',
    '',
    'Drafted by Gather from the session on ' +
      // eslint-disable-next-line xss/no-mixed-html -- Markdown prose in that draft, never parsed as HTML
      day(room.created ?? latest) +
      ' (times in UTC). Output is filtered in the',
    'owner’s browser. Read every line for serials, addresses and network names before publishing.',
    '',
  ];
  rows.forEach((r, i) => {
    const facts = [day(r.asked), time(r.asked), names[r.transport], impacts[r.impact], evidence(r)].filter(Boolean);
    out.push(i + 1 + '. **' + (r.title || 'Request') + '** (' + facts.join(', ') + ')');
    if (r.reason) out.push(indent(r.reason));
    const shell = (r.commands ?? []).map((c) => '$ ' + c.replaceAll('\x03', 'Ctrl+C'));
    const text = [...shell, r.output ?? ''].join('\n').trim();
    if (text) out.push('', indent(fence(text)));
    out.push('', '   Outcome: ' + (r.status || 'not answered') + (r.answer ? '. ' + r.answer : '.'), '');
  });
  if (!rows.length) out.push('No steps were run in this session.', '');
  if (room.files?.length) {
    out.push('## Files', '', '| File | What it is | Size | SHA-256 |', '| --- | --- | --- | --- |');
    for (const f of room.files)
      out.push(
        '| ' +
          [f.name, f.target || (f.staged ? 'Staged for a step' : 'Shared'), size(f.size), f.sha && '`' + f.sha + '`']
            .map(cell)
            .join(' | ') +
          ' |',
      );
    out.push('', 'Gather deletes these when the session ends.', '');
  }
  if (room.links?.length) {
    out.push('## Linked work', '');
    for (const l of room.links) out.push('- #' + l.number + ' ' + (l.title || ''));
    out.push('');
  }
  if (chat) {
    const said = events.filter((e) => e.type === 'chat' && (e.channel ?? 'all') === 'all');
    out.push('## Conversation', '');
    for (const e of said)
      out.push(
        '- ' +
          time(e.at) +
          ' **' +
          (e.role === 'agent' ? 'Gather AI' : agentOf(e) ? agentName(agentOf(e)) + ' (AI)' : e.by || e.role) +
          ':** ' +
          e.text.replaceAll('\n', ' '),
      );
    out.push('');
  }
  out.push('## Result', '', 'The answer, next to its evidence above.', '');
  out.push('## Open questions', '', 'What is still unknown, and what the next test would be.', '');
  return out.join('\n');
}
