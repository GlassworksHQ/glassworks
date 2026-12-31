import { readFileSync } from 'node:fs';
import type { PanelShell } from '@glassworks/adb';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { READ_MS, ReadTimeout, SLOW_MS, isRead, limitReads } from '../src';

beforeEach(() => { vi.useFakeTimers(); });
afterEach(() => { vi.useRealTimers(); });

/** A device whose answers come when the test says. */
function device() {
  const sent: { cmd: string; signal?: AbortSignal; answer: (out: string) => void }[] = [];
  const p: PanelShell = {
    run: (cmd, signal) => new Promise((resolve) => { sent.push({ cmd, signal, answer: (out) => { resolve({ out, code: 0 }); } }); }),
    push: () => new Promise((resolve) => { sent.push({ cmd: 'push', answer: () => { resolve(); } }); }),
  };
  return { p, sent, cmds: () => sent.map((x) => x.cmd) };
}
const outcome = (w: Promise<unknown>) => { const o: { error?: unknown; value?: unknown } = {}; w.then((v) => { o.value = v; }, (e: unknown) => { o.error = e; }); return o; };

describe('which commands have a limit', () => {
  it.each(['getprop ro.hardware', 'dumpsys package dev.glassworks.play', 'dumpsys device_policy', 'pm path a.b', 'pm list packages -e a.b', 'settings get secure x', 'appops get a.b OP',
    'dumpsys activity activities', 'dumpsys wifi', 'pm list packages', 'pm list packages a.b', 'pm list packages -3 -e', 'pm list packages -e --user 0 a.b', 'pm list packages --user 0 a.b', 'settings get global stay_on_while_plugged_in',
    'cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME', 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME -p a.b',
    'am get-current-user', 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME'])('%s only reads', (c) => { expect(isRead(c)).toBe(true); });
  it.each(['pm install -r /x.apk', 'pm uninstall a.b', 'pm grant a.b C', 'pm disable-user --user 0 a.b', 'settings put secure x 1', 'settings delete secure x', 'appops set a.b OP allow', 'dpm set-active-admin a/b',
    'cmd package set-home-activity a/b', 'am start -n a/b', 'am force-stop a.b', 'setprop a b', 'something new',
    'getprop', 'getprop a b', 'getprop  a', 'dumpsys', 'dumpsys battery reset', 'dumpsys activity a b', 'pm', 'pm list', 'pm list users', 'pm list packages -e --user 10 a.b', 'pm list packages --user 0 -e a.b', 'pm list packages a.b c.d', 'pm list packages -f a.b',
    'pm enable --user 0 a.b', 'pm install-existing --user 0 a.b', 'pm path', 'pm path a.b c', 'settings get secure', 'settings get other x', 'settings reset secure x', 'appops reset a.b OP', 'am get-current-user x', 'cmd package resolve-activity', 'cmd package resolve-activity --brief',
    'cmd package compile --brief a', 'cmd package resolve-activity --brief a;reboot', ' getprop a', '',
    'getprop a; reboot', 'getprop a && pm uninstall b', 'dumpsys package a | sh', 'settings get secure x > /sdcard/y', 'pm path $(reboot)', 'getprop a\npm uninstall b'])('%s has none', (c) => { expect(isRead(c)).toBe(false); });
});

describe('limitReads', () => {
  it('ends a read after 30 seconds, closes its stream, and never takes its late answer for another command\'s', async () => {
    const d = device(), p = limitReads(d.p);
    const first = outcome(p.run('getprop a'));
    await vi.advanceTimersByTimeAsync(READ_MS - 1);
    expect(first).toEqual({});
    await vi.advanceTimersByTimeAsync(1);
    expect(first.error).toBeInstanceOf(ReadTimeout);
    expect(d.sent[0]!.signal!.aborted).toBe(true);
    const second = outcome(p.run('getprop b'));
    await vi.advanceTimersByTimeAsync(0);
    d.sent[0]!.answer('late a');
    await vi.advanceTimersByTimeAsync(0);
    expect(second).toEqual({});
    d.sent[1]!.answer('b');
    await vi.advanceTimersByTimeAsync(0);
    expect(second.value).toEqual({ out: 'b', code: 0 });
  });

  it('starts a read\'s time when it is sent: after the copy and the write before it', async () => {
    const d = device(), p = limitReads(d.p);
    void p.push('/x', new Uint8Array(1));
    void p.run('pm install -r /x');
    const read = outcome(p.run('getprop a'));
    await vi.advanceTimersByTimeAsync(10 * READ_MS);
    expect(d.cmds()).toEqual(['push', 'pm install -r /x']);
    d.sent[0]!.answer('');
    d.sent[1]!.answer('Success');
    await vi.advanceTimersByTimeAsync(READ_MS - 1);
    expect(d.cmds()).toContain('getprop a');
    expect(read).toEqual({});
    d.sent[2]!.answer('a');
    await vi.advanceTimersByTimeAsync(0);
    expect(read.value).toEqual({ out: 'a', code: 0 });
  });

  it('never ends a write, and says after three minutes that it still waits, until the answer is there', async () => {
    const d = device(), onSlow = vi.fn(), p = limitReads(d.p, { onSlow });
    const write = outcome(p.run('pm install -r /x'));
    await vi.advanceTimersByTimeAsync(SLOW_MS - 1);
    expect(onSlow).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(onSlow.mock.calls).toEqual([[true]]);
    await vi.advanceTimersByTimeAsync(24 * 3600_000);
    expect(write).toEqual({});
    expect(d.sent[0]!.signal).toBeUndefined();
    d.sent[0]!.answer('Success');
    await vi.advanceTimersByTimeAsync(0);
    expect(onSlow.mock.calls).toEqual([[true], [false]]);
    expect(write.value).toEqual({ out: 'Success', code: 0 });
  });

  it('leaves a caller\'s own signal alone, and limits a connection once', () => {
    const d = device(), p = limitReads(d.p), c = new AbortController();
    void p.run('getprop a', c.signal);
    expect(d.sent[0]!.signal).toBe(c.signal);
    expect(limitReads(p)).toBe(p);
  });
});

it('every command of the tablet recipes that looks like a read is known as one', () => {
  for (const f of ['generic-android/installer/src/recipe.ts', 'amazon-fire-tablet/installer/src/index.ts', 'apolosign-calendar/installer/src/index.ts']) {
    const src = readFileSync(new URL(`../../../../frames/${f}`, import.meta.url), 'utf8');
    const cmds = [...src.matchAll(/(?:run|try|quiet|prop)\((?:p, )?[`']([^`']+)[`']/g)].map((m) => m[1]!)
      .map((c) => c.replace(/\$\{HOME_INTENT\}/g, '-a a.b -c c.d').replace(/\$\{spec\.namespace\}/g, 'secure').replace(/\$\{[^}]+\}/g, 'x'));
    expect(cmds.length).toBeGreaterThan(5);
    const looks = cmds.filter((c) => /^(getprop|dumpsys|pm (path|list)|settings get|appops get|am get|cmd package (resolve|query))/.test(c));
    expect(looks.filter((c) => !isRead(c))).toEqual([]);
  }
});
