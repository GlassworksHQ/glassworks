// Patches or compares services.jar files off the page (servicesJar.ts asks, stock.ts answers).
import { loadCompressor } from '@glassworks/bootpatch';
import { isPatchedFrom, patchStockServicesJar } from '../stock';
import type { Answer, ServicesJarWork } from './servicesJar'; // types only: that file starts this one

type Question = { [K in keyof ServicesJarWork]: { op: K; args: Parameters<ServicesJarWork[K]> } }[keyof ServicesJarWork];

const answer = (q: Question): Promise<unknown> => (q.op === 'patch' ? patchStockServicesJar(...q.args) : isPatchedFrom(...q.args));

const post = (a: Answer) => { (self as unknown as Worker).postMessage(a); };

self.onmessage = (e: MessageEvent<Question>) => {
  // the compressor first: without it a good file would look refused, or not the same
  void loadCompressor().then(
    () => answer(e.data).then((done) => { post({ done }); }, (err: Error) => { post({ refused: err.message }); }),
    (err: Error) => { post({ unable: err.message }); },
  );
};
