// A Gather link's credential, taken out of the address before anything else on the page can read it: this runs in
// <head>, ahead of every bundle, and before Next notes the address it started from (which it could put back later).
// It's kept for GatherInvite to take, once, and nowhere else.
declare global {
  interface Window { kilnGather?: string }
}

export const inviteHash = '#gather=';

export function gatherEarlyScript(): string {
  const hash = JSON.stringify(inviteHash);
  return `(function(){try{var h=location.hash;if(h.indexOf(${hash})===0){window.kilnGather=h.slice(${inviteHash.length});`
    + `history.replaceState(history.state,'',location.pathname+location.search)}}catch(e){}})();`;
}

/** The credential this page was opened with, or came to by its hash: taken once, and gone from the address. */
export function takeInvite(): string | undefined {
  let key = window.kilnGather;
  delete window.kilnGather;
  if (location.hash.startsWith(inviteHash)) {
    key = location.hash.slice(inviteHash.length);
    history.replaceState(history.state, '', location.pathname + location.search);
  }
  return key;
}
