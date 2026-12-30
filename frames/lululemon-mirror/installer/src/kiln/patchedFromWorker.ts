// Compares two services.jar files off the page (patchedFrom.ts asks, stock.ts answers).
import { isPatchedFrom } from '../stock';

self.onmessage = (e: MessageEvent<{ original: Uint8Array; got: Uint8Array }>) => {
  void isPatchedFrom(e.data.original, e.data.got).then((yes) => (self as unknown as Worker).postMessage(yes));
};
