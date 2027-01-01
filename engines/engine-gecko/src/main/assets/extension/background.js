/* global browser */
/* Glassworks helper (MIT). Gecko starts an event page at every launch if it
 * has no persisted listeners. Check the experiment at install time. Gecko
 * persists onInstalled, so on later launches the first stop wakes this page.
 * It doesn't persist onMessage alone. */
browser.runtime.onInstalled.addListener(() => {
  if (typeof browser.glassworksCapture?.stop !== "function") console.error("Missing capture API");
});

// Only the built-in content script can send this. Use Gecko's sender, never a tab named in the message.
browser.runtime.onMessage.addListener((message, sender) => {
  if (message?.type === "stopCapture" && Number.isSafeInteger(message.request) && sender.tab && sender.frameId === 0) {
    return browser.glassworksCapture.stop(sender.tab.id, message.request);
  }
});
