/* global ExtensionAPI, ChromeUtils */
/* Glassworks helper (MIT). Built-in extension experiment, in Gecko's parent process. */
this.glassworksCapture = class extends ExtensionAPI {
  // Keep the result across event page sleeps. A late retry from a cached document
  // must never stop a new stream in the same tab.
  stops = new WeakMap();

  getAPI(context) {
    // No parent-side receiver or capabilities for web processes. The child can only
    // end its own capture. Register once, even if the event page goes idle.
    if (!this.registered) {
      ChromeUtils.registerWindowActor("GlassworksCapture", {
        allFrames: true,
        safeForUntrustedWebProcess: true,
        // Gecko matches prefixes, including webIsolated and webCOOP+COEP.
        remoteTypes: ["web"],
        child: { esModuleURI: "resource://android/assets/extension/CaptureChild.sys.mjs" },
      });
      this.registered = true;
    }
    async function stopFrame(frame) {
      // Send all requests before waiting. A frame that just navigated or went
      // away mustn't prevent a sibling in another process from stopping.
      const stopHere = async () => {
        const current = frame.currentWindowGlobal;
        if (!current) return; // no document
        try {
          await current.getActor("GlassworksCapture").sendQuery("Stop");
        } catch (error) {
          // A destroyed window no longer owns a capture. A live one must answer.
          if (frame.currentWindowGlobal === current) throw error;
        }
      };
      await Promise.all([stopHere(), ...frame.children.map(stopFrame)]);
    }
    const stops = this.stops;
    return {
      glassworksCapture: {
        stop(tabId, request) {
          const { browser } = context.extension.tabManager.get(tabId);
          const previous = stops.get(browser);
          if (previous && request < previous.request) return Promise.resolve(true);
          if (previous?.request === request && previous.result) return previous.result;
          const stop = { request };
          stops.set(browser, stop);
          stop.result = stopFrame(browser.browsingContext).then(() => true, error => {
            stop.result = null;
            throw error;
          });
          return stop.result;
        },
      },
    };
  }

  onShutdown() {
    if (this.registered) ChromeUtils.unregisterWindowActor("GlassworksCapture");
  }
};
