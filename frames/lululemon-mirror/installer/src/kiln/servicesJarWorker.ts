// Patches or compares services.jar files off the page (servicesJar.ts asks, stock.ts answers).
import { loadCompressor } from '@glassworks/bootpatch';
import { isPatchedFrom, patchStockServicesJar } from '../stock';
import type { Answer, ServicesJarWork } from './servicesJar'; // types only: that file starts this one

const work: ServicesJarWork = { patch: patchStockServicesJar, patchedFrom: isPatchedFrom };

const post = (a: Answer) => (self as unknown as Worker).postMessage(a);

self.onmessage = (e: MessageEvent<{ op: keyof ServicesJarWork; args: unknown[] }>) => {
  const { op, args } = e.data;
  // the compressor first: without it a good file would look refused, or not the same
  void loadCompressor().then(
    () => (work[op] as (...x: unknown[]) => Promise<unknown>)(...args).then((done) => post({ done }), (err: Error) => post({ refused: err.message })),
    (err: Error) => post({ unable: err.message }),
  );
};
