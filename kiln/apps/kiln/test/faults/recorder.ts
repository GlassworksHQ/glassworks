import type { FakeIndexedDB } from '../../../../packages/kiln-core/test/fakeIdb';

export type Step = { name: string; kind: 'command' | 'chunk' | 'storage' };
export type Cut = { at: number; fault: 'before' | 'lost reply' | 'half' | 'power' | 'close tab' | 'quota' | 'storage error' };

export function* cuts(trace: Step[]): Generator<Cut> {
  for (const [index, step] of trace.entries()) {
    const at = index + 1;
    yield { at, fault: 'close tab' };
    yield { at, fault: 'power' };
    if (step.kind === 'storage') {
      yield { at, fault: 'quota' };
      yield { at, fault: 'storage error' };
    } else {
      yield { at, fault: 'before' };
      yield { at, fault: 'lost reply' };
      if (step.kind === 'chunk') yield { at, fault: 'half' };
    }
  }
}

export function check(ok: unknown, why: string): asserts ok {
  if (!ok) throw new Error(why);
}

export function equal(a: Uint8Array, b: Uint8Array) {
  return Buffer.compare(a, b) === 0;
}

/** One tab. Never let an exception swallowed by a recovery path hide a safety failure. */
export class Recorder {
  readonly trace: Step[] = [];
  readonly violations: string[] = [];
  hit = false;
  disconnected = false;
  private dead = false;
  private abandon!: () => void;
  private readonly closed = new Promise<void>(resolve => { this.abandon = resolve; });

  constructor(readonly cut?: Cut) {}

  private step(name: string, kind: Step['kind']) {
    this.trace.push({ name, kind });
    if (this.trace.length !== this.cut?.at) return;
    this.hit = true;
    return this.cut.fault;
  }

  private disconnect(): never {
    this.disconnected = true;
    throw new DOMException('The device was disconnected', 'NetworkError');
  }

  /** Tab death abandons the suspended stack. In particular, no catch/finally cleanup can run. */
  async run<T>(action: () => Promise<T>) {
    return Promise.race([action(), this.closed]);
  }

  async command<T>(name: string, perform: () => Promise<T>, half?: () => Promise<void>): Promise<T> {
    if (this.dead) return new Promise<never>(() => {});
    if (this.disconnected) this.disconnect();
    const fault = this.step(name, half ? 'chunk' : 'command');
    if (fault === 'before') this.disconnect();
    if (half && (fault === 'half' || fault === 'power')) {
      await half();
      this.disconnect();
    }
    // A FAIL response (for example, an unsupported getvar) can also be lost.
    if (fault === 'close tab' || fault === 'lost reply' || fault === 'power') {
      await perform().catch(() => {});
      if (fault === 'close tab') {
        this.dead = true;
        this.abandon();
        return new Promise<never>(() => {});
      }
      this.disconnect();
    }
    return perform();
  }

  storage(name: string) {
    if (this.dead) return new DOMException('Tab closed', 'AbortError');
    const fault = this.step(name, 'storage');
    if (fault === 'power') this.disconnected = true;
    if (fault === 'close tab') {
      this.dead = true;
      this.abandon();
      return new DOMException('Tab closed', 'AbortError');
    }
    if (fault === 'quota' || fault === 'storage error') {
      return new DOMException(fault, fault === 'quota' ? 'QuotaExceededError' : 'UnknownError');
    }
  }

  observe(db: FakeIndexedDB) {
    db.faults.onWriteError = (store, op, key) =>
      this.storage(`IndexedDB ${op} ${store}${store === 'files' ? ' ' + key.slice(key.indexOf('/') + 1) : ''}`);
  }

  require(ok: unknown, why: string) {
    if (!ok) this.violations.push(`#${this.trace.length} ${this.trace.at(-1)?.name}: ${why}`);
  }

  validate(baseline?: Step[]) {
    if (this.cut) {
      check(this.hit, 'replay missed cut');
      check(JSON.stringify(this.trace.slice(0, this.cut.at)) === JSON.stringify(baseline?.slice(0, this.cut.at)), 'replay diverged');
    }
    check(!this.violations.length, this.violations.join('\n'));
  }
}
