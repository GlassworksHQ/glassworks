// The first start after an install: a session that just wrote a panel, and the devices plugged into this computer.
import { AdbAuthTimeout, type PanelShell } from '@glassworks/adb';
import { kilnFrame as frame } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { vi } from 'vitest';
import { registry } from '../../src/wizard/registry';
import { Session, type SessionDeps } from '../../src/wizard/session';
import { initial } from '../../src/wizard/state';

export const READS = /^(getprop |pm list packages$)/;

export interface Plugged { serial?: string; id?: string; booted?: boolean; /** how long opening it takes */ slow?: number; /** waits for "Allow USB debugging" on its screen */ locked?: boolean }
/** A device. `open`: connections to it now; closing any of them closes all, as a browser's one USBDevice does. `clash`: there were two. */
export interface Device extends Plugged { asked: string[]; open: number; epoch: number; clash?: boolean }
type Link = PanelShell & { of: Device; serial?: string };

export const device = (o: Plugged): Device => ({ id: frame.id, booted: true, ...o, asked: [], open: 0, epoch: 0 });

async function opened(d: Device, authMs?: number): Promise<Link> {
  // as Panel.connect: without a deadline, a device that waits for a tap is waited for without end
  if (d.locked) return new Promise((_, reject) => { if (authMs !== undefined) setTimeout(() => { reject(new AdbAuthTimeout()); }, authMs); });
  if (++d.open > 1) d.clash = true;
  const epoch = d.epoch;
  const ask = (what: string) => {
    if (epoch !== d.epoch) throw new DOMException('The device was disconnected.', 'NetworkError');
    d.asked.push(what);
  };
  if (d.slow) await new Promise<void>((r) => { setTimeout(() => { r(); }, d.slow); });
  return {
    of: d, serial: d.serial,
    run: async (cmd) => {
      ask(cmd);
      return { out: cmd === 'getprop ro.glassworks.frame.id' ? d.id ?? '' : cmd === 'getprop sys.boot_completed' && d.booted ? '1\n' : '', code: 0 };
    },
    push: async () => { ask('push'); },
    close: async () => { if (epoch === d.epoch) { d.epoch++; d.open = 0; } },
  };
}

/** What is plugged in and allowed in this browser, the first one first, and what the person picks from its list. */
export interface Usb { on: Device[]; pick?: Device; /** the browser's list is open and nobody picks */ leftOpen?: boolean; count?: () => Promise<number> }

/** The page, freshly loaded: this tab's session in the registry. */
export function page(usb: Usb): Session {
  const s = new Session({
    frame, recipe: frame.recipe, backups: {},
    asset: async () => new Uint8Array(4), hasAsset: async () => false,
    loadKey: async () => ({ publicKey: 'QAAA kiln@test' }), requestFel: () => new Promise(() => {}),
    devices: {
      knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}),
      knownAdb: async () => (usb.on[0] ? opened(usb.on[0], 15_000) : undefined),
      knownAdbCount: async () => (usb.count ? usb.count() : usb.on.length),
      requestAdb: async (_: unknown, o?: { after?: Promise<unknown>; authMs?: number }) => {
        if (usb.leftOpen) return new Promise(() => {});
        if (!usb.pick) throw new DOMException('No device selected.', 'NotFoundError');
        await o?.after?.catch(() => {});
        return opened(usb.pick, o?.authMs);
      },
    },
  } as unknown as SessionDeps, initial('install'));
  registry.set({ session: s, name: frame.name, frame, base: '/first-start' });
  return s;
}

/** A session whose panel was just written and restarts. `on`: what else is plugged in. */
export async function installed(o: { on?: Device[]; restarted?: string; count?: () => Promise<number>; counted?: boolean } = {}) {
  const usb: Usb = { on: o.on ?? [], count: o.count };
  const s = page(usb);
  const inside = s as unknown as { keyReady: Promise<never>; getFlow(k: never): unknown; waitForPanel(flow: unknown): Promise<void>; restarted?: string; panel?: Link };
  const flow = inside.getFlow(await inside.keyReady);
  inside.restarted = o.restarted;
  if (o.counted) s.store.dispatch({ type: 'start', flow: 'install', now: Date.now() }); // the install's own screen starts the count
  const wait = inside.waitForPanel(flow);
  return {
    s, usb, wait,
    get link() { return inside.panel; },
    get panel() { return inside.panel?.of; },
    pick: async (d: Device | undefined, ms = 3000) => { usb.pick = d; void s.asks.click(); await vi.advanceTimersByTimeAsync(ms); },
  };
}
