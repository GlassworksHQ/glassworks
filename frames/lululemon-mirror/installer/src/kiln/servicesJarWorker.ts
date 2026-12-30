// Patches or compares services.jar files off the page (servicesJar.ts asks, stock.ts answers).
import { servicesJarWork, type Answer, type ServicesJarWork } from './servicesJar';

const post = (a: Answer) => (self as unknown as Worker).postMessage(a);

self.onmessage = (e: MessageEvent<{ op: keyof ServicesJarWork; args: unknown[] }>) => {
  const { op, args } = e.data;
  void (servicesJarWork[op] as (...x: unknown[]) => Promise<unknown>)(...args).then((done) => post({ done }), (err: Error) => post({ refused: err.message }));
};
