/* Glassworks helper (MIT). Only this extension's content script can send this message.
 * Use Gecko's sender, never a tab or window named in the message. */
browser.runtime.onMessage.addListener((message, sender) => {
  if (message === "stopCapture" && sender.tab && sender.frameId === 0) {
    return browser.glassworksCapture.stop(sender.tab.id).then(() => true);
  }
});
