// Faithful minimal IndexedDB fake for BackupStore tests.
// Supports shared named databases across multiple store instances, single-transaction staging with
// full rollback when add() hits an existing key (ConstraintError), and direct raw tampering to test integrity checks.

interface StoreData {
  keyPath?: string;
  rows: Map<string, unknown>;
}

interface DbData {
  stores: Map<string, StoreData>;
}

function clone<T>(v: T): T {
  if (v instanceof Uint8Array) return new Uint8Array(v) as unknown as T;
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
        data = { stores: new Map() };
        this.dbs.set(name, data);
      }
      const dbData = data;
      const db = {
        createObjectStore(storeName: string, opts?: { keyPath?: string }) {
          dbData.stores.set(storeName, { keyPath: opts?.keyPath, rows: new Map() });
          return {};
        },
        transaction(storeNames: string | string[], mode: IDBTransactionMode = 'readonly') {
          const names = Array.isArray(storeNames) ? storeNames : [storeNames];
          // Stage writes in a per-tx clone of the participating stores so an abort rolls back everything atomically.
          const staged = new Map<string, Map<string, unknown>>();
          for (const n of names) {
            const st = dbData.stores.get(n);
            if (!st) throw new DOMException(`Store ${n} not found`, 'NotFoundError');
            staged.set(n, new Map(st.rows));
          }
          let aborted = false;
          let txError: DOMException | null = null;
          let pending = 0;
          let finishing = false;

          const tx = {
            error: null as DOMException | null,
            oncomplete: null as (() => void) | null,
            onerror: null as (() => void) | null,
            onabort: null as (() => void) | null,
            objectStore(storeName: string) {
              const meta = dbData.stores.get(storeName)!;
              const map = staged.get(storeName)!;
              const resolveKey = (val: unknown, key?: IDBValidKey) => {
                if (meta.keyPath) return String((val as Record<string, unknown>)[meta.keyPath]);
                return String(key);
              };
              const runOp = <T>(op: () => T) => {
                const r = {
                  result: undefined as unknown as T,
                  error: null as DOMException | null,
                  onsuccess: null as (() => void) | null,
                  onerror: null as (() => void) | null,
                };
                pending++;
                queueMicrotask(() => {
                  if (aborted) {
                    pending--;
                    maybeFinish();
                    return;
                  }
                  try {
                    r.result = op();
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
                });
                return r as unknown as IDBRequest<T>;
              };
              return {
                add(val: unknown, key?: IDBValidKey) {
                  if (mode !== 'readwrite') throw new DOMException('readonly', 'ReadOnlyError');
                  return runOp(() => {
                    const k = resolveKey(val, key);
                    if (map.has(k)) throw new DOMException(`Key ${k} already exists`, 'ConstraintError');
                    map.set(k, clone(val));
                    return k;
                  });
                },
                put(val: unknown, key?: IDBValidKey) {
                  if (mode !== 'readwrite') throw new DOMException('readonly', 'ReadOnlyError');
                  return runOp(() => {
                    const k = resolveKey(val, key);
                    map.set(k, clone(val));
                    return k;
                  });
                },
                get(key: IDBValidKey) {
                  return runOp(() => {
                    const v = map.get(String(key));
                    return v === undefined ? undefined : clone(v);
                  });
                },
                getAll() {
                  return runOp(() => [...map.values()].map((v) => clone(v)));
                },
              };
            },
          };

          const maybeFinish = () => {
            if (finishing || pending > 0) return;
            finishing = true;
            queueMicrotask(() => {
              if (aborted) {
                tx.error = txError;
                tx.onabort?.();
              } else {
                if (mode === 'readwrite') {
                  for (const [n, map] of staged) dbData.stores.get(n)!.rows = map;
                }
                tx.oncomplete?.();
              }
            });
          };
          // Handle empty transactions cleanly too.
          queueMicrotask(() => { if (pending === 0) maybeFinish(); });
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
