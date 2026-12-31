'use client';

// This module is loaded only after consent to an interactive invitation. No form or
// wizard state goes to the relay. A request never triggers a USB picker or runs itself.
import { useEffect, useRef, useState } from 'react';
import { loadOrCreateAdbKey, Panel } from '@glassworks/adb';
import { Fastboot } from '@glassworks/fastboot';
import { FEL_FILTER, FelDevice } from '@glassworks/fel';
import { RockUsbDevice, openWebUsbRockUsb, parseGpt, rockUsbFilters } from '@glassworks/rockusb';
import {
  maxBytes,
  capture,
  selectedFile,
  shareFile,
  type Attachment,
  type Prepared,
} from '../../../../../tools/remote-bench/attachment';
import { consoleFeed } from '../../../../../tools/remote-bench/console';
import { kilnDiagnostic, redact } from '../../../../../tools/remote-bench/policy.mjs';
import { stripBase } from '../basePath';
import { registry } from '../wizard/registry';
import { useText } from '../i18n/I18n';
import { kilnText, useKilnT } from '../i18n/kiln';

/** Made texts: English for the relay, shown in the person's language here (useText). */
const t = kilnText;
import { status } from '../wizard/routes';

interface Step {
  id: string;
  kind: 'command' | 'action';
  transport?: 'adb' | 'fastboot' | 'fel' | 'rockusb';
  attachment?: Attachment;
  path?: string;
  part?: string;
  commands: string[];
  title: string;
  impact?: string;
  explanation: string;
  timeoutMs: number;
}
interface Result {
  stdout: string;
  exitCode: number;
}
interface SerialPort {
  open(options: { baudRate: number; bufferSize: number }): Promise<void>;
  close(): Promise<void>;
  readable: ReadableStream<Uint8Array> | null;
}
type Serial = { requestPort(): Promise<SerialPort> };
const serialAPI = () => (navigator as Navigator & { serial?: Serial }).serial;
const simulated = () => !!registry.get()?.demo || new URLSearchParams(location.search).has('demo');

function context() {
  const entry = registry.get();
  const s = entry?.session.store.get();
  const busy =
    registry.activities().some(a => a.writing() || a.running()) ||
    (!!s && (status(s) === 'running' || (s.screen === 'setup' && s.setup.phase === 'settings' && !!s.setup.installing)));
  const path = stripBase(location.pathname);
  const session = entry && (path === entry.base || path.startsWith(entry.base + '/')) ? entry.session : undefined;
  const shell = session?.diagnosticShell;
  const images = session?.diagnosticImages ?? [];
  return { busy, shell, entry, images };
}

function requestClient(credential: string) {
  const tab = crypto.randomUUID();
  return async (op: string, data: object = {}, signal?: AbortSignal) => {
    const res = await fetch('/__bench/support', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + credential },
      body: JSON.stringify({ op, tab, ...data }),
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(op === 'file' ? 60000 : 6000)]) : AbortSignal.timeout(6000),
      keepalive: op === 'leave',
    });
    if (!res.ok) throw Error('The relay could not confirm the request. Check the observer.');
    return res.json();
  };
}

// Reuse Kiln's panel when present. Otherwise the owner explicitly selects a temporary
// device. Never claim an already-open interface or open real hardware in a demo.
async function diagnostics(p: Step, signal: AbortSignal, post: ReturnType<typeof requestClient>, append: (s: string) => void) {
  const before = context();
  const check = () => {
    signal.throwIfAborted();
    const now = context();
    if (now.busy || now.entry !== before.entry || now.shell !== before.shell)
      throw Error('Kiln is using the device. Try again when it is idle.');
  };
  check();
  if (!p.transport || p.impact !== 'read-only' || !kilnDiagnostic(p.transport, p.commands)) throw Error('Unsupported diagnostic.');
  const results: Result[] = [];
  let owned: Panel | Fastboot | RockUsbDevice | FelDevice | undefined;
  const demo = simulated();
  let device: USBDevice | undefined;
  if (demo && !(p.transport === 'adb' && before.entry?.session.simulated && before.shell))
    throw Error('This demo has no simulated connection yet.');
  if (p.transport !== 'adb' || !before.shell) {
    device = await (p.transport === 'adb'
      ? Panel.pick()
      : navigator.usb.requestDevice({
          filters:
            p.transport === 'fel'
              ? [FEL_FILTER]
              : p.transport === 'rockusb'
                ? rockUsbFilters()
                : [{ classCode: 0xff, subclassCode: 0x42, protocolCode: 3 }],
        }));
    if (device.opened) throw Error('This connection is already in use.');
  }
  check();
  await post('decision', { id: p.id, decision: 'running' });
  let output = '',
    error = '';
  try {
    check();
    if (device)
      owned =
        p.transport === 'fel'
          ? await FelDevice.fromDevice(device)
          : p.transport === 'rockusb'
            ? new RockUsbDevice(await openWebUsbRockUsb(device))
            : p.transport === 'fastboot'
              ? await Fastboot.fromDevice(device)
              : await Panel.connect(await loadOrCreateAdbKey(), device, { authMs: 30000 });
    const shell = owned ?? before.shell;
    if (!shell) throw Error('Device unavailable');
    for (const [index, cmd] of p.commands.entries()) {
      check();
      const r =
        shell instanceof FelDevice
          ? { out: 'SoC ' + (await shell.version()).socId.toString(16), code: 0 }
          : shell instanceof RockUsbDevice
            ? {
                out:
                  cmd === 'info'
                    ? 'Chip ' + (await shell.readChipInfo()).chip + ' · sectors ' + (await shell.readFlashInfo()).totalSectors
                    : parseGpt(await shell.readLba(0, 34))
                        .partitions.map(pt => pt.name + ' ' + pt.startLba + '–' + pt.endLba)
                        .join('\n'),
                code: 0,
              }
            : shell instanceof Fastboot
              ? { out: await shell.getvar(cmd.slice(7)), code: 0 }
              : await shell.run(cmd, AbortSignal.any([signal, AbortSignal.timeout(p.timeoutMs)]));
      check();
      // Redact before truncation so a boundary never cuts through an identifier.
      const clean = redact(r.out);
      const stdout = clean.length <= 8192 ? clean : '[earlier output omitted]\n' + clean.slice(-8192);
      results.push({ stdout, exitCode: r.code });
      const block = '$ ' + cmd + '\n' + stdout.trimEnd() + '\n[exit ' + r.code + ']\n';
      output += block;
      append(block);
      await post('progress', { id: p.id, seq: index + 1, index, detail: 'Finished', output: block, fraction: 1 });
      if (r.code !== 0) {
        error = t('bench.req.exited', { code: r.code });
        break;
      }
    }
  } catch {
    error = t('bench.req.interrupted');
  } finally {
    await owned?.close().catch(() => {});
    if (!owned && device?.opened) await device.close().catch(() => {});
  }
  signal.throwIfAborted();
  await post('decision', { id: p.id, decision: error ? 'error' : 'completed', results, output, error });
  return error;
}

// The UART tap is passive and independent of installer USB. Stop immediately on
// unmount or owner cancellation. A recoverable Web Serial error replaces readable.
async function listen(port: SerialPort, signal: AbortSignal, append: (s: string) => void) {
  await port.open({ baudRate: 115200, bufferSize: 65536 });
  const decoder = new TextDecoder();
  try {
    while (!signal.aborted && port.readable) {
      const reader = port.readable.getReader();
      const cancel = () => {
        void reader.cancel().catch(() => {});
      };
      signal.addEventListener('abort', cancel, { once: true });
      try {
        while (!signal.aborted) {
          const { value, done } = await reader.read();
          if (done) return;
          if (!signal.aborted) append(decoder.decode(value, { stream: true }));
        }
      } catch {
        if (!signal.aborted) await new Promise(r => setTimeout(r, 100));
      } finally {
        signal.removeEventListener('abort', cancel);
        reader.releaseLock();
      }
    }
  } finally {
    await port.close().catch(() => {});
  }
}

// Product names: not translated.
const TRANSPORTS = { adb: 'ADB', fastboot: 'Fastboot', fel: 'Allwinner FEL', rockusb: 'RockUSB' } as const;

export default function KilnSupport({ credential, lines }: { credential: string; lines: string[] }) {
  const t = useKilnT();
  const tx = useText();
  const [post] = useState(() => requestClient(credential));
  const [step, setStep] = useState<Step>();
  const [busy, setBusy] = useState(true);
  const [available, setAvailable] = useState(false);
  const [connected, setConnected] = useState(false);
  const [run, setRun] = useState(false);
  const [message, setMessage] = useState('');
  const [file, setFile] = useState<Prepared>();
  const [note, setNote] = useState('');
  const [sharing, setSharing] = useState('');
  const [listening, setListening] = useState(false);
  const dialog = useRef<HTMLDialogElement>(null);
  const latest = useRef(lines);
  const serial = useRef<AbortController | undefined>(undefined);
  const operation = useRef<AbortController | undefined>(undefined);
  const [feed] = useState(() => consoleFeed(packet => post('terminal', { packet }), redact, setSharing));

  useEffect(() => {
    let closed = false;
    const pollAbort = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    const poll = async () => {
      const { busy, shell, images } = context();
      try {
        const data = await post('poll', { busy, adb: !!shell, images: images.map(({ part, size }) => ({ part, size })) }, pollAbort.signal);
        if (closed) return;
        setAvailable(data.serial);
        setConnected(true);
        setBusy(busy);
        if (!feed.enabled()) feed.start(latest.current.join('\n') + '\n', true);
        if (!operation.current) setStep(data.request);
      } catch {
        if (!closed) {
          setBusy(true);
          setConnected(false);
        }
      }
      if (!closed) timer = setTimeout(poll, 1500);
    };
    const leave = () => {
      if (closed) return;
      closed = true;
      pollAbort.abort();
      clearTimeout(timer);
      operation.current?.abort();
      serial.current?.abort();
      feed.stop();
      void post('leave').catch(() => {});
    };
    const restore = (e: PageTransitionEvent) => {
      if (e.persisted) location.reload();
    };
    addEventListener('pagehide', leave);
    addEventListener('pageshow', restore);
    void poll();
    return () => {
      removeEventListener('pagehide', leave);
      removeEventListener('pageshow', restore);
      leave();
    };
  }, [post, feed]);

  useEffect(() => {
    latest.current = lines;
    if (lines.length) feed.append(lines.join('\n') + '\n');
  }, [lines, feed]);
  useEffect(() => {
    setNote('');
    setFile(undefined);
    dialog.current?.close();
    if (step) setMessage('');
  }, [step?.id]);

  const prepare = async (selected?: File) => {
    if (!step?.attachment || operation.current) return;
    const ac = new AbortController();
    operation.current = ac;
    setFile(undefined);
    setRun(true);
    setMessage('');
    let owned: Panel | undefined;
    let picked: USBDevice | undefined;
    try {
      if (step.attachment === 'artifact') {
        if (selected) setFile(selectedFile(selected));
        return;
      }
      const before = context();
      const check = () => {
        ac.signal.throwIfAborted();
        const now = context();
        if (now.busy || now.entry !== before.entry || now.shell !== before.shell) throw Error();
      };
      check();
      if (step.attachment === 'image') {
        const image = before.images.find(i => i.part === step.part);
        if (!image || image.size > maxBytes) throw Error();
        const bytes = await image.read();
        check();
        setFile({ blob: new Blob([bytes as Uint8Array<ArrayBuffer>]) });
        return;
      }
      if (simulated() && !(before.entry?.session.simulated && before.shell)) throw Error();
      if (!before.shell) {
        const device = await Panel.pick();
        check();
        if (device.opened) throw Error();
        picked = device;
        owned = await Panel.connect(await loadOrCreateAdbKey(), device, { authMs: 30000 });
      }
      check();
      const data = await capture(before.shell ?? owned!, step.path, AbortSignal.any([ac.signal, AbortSignal.timeout(120000)]));
      check();
      setFile(data);
    } catch {
      setMessage(
        step.attachment === 'image'
          ? t('bench.req.imageUnavailable')
          : selected
            ? t('bench.req.fileEmpty')
            : t('bench.req.adbUnreadable'),
      );
    } finally {
      await owned?.close().catch(() => {});
      if (!owned && picked?.opened) await picked.close().catch(() => {});
      operation.current = undefined;
      setRun(false);
    }
  };

  const reply = async (accept: boolean) => {
    if (!step || operation.current) return;
    const ac = new AbortController();
    operation.current = ac;
    setRun(true);
    setMessage('');
    try {
      if (accept && file && step.attachment) {
        await shareFile(step.id, file, packet => post('file', packet, ac.signal));
        setMessage(t('bench.req.fileShared'));
      } else if (!accept || step.kind === 'action') {
        const value = redact(note.trim());
        await post('decision', {
          id: step.id,
          decision: accept ? 'completed' : 'rejected',
          output: accept ? value : '',
          reason: accept ? '' : value,
        });
        setMessage(accept ? t('bench.req.replySent') : t('bench.req.declined'));
      } else {
        const error = await diagnostics(step, ac.signal, post, feed.append);
        setMessage(error ? tx(error) : t('bench.req.resultShared'));
      }
      setStep(undefined);
    } catch {
      setMessage(t('bench.req.unconfirmed'));
    } finally {
      operation.current = undefined;
      setRun(false);
    }
  };

  const toggleSerial = async () => {
    if (serial.current) {
      serial.current.abort();
      return;
    }
    const api = serialAPI();
    if (!api || simulated()) return;
    if (
      !window.confirm(
        t('bench.req.serialAsk', { baud: 115200 }),
      )
    )
      return;
    const ac = new AbortController();
    serial.current = ac;
    setListening(true);
    try {
      const port = await api.requestPort();
      if (!ac.signal.aborted) {
        // Keep partial UART lines separate from simultaneous Kiln and command output.
        let partial = '';
        await listen(port, ac.signal, chunk => {
          partial += chunk;
          const end = partial.lastIndexOf('\n') + 1;
          if (end) feed.append(partial.slice(0, end));
          partial = partial.slice(end);
          if (partial.length > 65536) throw Error('Serial line too long');
        });
      }
    } catch {
      setMessage(t('bench.req.serialUnavailable'));
    } finally {
      serial.current = undefined;
      setListening(false);
    }
  };

  const adb = step?.transport === 'adb' || step?.attachment === 'screenshot' || step?.attachment === 'pull';
  const canRun = !busy && (!simulated() || (adb && context().entry?.session.simulated && context().shell));
  const approval = step?.attachment
    ? step.attachment === 'screenshot'
      ? t('bench.req.shareScreenshot')
      : t('bench.req.shareFile')
    : step?.kind === 'action'
      ? t('shell.done')
      : t('bench.req.approve');
  return (
    <>
      <span role="status">
        {!connected
          ? t('bench.req.connecting')
          : sharing !== 'Sharing live'
            ? t('bench.req.connectingOutput')
            : listening
              ? t('bench.req.sharingUart')
              : t('bench.req.live')}
      </span>
      {available && serialAPI() && !simulated() && (
        <button className="link" onClick={toggleSerial}>
          {listening ? t('bench.req.stopUart') : t('bench.req.shareUart', { baud: 115200 })}
        </button>
      )}
      {step && (
        <button className="btn ember bench-review" onClick={() => dialog.current?.showModal()}>
          {t('bench.req.review')}
        </button>
      )}
      {!step && message && <span role="status">{message}</span>}
      <dialog
        ref={dialog}
        className="bench-request"
        aria-labelledby="bench-title"
        onCancel={e => {
          if (run) e.preventDefault();
        }}
      >
        {step && (
          <>
            <small>
              {step.kind === 'action'
                ? (step.attachment ?? t('bench.req.physical'))
                : t('bench.req.readOnly', { transport: TRANSPORTS[step.transport!] })}
            </small>
            <h2 id="bench-title">{step.title}</h2>
            <p>{step.explanation}</p>
            {step.attachment && <p>{t('bench.req.warning')}</p>}
            {step.attachment === 'image' && (
              <>
                <p>{t('bench.req.imageAsk', { file: `${step.part}.img` })}</p>
                <button className="btn ghost" disabled={run || busy || !connected} onClick={() => void prepare()}>
                  {busy ? t('bench.req.waiting') : t('bench.req.checkImage')}
                </button>
                {file && <small>{file.blob.size.toLocaleString()} bytes</small>}
              </>
            )}
            {step.path && <pre>{step.path}</pre>}
            {(step.attachment === 'screenshot' || step.attachment === 'pull') && (
              <>
                <button className="btn ghost" disabled={run || !connected || !canRun} onClick={() => void prepare()}>
                  {busy ? t('bench.req.waiting') : step.path ? t('bench.req.readFile') : file ? t('bench.req.retake') : t('bench.req.preview')}
                </button>
                {file?.preview && <img alt={t('bench.req.previewAlt')} src={file.preview} />}
                {file && <small>{file.blob.size.toLocaleString()} bytes</small>}
              </>
            )}
            {step.attachment === 'artifact' && (
              <label>
                {t('bench.req.chooseFile')}
                <input type="file" disabled={run} onChange={e => void prepare(e.target.files?.[0])} />
              </label>
            )}
            {step.kind === 'command' && (
              <>
                <pre>{step.commands.join('\n')}</pre>
                {step.commands.some(cmd => /^(?:logcat|dmesg)/.test(cmd)) && (
                  <p>{t('bench.req.logsPrivate')}</p>
                )}
                <p>
                  {busy
                    ? t('bench.req.waitStep')
                    : !canRun
                      ? t('bench.req.waitSimulated')
                      : context().shell && step.transport === 'adb'
                        ? t('bench.req.usesConnection')
                        : t('bench.req.selectDevice')}
                </p>
              </>
            )}
            <input
              maxLength={500}
              aria-label={t('bench.req.reply')}
              placeholder={step.kind === 'action' && !step.attachment ? t('bench.req.optionalReply') : t('bench.req.optionalReason')}
              value={note}
              onChange={e => setNote(e.target.value)}
            />
            {message && <p role="status">{message}</p>}
            <div>
              <button className="link" disabled={run} onClick={() => dialog.current?.close()}>
                {t('bench.req.later')}
              </button>
              <button className="btn ghost" disabled={run || !connected} onClick={() => void reply(false)}>
                {t('bench.req.decline')}
              </button>
              <button
                className="btn ember"
                disabled={run || !connected || (!!step.attachment && !file) || (step.kind === 'command' && !canRun)}
                onClick={() => void reply(true)}
              >
                {run ? t('bench.req.working') : approval}
              </button>
            </div>
          </>
        )}
      </dialog>
    </>
  );
}
