// The browser's list closed with nothing picked: every fake adb throws what the real one does, and every place that asks
// for a device says so in Kiln's words.
import { Panel } from '@glassworks/adb';
import { describe, expect, it, vi } from 'vitest';
import { nothingPicked } from '../src/device/adbAsk';
import { AskBridge } from '../src/wizard/flowUi';
import { explain } from '../src/wizard/explain';
import { initial, reduce, type Action } from '../src/wizard/state';
import { noPanel } from './closed-list';

vi.mock('@yume-chan/adb-daemon-webusb', () => ({
  // the library's own answer to a closed list: it swallows the browser's NotFoundError
  AdbDaemonWebUsbDeviceManager: { BROWSER: { requestDevice: async () => undefined, getDevices: async () => [] } },
  AdbDaemonWebUsbDevice: { DeviceBusyError: class extends Error {} },
}));

const unplugged = () => new DOMException('The device was disconnected.', 'NotFoundError');

describe('a closed list', () => {
  it('is what the fakes say it is', async () => {
    await expect(Panel.pick()).rejects.toEqual(noPanel());
    await expect(Panel.connect({} as never)).rejects.toThrow(noPanel().message);
  });

  it.each([
    ['adb\'s', noPanel()], ['the browser\'s', new DOMException('No device selected.', 'NotFoundError')],
  ])('is known by %s error; a device that went away isn\'t one', (_, e) => {
    expect(nothingPicked(e)).toBe(true);
    expect(nothingPicked(unplugged())).toBe(false);
    expect(nothingPicked(new Error('another error'))).toBe(false);
  });

  const asked = async (e: unknown) => {
    let s = initial();
    const asks = new AskBridge((a: Action) => { s = reduce(s, a); });
    void asks.open('adb', () => Promise.reject(e), new AbortController().signal);
    await asks.click();
    return s.ask;
  };

  it('in the sheet, says nothing was picked, in the page\'s words', async () => {
    expect(await asked(noPanel())).toMatchObject({ error: 'Nothing was picked. Click the button again to open the list.', notPicked: true });
  });

  it('a panel that went away meanwhile isn\'t "nothing picked", and isn\'t the browser\'s English', async () => {
    expect(await asked(unplugged())).toMatchObject({ error: 'The connection dropped. Your panel may still be restarting: give it a minute, then pick it again.', notPicked: false });
  });

  it.each([['a closed list\'s name', unplugged()], ['a lost transfer\'s', new DOMException('A transfer error has occurred.', 'NetworkError')]])('a panel that went away after the install, with %s: pick it again, no recovery mode and nothing to unplug', (_, e) => {
    const f = explain(e, 3, 'none', true);
    expect(f).toMatchObject({ title: 'Your panel disconnected', fix: 'The connection dropped. Your panel may still be restarting: give it a minute, then pick it again.' });
    expect(`${f.body} ${f.tips.join(' ')}`).not.toMatch(/recovery|unplug/i);
    expect(f.connectHelp).toBeUndefined();
  });

  it('a panel that went away before anything was written is no closed list either', () => {
    expect(explain(unplugged(), 1, 'none')).toMatchObject({ title: 'Your panel disconnected' });
  });

  it('on the error screen, after the install', () => {
    expect(explain(noPanel(), 3, 'none', true)).toMatchObject({ title: 'Nothing was picked', raw: '' });
  });
});
