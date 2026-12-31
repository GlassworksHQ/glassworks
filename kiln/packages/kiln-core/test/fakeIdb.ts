// Faithful minimal IndexedDB fake for BackupStore tests.
// - Shares named databases across multiple store instances.
// - Serializes readwrite transactions on overlapping stores (one after the other, as in a real browser).
// - Stages writes per transaction with atomic commit/rollback on ConstraintError, QuotaExceededError, or explicit tx.abort().
// - Supports fault injection: synchronous throw on add/put (e.g. DataCloneError), quota errors, and read errors.

interface StoreData {
  keyPath?: string;
  rows: Map<string, unknown>;
}

interface DbData {
  stores: Map<string, StoreData>;
  /** Tail promise per store for serializing readwrite transactions on overlapping stores. */
  writeTail: Map<string, Promise<void>>;
}

export interface FakeIdbFaults {
  /** Called synchronously inside add()/put(); throw (e.g. DataCloneError) to simulate a sync throw before queuing. */
  onSyncWrite?: (store: string, op: 'add' | 'put', key: string, val: unknown) => void;
  /** Called asynchronously inside add()/put(); return a DOMException (e.g. QuotaExceededError) to abort the tx. */
  onWriteError?: (store: string, op: 'add' | 'put', key: string, val: unknown) => DOMException | undefined;
  /** Called asynchronously inside get()/getAll(); return a DOMException (e.g. UnknownError) to fail the read. */
  onReadError?: (store: string, op: 'get' | 'getAll', key?: string) => DOMException | undefined;
}

function clone<T>(v: T): T {
  // jsdom's TextEncoder makes a Uint8Array of another realm, which a browser stores as bytes too
  if (ArrayBuffer.isView(v)) return new Uint8Array(v as unknown as Uint8Array) as unknown as T;
  if (Array.isArray(v)) return v.map((x) => clone(x)) as unknown as T;
  if (v && typeof v === 'object') {
    const out: Record<string, unknown> = {};
    for (const [k, val] of Object.entries(v)) out[k] = clone(val);
    return out as T;
  }
  return v;
}

export class FakeIndexedDB {
  readonly dbs = new Map<string, DbData>();
  faults: FakeIdbFaults = {};

  open(name: string, _version?: number): IDBOpenDBRequest {
    const req = {
      result: undefined as unknown as IDBDatabase,
      error: null as DOMException | null,
      onupgradeneeded: null as (() => void) | null,
      onsuccess: null as (() => void) | null,
      onerror: null as (() => void) | null,
    };
    queueMicrotask(() => {
      let data = this.dbs.get(name);
      const isNew = !data;
      if (!data) {
        data = { stores: new Map(), writeTail: new Map() };
        this.dbs.set(name, data);
      }
      const dbData = data;
      const faults = () => this.faults;

      const db = {
        createObjectStore(storeName: string, opts?: { keyPath?: string }) {
          dbData.stores.set(storeName, { keyPath: opts?.keyPath, rows: new Map() });
          return {};
        },
        transaction(storeNames: string | string[], mode: IDBTransactionMode = 'readonly') {
          const names = Array.isArray(storeNames) ? storeNames : [storeNames];
          for (const n of names) {
            if (!dbData.stores.has(n)) throw new DOMException(`Store ${n} not found`, 'NotFoundError');
          }

          // Serialize overlapping readwrite transactions so tx2 waits for tx1 to commit/abort before snapshotting.
          let releaseLock!: () => void;
          let waitForTurn: Promise<void> = Promise.resolve();
          if (mode === 'readwrite') {
            const deps = names.map((n) => dbData.writeTail.get(n)).filter((p): p is Promise<void> => Boolean(p));
            waitForTurn = deps.length ? Promise.all(deps).then(() => {}) : Promise.resolve();
            const next = new Promise<void>((r) => { releaseLock = r; });
            for (const n of names) dbData.writeTail.set(n, next);
          }

          let staged: Map<string, Map<string, unknown>> | undefined;
          const ensureStaged = () => {
            if (!staged) {
              staged = new Map();
              for (const n of names) staged.set(n, new Map(dbData.stores.get(n)!.rows));
            }
            return staged;
          };

          let aborted = false;
          let txError: DOMException | null = null;
          let finished = false;
          let releaseCalled = false;
          const release = () => {
            if (mode === 'readwrite' && !releaseCalled) {
              releaseCalled = true;
              releaseLock();
            }
          };

          const ops: (() => void)[] = [];
          let opsChain: Promise<void> = waitForTurn;
          let pending = 0;

          const finish = () => {
            if (finished) return;
            finished = true;
            queueMicrotask(() => {
              if (aborted) {
                tx.error = txError;
                release();
                tx.onabort?.();
              } else {
                if (mode === 'readwrite' && staged) {
                  for (const [n, map] of staged) dbData.stores.get(n)!.rows = map;
                }
                release();
                tx.oncomplete?.();
              }
            });
          };

          const maybeFinish = () => {
            if (finished || pending > 0) return;
            finish();
          };

          const tx = {
            error: null as DOMException | null,
            oncomplete: null as (() => void) | null,
            onerror: null as (() => void) | null,
            onabort: null as (() => void) | null,
            abort() {
              if (finished) return;
              aborted = true;
              txError ??= new DOMException('Transaction aborted', 'AbortError');
              tx.error = txError;
              finish();
            },
            objectStore(storeName: string) {
              const meta = dbData.stores.get(storeName)!;
              const resolveKey = (val: unknown, key?: IDBValidKey) => {
                if (meta.keyPath) return String((val as Record<string, unknown>)[meta.keyPath]);
                return String(key);
              };
              const enqueueOp = <T>(op: (map: Map<string, unknown>) => T) => {
                const r = {
                  result: undefined as unknown as T,
                  error: null as DOMException | null,
                  onsuccess: null as (() => void) | null,
                  onerror: null as (() => void) | null,
                };
                pending++;
                const run = () => {
                  if (aborted || finished) {
                    pending--;
                    maybeFinish();
                    return;
                  }
                  const map = ensureStaged().get(storeName)!;
                  try {
                    r.result = op(map);
                    r.onsuccess?.();
                  } catch (e) {
                    const err = e instanceof DOMException ? e : new DOMException(String(e), 'AbortError');
                    r.error = err;
                    aborted = true;
                    txError = err;
                    tx.error = err;
                    r.onerror?.();
                  } finally {
                    pending--;
                    maybeFinish();
                  }
                };
                ops.push(run);
                opsChain = opsChain.then(() => new Promise<void>((res) => queueMicrotask(() => { run(); res(); })));
                return r as unknown as IDBRequest<T>;
              };
              return {
                add(val: unknown, key?: IDBValidKey) {
                  if (mode !== 'readwrite') throw new DOMException('readonly', 'ReadOnlyError');
                  const k = resolveKey(val, key);
                  faults().onSyncWrite?.(storeName, 'add', k, val);
                  const snapshot = clone(val);
                  return enqueueOp((map) => {
                    const injected = faults().onWriteError?.(storeName, 'add', k, snapshot);
                    if (injected) throw injected;
                    if (map.has(k)) throw new DOMException(`Key ${k} already exists`, 'ConstraintError');
                    map.set(k, snapshot);
                    return k;
                  });
                },
                put(val: unknown, key?: IDBValidKey) {
                  if (mode !== 'readwrite') throw new DOMException('readonly', 'ReadOnlyError');
                  const k = resolveKey(val, key);
                  faults().onSyncWrite?.(storeName, 'put', k, val);
                  const snapshot = clone(val);
                  return enqueueOp((map) => {
                    const injected = faults().onWriteError?.(storeName, 'put', k, snapshot);
                    if (injected) throw injected;
                    map.set(k, snapshot);
                    return k;
                  });
                },
                delete(key: IDBValidKey) {
                  if (mode !== 'readwrite') throw new DOMException('readonly', 'ReadOnlyError');
                  return enqueueOp((map) => { map.delete(String(key)); return undefined; });
                },
                get(key: IDBValidKey) {
                  const k = String(key);
                  return enqueueOp((map) => {
                    const injected = faults().onReadError?.(storeName, 'get', k);
                    if (injected) throw injected;
                    const v = map.get(k);
                    return v === undefined ? undefined : clone(v);
                  });
                },
                getAll() {
                  return enqueueOp((map) => {
                    const injected = faults().onReadError?.(storeName, 'getAll');
                    if (injected) throw injected;
                    return [...map.values()].map((v) => clone(v));
                  });
                },
              };
            },
          };

          // Handle empty transactions cleanly too.
          void waitForTurn.then(() => queueMicrotask(() => { if (pending === 0 && !finished) finish(); }));
          return tx as unknown as IDBTransaction;
        },
        close() {},
      } as unknown as IDBDatabase;
      req.result = db;
      if (isNew) req.onupgradeneeded?.();
      req.onsuccess?.();
    });
    return req as unknown as IDBOpenDBRequest;
  }

  /** Direct access to raw stored values so integrity tests can simulate browser storage corruption. */
  rawStore(dbName: string, storeName: string): Map<string, unknown> {
    return this.dbs.get(dbName)!.stores.get(storeName)!.rows;
  }
}

export function installFakeIdb(): { fake: FakeIndexedDB; restore: () => void } {
  const prev = (globalThis as { indexedDB?: IDBFactory }).indexedDB;
  const fake = new FakeIndexedDB();
  (globalThis as { indexedDB?: unknown }).indexedDB = fake;
  return {
    fake,
    restore: () => {
      if (prev === undefined) delete (globalThis as { indexedDB?: unknown }).indexedDB;
      else (globalThis as { indexedDB?: IDBFactory }).indexedDB = prev;
    },
  };
}
