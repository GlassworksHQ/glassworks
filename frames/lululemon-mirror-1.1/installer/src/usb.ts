// Browser WebSerial (A53_UART 115200) + WebUSB Fastboot RAM staging + WebUSB ADB InstallerLink
// for the lululemon Studio Mirror 1.1 (NXP i.MX8M Mini).
//
// Keeps boot0, boot1, boot_a, dtbo_a, vbmeta_a, and super byte-exact stock. Writes ONLY:
//   - boot_b (64 MiB), read back, verified byte-for-byte and flushed to the eMMC before touching uboot_env
//   - uboot_env (4 KiB at 0x400000 / LBA 0x2000), read back and verified byte-for-byte
//   - the first 4 MiB of userdata, zeroed, flushed and read back, so Android sets its app storage up fresh: by the install right after boot_b
//     (Glassworks starts Android with the software key store), and by Undo before anything else (eraseStorage)
import { Panel, loadOrCreateAdbKey, type PanelShell } from '@glassworks/adb';
import { isMagiskPatched } from '@glassworks/bootpatch';
import { Fastboot } from '@glassworks/fastboot';
import { Assets, SerialStopped, StorageNotErased, WritesRefused, stopWhy, toHex, type FrameUsb, type Heard, type InstallerLink } from '@glassworks/kiln-core';
import { BootEar } from './bootEar';
import {
  BOOT_A_LBA,
  DTBO_A_LBA,
  UBOOT_ENV_LBA,
  UBOOT_ENV_SECTORS,
  UBOOT_ENV_SIZE,
  VBMETA_A_LBA,
  parseBootHeader,
  parseMdHexDump,
  parseMmcPartStartLba,
  parseVbmetaInfo,
  planConcatenatedRamdiskBoot,
  type BootHeaderInfo,
  type VbmetaInfo,
} from './layout';
import { buildMirror11RamHelperArchive } from './ramhelper';
import { parseMmcPartNames, type Mirror11Loader } from './recipe';

// Minimal WebSerial ambient types (Chrome/Edge desktop) so tsconfig needs no extra @types package.
interface SerialPortLike {
  open(opts: { baudRate: number; dataBits?: number; stopBits?: number; parity?: string }): Promise<void>;
  setSignals?(opts: { dataTerminalReady?: boolean; requestToSend?: boolean }): Promise<void>;
  readable: ReadableStream<Uint8Array> | null;
  writable: WritableStream<Uint8Array> | null;
  close(): Promise<void>;
  addEventListener?(type: 'disconnect', on: () => void): void;
  removeEventListener?(type: 'disconnect', on: () => void): void;
}
interface NavigatorWithSerial {
  serial?: {
    requestPort(): Promise<SerialPortLike>;
  };
}

const NXP_FASTBOOT_FILTERS: USBDeviceFilter[] = [
  { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x03 },
];

/** How much of userdata Undo reads, keeps and erases: what the install empties too. */
const STORAGE_START = 4 * 1024 * 1024;
const ADB_STALL_MS = 30_000;
const ADB_CMD_MS = 15_000;

/** Confirmed error or timeout reported by the RAM helper (distinct from expected USB disconnects on reboot). */
class RamOpError extends Error {}

function hasFastbootInterface(d: USBDevice): boolean {
  return d.configurations?.some((cfg) =>
    cfg.interfaces.some((iface) =>
      iface.alternates.some((alt) =>
        alt.interfaceClass === 0xff && alt.interfaceSubclass === 0x42 && alt.interfaceProtocol === 0x03,
      ),
    ),
  ) ?? false;
}

const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

/** How long Kiln waits for the person to switch the Mirror on, through as many starts as it takes. */
const CATCH_MS = 10 * 60_000;
/** A Mirror that already waits at U-Boot answers well within this, before the page asks anyone to switch it on. */
const PROBE_MS = 600;
const ENTER_EVERY_MS = 150;
const ENTER_GAP_MS = 50;
/** Every Enter U-Boot took after the one that stopped it answers with a prompt of its own: they end before the first command. */
const SETTLE_MS = 200;
/** An Enter at a prompt that was there already runs the last command again, and a dump of 4 KB prints for about 2 s. */
const SETTLE_MAX_MS = 5000;

const nextTask = () => new Promise<void>((resolve) => {
  const { port1, port2 } = new MessageChannel();
  port1.onmessage = () => { port1.close(); resolve(); };
  port2.postMessage(0);
});

/** The few ms between two letters. A hidden tab's timers fire once a second at best, and a command has hundreds of letters. */
async function pace(ms: number): Promise<void> {
  if (typeof document === 'undefined' || !document.hidden) return sleep(ms);
  const end = performance.now() + ms;
  while (performance.now() < end) await nextTask();
}

const HEARS: Record<Heard, string> = {
  nothing: 'nothing yet', unreadable: 'unreadable bytes', talking: 'the Mirror is starting',
  started: 'the Mirror started past U-Boot', passed: 'the Mirror started past U-Boot again, although Kiln sent Enter',
};

export class WebSerialUbootLoader implements Mirror11Loader {
  log: (line: string) => void = () => {};
  heard?: (h: Heard | undefined) => void;
  private reader: ReadableStreamDefaultReader<Uint8Array> | null = null;
  private writer: WritableStreamDefaultWriter<Uint8Array> | null = null;
  private rxBuf = '';
  private reading = false;
  /** Counts what arrives, and wakes whoever waits for it: unlike a timer, that isn't slowed down in a hidden tab. */
  private arrived = 0;
  private wake?: () => void;
  private ear?: BootEar;
  private gone = false;
  private closing?: Promise<void>;
  private readonly onGone = () => { this.gone = true; this.wake?.(); };
  private cachedVbmeta: VbmetaInfo | null = null;
  private cachedBootHeader: BootHeaderInfo | null = null;
  private cachedLbas: { bootA: number; dtboA: number; vbmetaA: number } | null = null;

  constructor(private readonly port: SerialPortLike) {}

  /** `beforeOpen`: an earlier connection that is still closing, maybe of the same port. The browser's list comes first, inside the click. */
  static async request(beforeOpen?: () => Promise<void>): Promise<WebSerialUbootLoader> {
    const serial = (navigator as unknown as NavigatorWithSerial).serial;
    if (!serial) throw new Error('This browser has no WebSerial support (use desktop Chrome or Edge).');
    const port = await serial.requestPort();
    await beforeOpen?.();
    const loader = new WebSerialUbootLoader(port);
    await loader.open();
    return loader;
  }

  private async open(): Promise<void> {
    try {
      await this.port.open({ baudRate: 115200, dataBits: 8, stopBits: 1, parity: 'none' });
    } catch (e) {
      throw new SerialStopped('held', { cause: e });
    }
    try {
      try { await this.port.setSignals?.({ dataTerminalReady: false, requestToSend: false }); } catch {}
      if (!this.port.readable || !this.port.writable) throw new Error('Serial port streams unavailable');
      this.writer = this.port.writable.getWriter();
      this.reading = true;
    } catch (e) {
      await this.close();
      throw e;
    }
    this.port.addEventListener?.('disconnect', this.onGone);
    const dec = new TextDecoder();
    void (async () => {
      while (this.reading) {
        // after an error the browser gives a new stream at once; none means that the adapter is gone
        if (!this.port.readable) { this.onGone(); return; }
        const reader = this.port.readable.getReader();
        this.reader = reader;
        try {
          while (this.reading) {
            const { value, done }: { value?: Uint8Array; done: boolean } = await reader.read();
            if (done) break;
            if (!value) continue;
            this.ear?.add(value, Date.now());
            this.rxBuf += dec.decode(value, { stream: true });
            this.arrived++;
            this.wake?.();
          }
        } catch (e) {
          // Power-up glitches (buffer overrun, framing error) end the stream: read on from a new one, without a timer's wait.
          this.ear?.error((e as { name?: string } | null)?.name, Date.now());
        } finally {
          try { reader.releaseLock(); } catch {}
          if (this.reader === reader) this.reader = null;
        }
        await nextTask();
      }
    })();
  }

  private async writePaced(text: string, paceMs = 5): Promise<void> {
    if (!this.writer) throw new Error('Serial port is closed');
    const bytes = new TextEncoder().encode(text);
    for (let i = 0; i < bytes.length; i++) {
      try { await this.writer.write(bytes.subarray(i, i + 1)); } catch (e) {
        this.check();
        throw new SerialStopped('gone', { cause: e });
      }
      if (paceMs > 0) await pace(paceMs);
    }
  }

  /** Throws once the port is closed or the adapter is gone: nothing more will arrive. */
  private check(): void {
    if (this.closing) throw new Error('Serial port is closed');
    if (this.gone) throw new SerialStopped('gone');
  }

  /** Until something arrives after the `seen`th time, or `ms` are over. */
  private async more(seen: number, ms: number): Promise<void> {
    if (this.arrived === seen && !this.gone && !this.closing) {
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, ms);
        this.wake = () => { clearTimeout(timer); resolve(); };
      });
      this.wake = undefined;
    }
    this.check();
  }

  private async waitPrompt(prompt: string, timeoutMs: number): Promise<string> {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const seen = this.arrived;
      if (!prompt || this.rxBuf.includes(prompt)) {
        const out = this.rxBuf;
        this.rxBuf = '';
        return out;
      }
      const left = deadline - Date.now();
      if (left <= 0) break;
      await this.more(seen, left);
    }
    throw new Error(`Timed out after ${timeoutMs} ms waiting for "${prompt}". Make sure the Mirror is powered on and at u-boot=>.`);
  }

  /**
   * Waits at the serial console until the Mirror is at `u-boot=>`, through as many starts as it takes, and says meanwhile
   * what it hears. U-Boot stops for any key that came in by the end of its 2 seconds, also one from before they began. So
   * everything that arrives is answered with Enter, which a hidden tab's slow timers can't delay; the timer is for a
   * Mirror that already waits silently. Only Enter is ever sent here.
   */
  private async ensurePrompt(): Promise<void> {
    this.rxBuf = '';
    const ear = this.ear = new BootEar();
    const from = Date.now();
    let entered = -Infinity;
    let said: Heard | undefined;
    try {
      while (!this.rxBuf.includes('u-boot=>')) {
        const now = Date.now();
        ear.tick(now);
        // not in the middle of a start: that is over, or went past (`tick`), within seconds
        if (now - from >= CATCH_MS && ear.heard !== 'talking') throw new SerialStopped(stopWhy(ear.heard));
        if (now - from >= PROBE_MS && ear.heard !== said) {
          said = ear.heard;
          this.log(`Waiting for u-boot=> (switch the Mirror on). Serial console: ${HEARS[said]} (${ear.bytes} bytes, ${ear.starts} starts)`);
          this.heard?.(said);
        }
        if (this.rxBuf.length > 4096) this.rxBuf = this.rxBuf.slice(-64);
        const seen = this.arrived;
        if (now - entered >= ENTER_GAP_MS) {
          entered = now;
          await this.writePaced('\r', 0);
        }
        await this.more(seen, ENTER_EVERY_MS);
      }
      const settled = Date.now() + SETTLE_MAX_MS;
      for (let seen = -1; seen !== this.arrived && Date.now() < settled;) {
        seen = this.arrived;
        await this.more(seen, SETTLE_MS);
      }
      this.rxBuf = '';
      if (said) this.log(`Caught u-boot=> (${ear.starts} starts)`);
    } finally {
      this.ear = undefined;
      if (said) this.heard?.(undefined);
    }
  }

  private async cmd(line: string, timeoutMs = 20_000, wait = 'u-boot=>'): Promise<string> {
    this.rxBuf = '';
    const isCtrlC = line === '\x03';
    await this.writePaced(isCtrlC ? '\x03' : `${line}\r`, 5);
    const out = await this.waitPrompt(wait, timeoutMs);
    if (isCtrlC) {
      await sleep(150);
      this.rxBuf = '';
    }
    return out;
  }

  async inspectUboot(): Promise<{ partitions: string[]; envHex: string }> {
    await this.ensurePrompt();
    await this.cmd('mmc dev 2');
    const partOut = await this.cmd('mmc part');
    const bootALba = parseMmcPartStartLba(partOut, 'boot_a') ?? BOOT_A_LBA;
    const dtboALba = parseMmcPartStartLba(partOut, 'dtbo_a') ?? DTBO_A_LBA;
    const vbmetaALba = parseMmcPartStartLba(partOut, 'vbmeta_a') ?? VBMETA_A_LBA;
    this.cachedLbas = { bootA: bootALba, dtboA: dtboALba, vbmetaA: vbmetaALba };

    await this.cmd(`mmc read 0x45001000 0x${UBOOT_ENV_LBA.toString(16)} ${UBOOT_ENV_SECTORS}`);
    const envHex = await this.cmd('md.b 0x45001000 0x40');
    await this.cmd(`mmc read 0x45002000 0x${vbmetaALba.toString(16)} 8`);
    const vbOut = await this.cmd('md.b 0x45002000 0x1000', 30_000);
    const vbBytes = parseMdHexDump(vbOut, '45002000');
    this.cachedVbmeta = await parseVbmetaInfo(vbBytes);
    this.log(`vbmeta_a AVB0 verified in memory (${this.cachedVbmeta.size} bytes)`);

    await this.cmd(`mmc read 0x45003000 0x${bootALba.toString(16)} 1`);
    const bootHdrOut = await this.cmd('md.b 0x45003000 0x40');
    const bootHdrBytes = parseMdHexDump(bootHdrOut, '45003000');
    this.cachedBootHeader = parseBootHeader(bootHdrBytes);
    this.log(
      `boot_a header v${this.cachedBootHeader.headerVersion} verified ` +
      `(kernel ${this.cachedBootHeader.kernelSize} B, ramdisk ${this.cachedBootHeader.ramdiskSize} B, page ${this.cachedBootHeader.pageSize} B)`,
    );

    return { partitions: parseMmcPartNames(partOut), envHex };
  }

  async bootRamHelper(
    onProgress: (x: number) => void,
    magiskApk?: Uint8Array,
    ask?: <T>(kind: 'fastboot' | 'adb' | 'connect', action: () => Promise<T>, signal: AbortSignal) => Promise<T>,
  ): Promise<void> {
    try {
      if (!magiskApk?.byteLength) {
        const assets = new Assets<'magisk'>('/assets/');
        if (await assets.has('magisk')) {
          magiskApk = await assets.get('magisk');
        }
      }
      if (!magiskApk?.byteLength) {
        throw new Error('Magisk APK ("magisk") is missing from /assets/manifest.json.');
      }
      if (!this.cachedVbmeta) throw new Error('vbmeta_a was not read during checkChip');
      if (!this.cachedBootHeader) throw new Error('boot_a header was not read during checkChip');

      onProgress(0.05);
      this.log('Building RAM-only Magisk helper overlay archive in memory (zero stock bytes shipped)…');
      const overlayArchive = await buildMirror11RamHelperArchive(magiskApk);
      const plan = planConcatenatedRamdiskBoot({
        bootHeader: this.cachedBootHeader,
        vbmeta: this.cachedVbmeta,
        overlayBytes: overlayArchive.byteLength,
        bootALba: this.cachedLbas?.bootA,
        dtboALba: this.cachedLbas?.dtboA,
      });

      onProgress(0.15);
      this.log('Entering U-Boot fastboot usb 0 (RAM staging only)…');
      await this.cmd('fastboot usb 0', 3000, '');
      await sleep(800);

      let fb: Fastboot;
      const known = (await Fastboot.known(NXP_FASTBOOT_FILTERS)).filter(hasFastbootInterface);
      if (known.length > 0) {
        fb = await Fastboot.fromDevice(known[0]!);
      } else if (ask) {
        const ac = new AbortController();
        fb = await ask('fastboot', () => Fastboot.request(NXP_FASTBOOT_FILTERS), ac.signal);
      } else {
        fb = await Fastboot.request(NXP_FASTBOOT_FILTERS);
      }

      onProgress(0.35);
      this.log(`Staging RAM-only Magisk overlay archive (${overlayArchive.byteLength} bytes) to 0x44800000…`);
      try {
        await fb.download(overlayArchive, (done, total) => onProgress(0.35 + 0.35 * (done / Math.max(1, total))));
      } finally {
        try { await fb.close(); } catch {}
      }

      onProgress(0.75);
      this.log(
        `Loading stock kernel + boot_a ramdisk at 0x${plan.stockAddr.toString(16)} ` +
        `(+${plan.padBytes} B NUL pad + ${overlayArchive.byteLength} B overlay) and booting via booti…`,
      );
      await this.cmd('\x03', 10_000);
      for (let i = 0; i < plan.commands.length; i++) {
        const line = plan.commands[i]!;
        const isBooti = i === plan.commands.length - 1;
        const isMmcRead = line.startsWith('mmc read ');
        await this.cmd(line, isBooti ? 5000 : isMmcRead ? 30_000 : 20_000, isBooti ? '' : 'u-boot=>');
      }
      onProgress(1);
      this.log('RAM-only helper booting (~50 s); waiting for WebUSB ADB…');
    } finally {
      await this.close();
    }
  }

  close(): Promise<void> {
    return this.closing ??= this.letGo();
  }

  private async letGo(): Promise<void> {
    this.reading = false;
    queueMicrotask(() => this.wake?.()); // `closing` is set by then
    this.port.removeEventListener?.('disconnect', this.onGone);
    try { await this.reader?.cancel(); } catch {}
    try { this.reader?.releaseLock(); } catch {}
    try { this.writer?.releaseLock(); } catch {}
    try { await this.port.close(); } catch {}
    this.reader = null;
    this.writer = null;
  }
}

/**
 * Browser `InstallerLink` talking over WebUSB ADB to the RAM-only helper's `gw_ram_stage` / `gw_ram_ops`
 * services (`/data/local/tmp/kiln/`). Every write is read back whole and verified byte-for-byte.
 */
export class Mirror11AdbInstallerLink implements InstallerLink {
  log: (line: string) => void = () => {};
  private readonly sizes = new Map<string, number>();
  private bootReadCount = 0;

  constructor(private readonly panel: PanelShell) {}

  async getvar(name: string): Promise<string> {
    if (name === 'product') return 'mirror_v1_1';
    return '';
  }

  private async runWithTimeout(cmd: string, timeoutMs: number): Promise<{ out: string; code: number }> {
    const ac = new AbortController();
    const timer = setTimeout(
      () => ac.abort(new Error(`ADB command stalled after ${Math.max(1, Math.round(timeoutMs / 1000))} s. Try again.`)),
      timeoutMs,
    );
    try {
      return await this.panel.run(cmd, ac.signal);
    } finally {
      clearTimeout(timer);
    }
  }

  private async pullWithStall(file: string, onProgress?: (done: number) => void, stallMs = ADB_STALL_MS): Promise<Uint8Array> {
    const ac = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const bump = () => {
      if (timer) clearTimeout(timer);
      timer = setTimeout(
        () => ac.abort(new Error(`ADB read of ${file} stalled for ${Math.max(1, Math.round(stallMs / 1000))} s. Try again.`)),
        stallMs,
      );
    };
    bump();
    try {
      if (this.panel instanceof Panel) {
        const parts: Uint8Array[] = [];
        let done = 0;
        for await (const chunk of this.panel.pullChunks(file, ac.signal)) {
          bump();
          parts.push(chunk);
          done += chunk.byteLength;
          onProgress?.(done);
        }
        const out = new Uint8Array(done);
        let at = 0;
        for (const p of parts) { out.set(p, at); at += p.byteLength; }
        return out;
      }
      if (!this.panel.pull) throw new Error('ADB transport lacks pull()');
      return await this.panel.pull(file, { signal: ac.signal });
    } finally {
      if (timer) clearTimeout(timer);
    }
  }

  async partitionSize(name: string): Promise<number> {
    if (name === 'uboot_env') return UBOOT_ENV_SIZE;
    if (this.sizes.has(name)) return this.sizes.get(name)!;
    const waitCmd = 'i=0; while [ $i -lt 90 ]; do [ "$(getprop sys.glassworks.ramhelper.ready)" = "1" ] && break; sleep 1; i=$((i+1)); done; cat /data/local/tmp/kiln/sizes.txt';
    const r = await this.runWithTimeout(waitCmd, 105_000);
    for (const line of r.out.split(/\r?\n/)) {
      const m = line.match(/^([a-z0-9_]+)=(\d+)$/);
      if (m) this.sizes.set(m[1]!, Number.parseInt(m[2]!, 10));
    }
    const got = this.sizes.get(name);
    if (!got) throw new Error(`Could not read size of ${name} from RAM helper (${r.out.trim()})`);
    return got;
  }

  async readPartition(name: string, onProgress?: (done: number, total: number) => void): Promise<Uint8Array> {
    const file = name === 'boot'
      ? `/data/local/tmp/kiln/boot_${(++this.bootReadCount === 1 ? 1 : 2)}.img`
      : `/data/local/tmp/kiln/${name}.img`;
    const total = this.sizes.get(name) ?? (name === 'uboot_env' ? UBOOT_ENV_SIZE : 0);
    const data = await this.pullWithStall(file, (done) => onProgress?.(done, Math.max(total, done)));
    onProgress?.(data.byteLength, Math.max(total, data.byteLength));
    return data;
  }

  /** Runs one of the helper's steps and returns its answer after `ok`. */
  private async runRamOp(op: string, timeoutMs = 120_000): Promise<string> {
    const deadline = Date.now() + timeoutMs;
    await this.runWithTimeout(
      `rm -f /data/local/tmp/kiln/op.done; printf '%s\\n' '${op}' > /data/local/tmp/kiln/op.req`,
      Math.min(ADB_CMD_MS, timeoutMs),
    );
    while (Date.now() < deadline) {
      const remaining = deadline - Date.now();
      if (remaining <= 0) break;
      const r = await this.runWithTimeout(
        'cat /data/local/tmp/kiln/op.done 2>/dev/null || true',
        Math.min(ADB_CMD_MS, remaining),
      );
      const txt = r.out.trim();
      if (txt.startsWith('ok')) return txt.slice(2).trim();
      if (txt.startsWith('err')) throw new RamOpError(`RAM helper op "${op}" failed: ${txt}`);
      await sleep(Math.min(500, Math.max(0, deadline - Date.now())));
    }
    throw new RamOpError(`Timed out waiting for RAM helper op "${op}"`);
  }

  async flashVerified(
    name: string,
    data: Uint8Array,
    onProgress?: (phase: 'write' | 'verify', done: number, total: number) => void,
  ): Promise<void> {
    if (!this.panel.pull) throw new Error('ADB transport lacks pull()');
    const target = name === 'boot' ? 'boot_b' : name;
    if (target !== 'boot_b' && target !== 'uboot_env') {
      throw new Error(`Refusing write to protected Mirror 1.1 partition "${name}"`);
    }
    const writeFile = `/data/local/tmp/kiln/write-${target}.img`;
    const verifyFile = `/data/local/tmp/kiln/verify-${target}.img`;
    this.log(`Pushing ${target} (${data.byteLength} bytes) to RAM helper…`);
    onProgress?.('write', 0, data.byteLength);
    await this.panel.push(writeFile, data, 0o644);
    onProgress?.('write', Math.floor(data.byteLength * 0.7), data.byteLength);
    const op = target === 'boot_b' ? 'write-boot-b' : 'write-uboot-env';
    this.log(`Writing ${target} to eMMC and reading back…`);
    await this.runRamOp(op);
    onProgress?.('write', data.byteLength, data.byteLength);
    onProgress?.('verify', 0, data.byteLength);
    const readBack = await this.pullWithStall(
      verifyFile,
      (done) => onProgress?.('verify', Math.min(done, data.byteLength), data.byteLength),
    );
    if (readBack.byteLength < data.byteLength) {
      throw new Error(`Read-back of ${target} shorter than write (${readBack.byteLength} < ${data.byteLength})`);
    }
    for (let i = 0; i < data.byteLength; i++) {
      if (readBack[i] !== data[i]) {
        throw new Error(`Read-back verification failed for ${target} at byte ${i}`);
      }
    }
    onProgress?.('verify', data.byteLength, data.byteLength);
    this.log(`${target} verified byte-for-byte (${data.byteLength} bytes)`);
    // Only when installing a Magisk-patched boot image (never when restoring a stock backup during Undo): Android with the
    // software key store needs storage of its own. boot_b has to be on the eMMC before that begins.
    if (target === 'boot_b' && name === 'boot' && await isMagiskPatched(data)) {
      await this.flushWrites();
      try { await this.eraseStorage(); } catch (e) {
        // boot_b is written, so "nothing was" isn't true here, and this isn't Undo's erase
        const why = `The app storage wasn't emptied: ${e instanceof Error ? e.message : String(e)}`;
        throw e instanceof StorageNotErased && !e.started ? new WritesRefused(why, e.why === 'flush' ? 'flush' : undefined, true) : new Error(why);
      }
    }
  }

  /** Before an install's first write: whether the app storage can be erased and what is written can be flushed. Writes nothing to the eMMC. */
  async checkWrites(): Promise<string> {
    try { await this.runRamOp('check-install'); } catch (e) {
      const why = e instanceof Error ? e.message : String(e);
      throw new WritesRefused(why, why.includes('err: not started: dd can\'t flush') ? 'flush' : undefined);
    }
    return 'app storage: free to erase, and writes can be flushed to the eMMC';
  }

  /** What Undo is about to erase: the first 4 MiB of userdata, against the SHA-256 the helper took of them. Only a read. */
  async readStorage(): Promise<Uint8Array> {
    this.log('Reading the app storage Undo will erase…');
    const want = await this.runRamOp('read-userdata');
    const start = await this.pullWithStall('/data/local/tmp/kiln/userdata_start.img');
    if (start.byteLength !== STORAGE_START || toHex(await crypto.subtle.digest('SHA-256', start as BufferSource)) !== want) {
      throw new Error('the copy of the app storage did not arrive whole');
    }
    return start;
  }

  /**
   * The start of userdata zeroed, flushed and read back by the helper (its erase-userdata), so Android sets its app
   * storage up fresh: Undo's first write, and the install's after boot_b. A helper that answers `not started` wrote nothing; any other end may have.
   */
  async eraseStorage(): Promise<void> {
    this.log('Erasing the app storage and reading it back…');
    try {
      const cache = await this.runRamOp('erase-userdata');
      this.log(`app storage flushed to the eMMC (its cache: ${cache || 'not said'})`);
    } catch (e) {
      const why = e instanceof Error ? e.message : String(e);
      throw new StorageNotErased(why, !why.includes('err: not started:'), why.includes('err: not started: dd can\'t flush') ? 'flush' : undefined);
    }
  }

  /** After each write of boot_b and uboot_env: the eMMC keeps it before the next one (the helper's flush-emmc). */
  async flushWrites(): Promise<void> {
    await this.runRamOp('flush-emmc');
  }

  async reboot(): Promise<void> {
    this.log('Restarting Mirror 1.1…');
    try {
      await this.runRamOp('reboot', 10_000);
    } catch (e) {
      if (e instanceof RamOpError) throw e;
      // A USB/ADB disconnect is expected once the helper starts the kernel restart.
    }
    try { await this.panel.close?.(); } catch {}
  }
}

/** Browser `FrameUsb` for Mirror 1.1: WebSerial loader + WebUSB ADB installer link. */
export function webMirror11(): FrameUsb {
  return {
    requestLoader: (beforeOpen) => WebSerialUbootLoader.request(beforeOpen),
    async knownInstaller() {
      const devs = await Panel.known();
      if (!devs.length) return undefined;
      const key = await loadOrCreateAdbKey();
      const panel = await Panel.connect(key, devs[0], { authMs: 5000 });
      return new Mirror11AdbInstallerLink(panel);
    },
    async requestInstaller() {
      const key = await loadOrCreateAdbKey();
      const panel = await Panel.connect(key);
      return new Mirror11AdbInstallerLink(panel);
    },
  };
}
