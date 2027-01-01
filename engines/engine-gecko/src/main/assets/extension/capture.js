/* Glassworks helper (MIT). Built-in extension experiment, in Gecko's parent process. */
this.glassworksCapture = class extends ExtensionAPI {
  getAPI(context) {
    // No parent-side receiver or capabilities for web processes. The child can only
    // end its own capture. Register once, even if the event page goes idle.
    if (!this.registered) {
      ChromeUtils.registerWindowActor("GlassworksCapture", {
        allFrames: true,
        safeForUntrustedWebProcess: true,
        remoteTypes: ["web"],
        child: { esModuleURI: "resource://android/assets/extension/CaptureChild.sys.mjs" },
      });
      this.registered = true;
    }
    async function stopFrame(frame) {
      // Send all requests before waiting. A frame that just navigated or went
      // away mustn't prevent a sibling in another process from stopping.
      const children = frame.children.map(stopFrame);
      const actor = frame.currentWindowGlobal?.getActor("GlassworksCapture");
      await Promise.all([actor?.sendQuery("Stop"), ...children]);
    }
    return {
      glassworksCapture: {
        async stop(tabId) {
          await stopFrame(context.extension.tabManager.get(tabId).browser.browsingContext);
        },
      },
    };
  }

  onShutdown() {
    if (this.registered) ChromeUtils.unregisterWindowActor("GlassworksCapture");
  }
};
