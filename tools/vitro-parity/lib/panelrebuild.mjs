/**
 * What the device run says when the parity extension had HA's panel make its cards again (engine-vitro's androidTest
 * parity-extension/content.js, rebuildStalePanel; #5191): the web dump's `panelRebuild`, with the screen's [cases]. In the
 * log and the job's summary every time, so that how often HA's page needs it stays in sight. Null when it didn't.
 */
export function panelRebuildNote(batch, cases, rebuild) {
  if (!rebuild) return null;
  const end = rebuild.repaired ? 'they are from the current one now' : 'they are still from the older one';
  return `${batch} (${cases.join(', ')}): Home Assistant's /${rebuild.panel} panel kept the cards of an older config, rebuilt once ` +
    `after ${rebuild.ms} ms (#5191); ${end}`;
}
