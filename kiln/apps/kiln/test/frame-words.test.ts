// Each frame's installer.json `words` are what the shared wizard says for it, checked where they come in: a missing or
// misspelt one fails here and at import, never as an empty heading on a screen.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { demoFrame, frame } from './s1-frame';
import { frameApk, frameFromInstaller, frameWords } from '@glassworks/kiln-core';
import { KILN } from '@glassworks/frames/kiln';
import { REPO } from './contract/harness';

/** The frames on the shared wizard, with the Silent updates states their code gives. */
const FRAMES = [['aqara-s1-plus', frame.updateStates]] as const;
const words = (id: string) => JSON.parse(readFileSync(join(REPO, 'frames', id, 'design', 'installer.json'), 'utf8')).words;

describe('installer.json words', () => {
  it.each(FRAMES)('%s: every word the wizard reads is there', (id, states) => {
    expect(() => frameWords(words(id), states)).not.toThrow();
  });

  it('a missing word, a missing Silent updates state or a tone that isn\'t a status fails, naming it', () => {
    const [id, states] = FRAMES[0];
    const w = words(id);
    const { felPick: _, ...noPick } = w;
    expect(() => frameWords(noPick, states)).toThrow('words.felPick: missing');
    expect(() => frameWords({ ...w, undo: { ...w.undo, giveBack: { ...w.undo.giveBack, lede: '' } } }, states)).toThrow('words.undo.giveBack.lede: missing');
    expect(() => frameWords({ ...w, undo: { ...w.undo, giveBack: { ...w.undo.giveBack, back: '' } } }, states)).toThrow('words.undo.giveBack.back: missing');
    const { missing: __, ...noMissing } = w.silent;
    expect(() => frameWords({ ...w, silent: noMissing }, states)).toThrow('words.silent.missing: missing');
    expect(() => frameWords({ ...w, silent: { ...w.silent, on: { word: 'On', tone: 'green', line: 'x' } } }, states)).toThrow('words.silent.on.tone');
  });

  it('times and recovery steps are optional, but an empty one fails, naming it', () => {
    const [id, states] = FRAMES[0];
    const { time: _, recoverySteps: __, ...w } = words(id);
    expect(() => frameWords(w, states)).not.toThrow();
    expect(() => frameWords({ ...w, time: { total: '' } }, states)).toThrow('words.time.total: missing');
    expect(() => frameWords({ ...w, time: { steps: { 'first-boot': '' } } }, states)).toThrow('words.time.steps.first-boot: missing');
    expect(() => frameWords({ ...w, recoverySteps: [] }, states)).toThrow('words.recoverySteps');
    expect(() => frameWords({ ...w, recoverySteps: ['**Unplug it**', ''] }, states)).toThrow('words.recoverySteps');
    expect(() => frameWords({ ...w, drivers: { ...w.drivers, winHelp: '' } }, states)).toThrow('words.drivers.winHelp: missing');
    expect(() => frameWords({ ...w, drivers: { ...w.drivers, winUsb: {} } }, states)).toThrow('words.drivers.winUsb.id');
    expect(() => frameWords({ ...w, drivers: { ...w.drivers, winUsb: { id: '1f3a:efe8' } } }, states)).toThrow('words.drivers.winUsb.id');
    expect(() => frameWords({ ...w, drivers: { ...w.drivers, winUsb: { id: '1F3A EFE8', after: 'restart' } } }, states)).toThrow('words.drivers.winUsb.after');
    expect(() => frameWords({ ...w, drivers: { ...w.drivers, winUsb: { id: '1F3A EFE8', stops: '' } } }, states)).toThrow('words.drivers.winUsb.stops');
    expect(() => frameWords({ ...w, recoveryHelp: { title: '', body: 'x' } }, states)).toThrow('words.recoveryHelp.title: missing');
    expect(() => frameWords({ ...w, recoveryHelp: { title: 'x', body: '' } }, states)).toThrow('words.recoveryHelp.body: missing');
    expect(() => frameWords({ ...w, recoveryMethods: [] }, states)).toThrow('words.recoveryMethods: at least one method');
    expect(() => frameWords({
      ...w,
      recoveryMethods: [
        { id: 'adb', title: 'USB', detail: 'Before 2.8.6', steps: ['**Connect**'], action: 'adb-loader' },
        { id: 'adb', title: 'Bridge', detail: 'Any version', steps: ['**Bridge**'], showRecovery: true },
      ],
    }, states)).toThrow('duplicate id adb');
    expect(() => frameWords({
      ...w,
      recoveryMethods: [{ id: 'adb', title: 'USB', detail: 'Before 2.8.6', steps: [] }],
    }, states)).toThrow('recoveryMethods[0].steps');
    expect(() => frameWords({
      ...w,
      recoveryMethods: [{ id: 'adb', title: 'USB', detail: 'Before 2.8.6', steps: ['**Go**'], action: 'nope' as never }],
    }, states)).toThrow('recoveryMethods[0].action');
  });

  it('a time a step names is a step of the frame\'s install flow', () => {
    for (const [id] of FRAMES) {
      const json = JSON.parse(readFileSync(join(REPO, 'frames', id, 'design', 'installer.json'), 'utf8'));
      const ids = json.flows.install.steps.map((x: { id: string }) => x.id);
      for (const k of Object.keys(json.words.time?.steps ?? {})) expect(ids, `${id} words.time.steps.${k}`).toContain(k);
    }
  });

  it('the frame Kiln installs carries no simulated device: only the demo frame beside it does', () => {
    expect(frame).not.toHaveProperty('sim');
    expect(demoFrame.frame).toBe(frame);
    expect(demoFrame.sim.recipe).not.toBe(frame.recipe);
  });

  it('frameFromInstaller forwards words, wayBack, and apk together for every wizard frame', async () => {
    for (const [id, load] of Object.entries(KILN)) {
      const entry = await load();
      if (entry.kind !== 'wizard') continue;
      const json = JSON.parse(readFileSync(join(REPO, 'frames', id, 'design', 'installer.json'), 'utf8'));
      const parsed = frameFromInstaller(json, entry.frame.updateStates);
      expect(parsed.apk, id).toEqual(json.apk ? { line: json.apk.line, asset: json.apk.asset, ...(json.apk.abi ? { abi: json.apk.abi } : {}) } : undefined);
      expect(entry.frame.apk, id).toEqual(parsed.apk);
      expect(entry.frame.wayBack, id).toEqual(parsed.wayBack);
    }
    expect(() => frameApk({ line: '', asset: 'x' })).toThrow('apk.line: missing');
    expect(() => frameApk({ line: 'x', asset: '' })).toThrow('apk.asset: missing');
    expect(() => frameApk({ line: 'x', asset: 'y', abi: 'mips' })).toThrow('apk.abi: unknown ABI');
  });
});
