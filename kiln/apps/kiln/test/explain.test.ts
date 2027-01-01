import { describe, expect, it } from 'vitest';
import { BackupRefused, PendingReset, StorageNotErased, WipeFailed, WipeRefused, WritesRefused } from '@glassworks/kiln-core';
import { explain } from '../src/wizard/explain';

describe('a failure, in words', () => {
  it.each([
    [new DOMException('No device selected.', 'NotFoundError'), 'Kiln can\'t see your panel'],
    [new Error('secure boot is enabled on this chip'), 'This panel only runs signed software'],
    [new Error('this does not look like an Aqara S1 Plus (product sunxi, boot 1, super 2). Nothing was changed.'), 'Kiln doesn\'t recognize this panel'],
    [new Error('two reads of boot differ: USB is unreliable here.'), 'The USB connection isn\'t steady'],
    [new Error('transferIn: the device was disconnected'), 'Your panel disconnected'],
    [new Error('magisk failed its SHA-256 check (got 00…): refusing to use it'), 'Kiln couldn\'t download a file'],
    // the app from its release (wizard/assets.ts): a download, never "disconnected" for the "stall" in "install"
    [new Error('Couldn\'t check for releases: the release server answered 502'), 'Kiln couldn\'t download a file'],
    [new Error('Couldn\'t download Glassworks 1.0.0 (the download proxy sent nothing for 30 s)'), 'Kiln couldn\'t download a file'],
    [new Error('Couldn\'t verify the release checksum for 1.0.0 (the download proxy answered 404)'), 'Kiln couldn\'t download a file'],
    [new Error('The downloaded file didn\'t match the published release, so Kiln discarded it'), 'Kiln couldn\'t download a file'],
    [new Error('There\'s no Glassworks release to install yet'), 'Glassworks isn\'t available to download yet'],
    // "install" has "stall" in it, and isn't a stalled transfer
    [new Error('the installer files are missing'), 'Kiln couldn\'t download a file'],
    [new Error('installing Glassworks failed: INSTALL_FAILED_INSUFFICIENT_STORAGE'), 'Kiln couldn\'t finish'],
    [new Error('transferOut stalled'), 'Your panel disconnected'],
    [new Error('The endpoint is stalled.'), 'Your panel disconnected'],
    [new Error('Check the cable, then try again. The connection ended during the install, so Kiln couldn\'t tell whether the app is on the device.'), 'Your panel disconnected'],
    [new Error('something odd'), 'Kiln couldn\'t finish'],
  ])('%s', (e, title) => {
    const f = explain(e, 2, 'none');
    expect(f.title).toBe(title);
    expect(f.body.startsWith('Don\'t worry, nothing was written to your panel.')).toBe(true);
    expect(f.wrote).toBe(false);
  });

  it('a stop after Kiln put its temporary loader back: the panel is as it was, never "written"', () => {
    const e = new Error('This boot image is unsupported: it has data after its last block that a repack would drop.');
    const f = explain(e, 2, 'putBack');
    expect(f.title).toBe('Kiln couldn\'t finish');
    expect(f.happened).toBe('Don\'t worry, Kiln undid the one change it made, so your panel is just as it was.');
    expect(f.wrote).toBe(false);
    // an earlier try that wrote still counts
    expect(explain(e, 2, 'putBack', false, 'written').happened).toBe('This try wrote nothing, though an earlier try did write to your panel.');
    expect(explain(e, 2, 'putBack', false, 'written').wrote).toBe(true);
  });

  it('a backup undo refuses (As it came from Aqara): the refusal, not "something went wrong"', () => {
    const why = 'this backup\'s splash is already ours, not the original: use the one from your first install';
    const f = explain(new BackupRefused(why), 2, 'none');
    expect(f.title).toBe('This backup can\'t undo the install');
    expect(f.body).toBe("Don't worry, nothing was written to your panel. Pick the backup made before Glassworks was installed on your panel's current firmware, or follow the manual restore guide.");
    expect(f.raw).toBe(why);
    expect(f.wrote).toBe(false);
    // after an earlier try changed the panel: still the refusal's way on, not "use Undo" with this backup again
    const after = explain(new BackupRefused(why), 2, 'none', false, 'written');
    expect(after.title).toBe('This backup can\'t undo the install');
    expect(after.body).toBe("This try wrote nothing, though an earlier try did write to your panel. Pick the backup made before Glassworks was installed on your panel's current firmware, or follow the manual restore guide.");
    expect(after.wrote).toBe(true); // the Undo screen is where another backup is picked
  });

  it.each([[undefined, /^Unplug your panel, and plug it in only when the page says so.*ask for help and include the technical log\.$/], ['flush', /^Another try would stop at the same place/]] as const)(
    'an install stopped by its last look before the first write (%s): nothing was written, and what to do', (why, fix) => {
      const e = new WritesRefused('RAM helper op "check-install" failed: err: not started', why);
      const f = explain(e, 2, 'none', false, undefined, 1, { check: 'writePlan' });
      expect(f.title).toBe('Kiln stopped before writing anything');
      expect(f.happened).toBe('Don\'t worry, nothing was written to your panel.');
      expect(f.fix).toMatch(fix);
      expect(f.wrote).toBe(false);
      // on a retry after a try that wrote, that one still counts, and the way on stays the same
      const after = explain(e, 2, 'none', false, 'written');
      expect(after.happened).toBe('This try wrote nothing, though an earlier try did write to your panel.');
      expect(after.title).toBe('Kiln stopped before the install was finished');
      expect(after.fix).toMatch(fix);
      expect(after.wrote).toBe(true);
      for (const earlier of ['apps', 'unknown'] as const) expect(explain(e, 2, 'none', false, earlier).title).toBe('Kiln stopped before the install was finished');
    });

  it.each([[undefined, /^Unplug your panel, and plug it in only when the page says so.*Then install again\..*ask for help and include the technical log\.$/], ['flush', /^Another try would stop at the same place.*ask for help and include the technical log\.$/i]] as const)(
    'an install refused before a later write (%s): what to do, and never that nothing was written', (why, fix) => {
      const e = new WritesRefused('The app storage wasn\'t emptied: err: not started', why, true);
      for (const [written, said] of [['maybe', /may/], ['verified', /^Part of the new software was written/]] as const) {
        const f = explain(e, 2, written, false, undefined, 1, { check: 'verify' });
        expect(f.title).toBe('Kiln stopped before the install was finished');
        expect(f.happened).toMatch(said);
        expect(f.fix).toMatch(fix);
        expect(f.wrote).toBe(true);
        expect(`${f.title} ${f.body}`).not.toMatch(/nothing|as it did before/i);
      }
    });

  it('Undo refused before its erase, on a retry after a try that wrote: it doesn\'t say that nothing changed', () => {
    const e = new StorageNotErased('err: not started: userdata is in use', false);
    expect(explain(e, 3, 'none').happened).toBe('This try changed nothing on your panel.');
    expect(explain(e, 3, 'none', false, 'written').happened).toBe('This try wrote nothing, though an earlier try did write to your panel.');
    // one that had begun says so, whatever came before it
    expect(explain(new StorageNotErased('the power went', true), 3, 'maybe', false, 'written').happened).toMatch(/^Kiln stopped while erasing the app storage\./);
  });

  it('after a verified write, says so and points to Undo, whatever the error', () => {
    const f = explain(new Error('transferIn: the device was disconnected'), 2, 'verified');
    expect(f.title).toBe('Your panel disconnected');
    expect(f.body).toBe('Part of the new software was written to your panel. Put your panel back in recovery mode and use Undo with your saved backup (in this browser or your backup ZIP).');
    expect(f.wrote).toBe(true);
    expect(f.tips[0]![0]).toMatch(/Recovery mode still works/);
  });

  it('during setup, the new software is already in place', () => {
    const f = explain(new Error('the panel did not finish starting up'), 3, 'verified', true);
    expect(f.body).toBe('The new software is already on your panel. Unplug your panel, plug it back in, and click Finish setting up.');
    expect(f.wrote).toBe(false);
  });

  it('a closed device list, with no earlier write: nothing was written', () => {
    const f = explain(new DOMException('No device selected.', 'NotFoundError'), 1, 'none');
    expect(f.body).toBe('Don\'t worry, nothing was written to your panel. Unplug your panel, repeat the recovery steps with a USB data cable, and check the one-time USB setup on Windows or Linux.');
    expect(f.wrote).toBe(false);
  });

  it('after an earlier try wrote, an attempt that wrote nothing says so, and keeps Undo', () => {
    const closed = explain(new DOMException('No device selected.', 'NotFoundError'), 1, 'none', false, 'written');
    expect(closed.title).toBe('Kiln can\'t see your panel');
    expect(closed.body).toBe('This try wrote nothing, though an earlier try did write to your panel. Unplug your panel, repeat the recovery steps with a USB data cable, and check the one-time USB setup on Windows or Linux. Then use Undo with your backup.');
    expect(closed.wrote).toBe(true);
    expect(closed.tips[0]![0]).toMatch(/Recovery mode still works/);
    const step2 = explain(new Error('transferIn: the device was disconnected'), 2, 'none', false, 'written');
    expect(step2.body).toBe('This try wrote nothing, though an earlier try did write to your panel. Put your panel back in recovery mode and use Undo with your saved backup (in this browser or your backup ZIP).');
    expect(step2.wrote).toBe(true);
    expect(explain(new Error('x'), 2, 'verified', false, 'written').body).toMatch(/^Part of the new software was written to your panel\./); // this attempt's write comes first
  });

  it('after the apps were given back (or partly), says so, not that software was written, and keeps Undo', () => {
    const f = explain(new DOMException('No device selected.', 'NotFoundError'), 1, 'none', false, 'apps');
    expect(f.body).toBe('This try wrote nothing, though your panel\'s apps were changed earlier. Unplug your panel, repeat the recovery steps with a USB data cable, and check the one-time USB setup on Windows or Linux. Then use Undo with your backup.');
    expect(f.wrote).toBe(true);
  });

  it.each(['clear-first', 'ask-first'] as const)('a waiting request (%s): what an earlier step changed is said too', (kind) => {
    const stop = new PendingReset(kind, 'boot-recovery', 'waiting');
    const alone = 'Kiln stopped before erasing anything. This try changed nothing on your panel.';
    const f = explain(stop, 3, 'none');
    expect(f.happened).toBe(alone);
    expect(f.wrote).toBe(false);
    const after = explain(stop, 3, 'none', false, 'apps');
    expect(after.happened).toBe(`This try wrote nothing, though your panel's apps were changed earlier. ${alone}`);
    expect(after.wrote).toBe(true);
  });

  it('on an installed panel (the setup step), an earlier write changes nothing: the new software is in place', () => {
    const f = explain(new Error('the panel did not finish starting up'), 3, 'none', true, 'written');
    expect(f.body).toBe('The new software is already on your panel. Unplug your panel, plug it back in, and click Finish setting up.');
    expect(f.wrote).toBe(false);
    expect(f.tips[0]![0]).toBe('Try another cable or USB port.');
  });

  it('keeps the raw message for More help, but not for a cancelled picker', () => {
    expect(explain(new Error('boom'), 2, 'none').raw).toBe('boom');
    expect(explain(new DOMException('No device selected.', 'NotFoundError'), 1, 'none').raw).toBe('');
  });

  it('after a write started but before it was verified, doesn\'t say nothing was written', () => {
    const f = explain(new Error('transferOut: the device was disconnected'), 2, 'maybe');
    expect(f.body).toBe('Part of the new software may have been written to your panel. Put your panel back in recovery mode and use Undo with your saved backup (in this browser or your backup ZIP).');
    expect(f.wrote).toBe(true);
    expect(f.tips[0]![0]).toMatch(/Recovery mode still works/);
  });

  it('on an installed panel, a cancelled picker is "nothing was picked", not recovery mode', () => {
    const f = explain(new DOMException('No device selected.', 'NotFoundError'), 3, 'verified', true);
    expect(f.title).toBe('Nothing was picked');
    expect(f.body).toBe('The new software is already on your panel. Click Try again, and pick your panel in the browser\'s list.');
    expect(f.body).not.toMatch(/recovery mode|board button/);
  });
});

describe('a failure during a write, through the session', () => {
  it('says the software may have been written once flashing began, before any write is verified', async () => {
    const [{ demoSession }, { demoFrame }] = await Promise.all([import('../src/wizard/demo'), import('./s1-frame')]);
    const s = demoSession(demoFrame, 'connect');
    s.store.dispatch({ type: 'start', flow: 'install', now: 0 });
    s.store.dispatch({ type: 'progress', p: { overall: 0.62, phase: 'flash', phasePct: 0.1, title: 'Turning off verified boot', sub: 'Writing vbmeta' } });
    (s as unknown as { fail(at: number, e: unknown): void }).fail(2, new Error('transferOut: the device was disconnected'));
    expect(s.store.state.wrote).toBe(false);
    expect(s.store.state.failure?.body).toMatch(/^Part of the new software may have been written to your panel\./);
    s.close();
  });
});

describe('the panel\'s history in a failure', () => {
  it('on an installed panel (set-up), an earlier write changes neither the words nor the way on', () => {
    const closed = new DOMException('No device selected.', 'NotFoundError');
    for (const at of [1, 3]) expect(explain(closed, at, 'none', true, 'written')).toEqual(explain(closed, at, 'none', true));
    const refused = new BackupRefused('this backup has no boot');
    expect(explain(refused, 3, 'none', true, 'written').body).toBe(explain(refused, 3, 'none', true).body);
  });

  it('when the tab can\'t remember earlier tries, it neither claims nothing was written nor sends to Undo', () => {
    const f = explain(new Error('transferIn: the device was disconnected'), 2, 'none', false, 'unknown');
    expect(f.body).toBe('This try wrote nothing. Kiln can\'t tell whether an earlier try in this browser tab changed your panel. Plug the cable straight into this computer (not a hub) or try another USB port, then try again.');
    expect(f.wrote).toBe(false);
  });

  it('undo\'s factory reset refused: why, and the way on is the other choice, not the same Undo again', () => {
    // after the give-back (apps changed earlier), and on a frame whose connect wrote a temporary loader
    for (const [written, earlier] of [['none', 'apps'], ['verified', undefined]] as const) {
      const f = explain(new WipeRefused('The panel already has a pending recovery command ("boot-recovery"), so Kiln stopped before scheduling a factory reset. Nothing was changed.'), 3, written, false, earlier);
      expect(f.title).toBe('Kiln can\'t factory-reset your panel right now');
      expect(f.happened).toBe('Kiln stopped before restoring anything.');
      expect(f.fix).toMatch(/^Run Undo again and choose Keep your settings\./);
    }
  });

  it('undo\'s factory reset not scheduled: the original software is back, and how to finish', () => {
    const f = explain(new WipeFailed('Your original software was restored, but Kiln couldn\'t schedule the factory reset (transfer error). Try again to finish resetting the panel.'), 3, 'verified');
    expect(f.title).toBe('The factory reset didn\'t get set up'); // not "disconnected", for the transfer error inside
    expect(f.happened).toBe('Your original software is back on your panel.');
    expect(f.fix).toBe('Run Undo again with the same option to finish, or factory-reset your panel from its own settings.');
  });
});
