// mini-media-player's artwork as the device run waits for it (#2939): lib/devicepage.mjs's mediaArtPending, which HA's
// page runs through the probe and Vitro's island pages run from the parity extension's own copy. Stub cards, no
// browser: node --test tools/vitro-parity/test (touches nothing).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { mediaArtPending } from '../lib/devicepage.mjs';

const CONTENT = readFileSync(fileURLToPath(new URL('../../../engines/engine-vitro/src/androidTest/assets/parity-extension/content.js', import.meta.url)), 'utf8');

const PICTURE = '/api/media_player_proxy/media_player.kitchen?token=x&cache=1';
const THUMB = 'url(data:image/jpeg;base64,AAAA)';

/** An animation on the card's shadow tree: its [target]'s classes, play state and iterations. */
function animation(classes, { playState = 'running', iterations = 1 } = {}) {
  return {
    playState,
    effect: { target: { classList: { contains: (c) => classes.includes(c) } }, getComputedTiming: () => ({ iterations }) },
  };
}

/**
 * mini-media-player 1.16.12 as the page has it: its player (`picture`, `hasArtwork`), its config's artwork and
 * adaptive_color, and its own state (`picture`, `thumbnail`, the extracted colors, Lit's update flags, the shadow tree's
 * animations).
 */
function card(opts = {}) {
  // An option given as undefined stays undefined (a default parameter would replace it): the card's state before it lands.
  const { artwork, adaptive, hasArtwork, picture, seen, thumbnail, fg, bg, updating, updated, animations } = {
    artwork: 'material', adaptive: false, hasArtwork: true, picture: PICTURE, seen: PICTURE, thumbnail: THUMB,
    fg: '#ffffff', bg: '#202020', updating: false, updated: true, animations: [], ...opts,
  };
  return {
    localName: 'mini-media-player', isConnected: true,
    config: { artwork, adaptive_color: adaptive },
    player: { picture, hasArtwork },
    picture: seen, thumbnail, foregroundColor: fg, backgroundColor: bg, isUpdatePending: updating, hasUpdated: updated,
    shouldExtractColors() { return this.config.artwork === 'material' || (!!this.config.adaptive_color && ['cover', 'full-cover', 'full-cover-fit'].includes(this.config.artwork)); },
    shadowRoot: { querySelectorAll: () => [], getAnimations: () => animations },
  };
}

/** A page holding [cards] (one root, each card's shadow root walked too). */
const page = (...cards) => ({ querySelectorAll: () => cards });

/** Images that decode when the test says: `asked` holds each one's src, `settle(i, ok)` decodes or fails it. */
function images() {
  const made = [];
  return {
    made,
    asked: () => made.map((m) => m.img.src),
    newImage: () => {
      const m = { img: {} };
      m.img.decode = () => new Promise((resolve, reject) => { m.resolve = resolve; m.reject = reject; });
      made.push(m);
      return m.img;
    },
    async settle(i, ok = true) { if (ok) made[i].resolve(); else made[i].reject(new Error('broken')); await new Promise((r) => setTimeout(r, 0)); },
  };
}

/** The probe once on [cards], with its own memo and images unless given. */
function probe(cards, memo = new WeakMap(), imgs = images()) {
  return mediaArtPending(page(...cards), memo, imgs.newImage);
}

test('a playing card with art to show and no thumbnail yet waits for the fetch', () => {
  // CI's b558: the island drew the default speaker on a plain card, settled, with the art's fetch not answered yet.
  const r = probe([card({ thumbnail: undefined })]);
  assert.equal(r.pending, 1);
  assert.deepEqual(r.cards, [{ wait: 'fetch', artwork: 'material' }]);
});

test("a thumbnail for the card's last picture is no thumbnail for the new one", () => {
  // computeArtwork takes the new picture first and sets its thumbnail only once the fetch answers.
  assert.equal(probe([card({ seen: '/old.jpg' })]).cards[0].wait, 'fetch');
});

test('a fetched thumbnail waits until its image decodes, asked once a thumbnail, and a broken one is done', async () => {
  const memo = new WeakMap();
  const imgs = images();
  const c = card();
  assert.equal(probe([c], memo, imgs).cards[0].wait, 'decode');
  assert.equal(probe([c], memo, imgs).cards[0].wait, 'decode');
  assert.deepEqual(imgs.asked(), ['data:image/jpeg;base64,AAAA']);
  await imgs.settle(0);
  assert.equal(probe([c], memo, imgs).pending, 0);
  // A new thumbnail is decoded again.
  c.thumbnail = 'url(data:image/png;base64,BBBB)';
  assert.equal(probe([c], memo, imgs).cards[0].wait, 'decode');
  assert.deepEqual(imgs.asked(), ['data:image/jpeg;base64,AAAA', 'data:image/png;base64,BBBB']);
  // One that fails to decode leaves the page nothing more to draw.
  await imgs.settle(1, false);
  assert.equal(probe([c], memo, imgs).pending, 0);
});

test("a card that can't make an image is done with its decode", () => {
  const r = mediaArtPending(page(card()), new WeakMap(), () => { throw new Error('no Image here'); });
  assert.equal(r.pending, 0);
});

/** A card whose thumbnail has decoded already, probed through the memo that says so. */
async function decoded(opts) {
  const memo = new WeakMap();
  const imgs = images();
  const c = card(opts);
  probe([c], memo, imgs);
  await imgs.settle(0);
  return (more = []) => probe([c, ...more], memo, imgs);
}

test('material and adaptive_color wait for the colors they take from the art; a failed extraction is done', async () => {
  // w150 artwork-material in b558: the art was in, its colors not yet.
  assert.equal((await decoded({ fg: undefined, bg: undefined }))().cards[0].wait, 'colors');
  assert.equal((await decoded({ artwork: 'cover', adaptive: true, fg: undefined }))().cards[0].wait, 'colors');
  assert.equal((await decoded({ fg: '', bg: '' }))().pending, 0);
  // Cover art without adaptive_color takes no colors.
  assert.equal((await decoded({ artwork: 'cover', fg: undefined }))().pending, 0);
});

test('a card with its art and colors set waits for Lit to draw them', async () => {
  assert.equal((await decoded({ updating: true }))().cards[0].wait, 'render');
  assert.equal((await decoded({ updated: false }))().cards[0].wait, 'render');
});

test("the art's fade-in still running is pending (material's 4 s), and a finished one, an endless one or another element's isn't", async () => {
  // HA's page runs material's 4 s fade-in until a capture's probe finishes it, longer than the 3 s the run keeps a
  // held count for; the island page finishes it within 100 ms.
  for (const cls of ['cover', 'cover-gradient', 'entity__artwork']) {
    assert.equal((await decoded({ animations: [animation([cls])] }))().cards[0].wait, 'fade', cls);
  }
  assert.equal((await decoded({ animations: [animation(['cover'], { playState: 'finished' })] }))().pending, 0);
  assert.equal((await decoded({ animations: [animation(['cover'], { iterations: Infinity })] }))().pending, 0);
  assert.equal((await decoded({ animations: [animation(['marquee'])] }))().pending, 0);
});

test('a card with no art to show waits for none: idle, off or artwork none', () => {
  // The player's own hasArtwork says (a picture, artwork not none, active and not idle).
  assert.equal(probe([card({ hasArtwork: false, thumbnail: undefined, fg: undefined })]).pending, 0);
  assert.equal(probe([Object.assign(card(), { player: undefined })]).pending, 0);
});

test('only connected mini-media-players count, each once, and the report names the first four', async () => {
  const done = await decoded();
  const waiting = Array.from({ length: 5 }, () => card({ thumbnail: undefined }));
  const gone = Object.assign(card({ thumbnail: undefined }), { isConnected: false });
  const other = { localName: 'hui-media-control-card', isConnected: true };
  const r = done([...waiting, gone, other]);
  assert.equal(r.pending, 5);
  assert.deepEqual(r.cards.map((c) => c.wait), [null, 'fetch', 'fetch', 'fetch']);
});

test("each card's shadow tree is walked: a mini-media-player inside another card counts", () => {
  const inner = card({ thumbnail: undefined });
  const host = { localName: 'hui-card', shadowRoot: { querySelectorAll: () => [inner] } };
  assert.equal(mediaArtPending(page(host), new WeakMap(), images().newImage).pending, 1);
});

/**
 * mini-media-player's own `computeArtwork` (1.16.12, as its bundle has it): the new picture is taken at once, the old
 * thumbnail kept until the fetch answers. [fetches] holds each fetch's resolver.
 */
class Player {
  constructor(fetches) { Object.assign(this, card()); this.fetches = fetches; }

  async computeArtwork() {
    const { picture: t, hasArtwork: e } = this.player;
    if (e && t !== this.picture) {
      this.picture = t;
      const got = await new Promise((resolve) => this.fetches.push(resolve));
      this.thumbnail = got || `url(${t})`;
    }
  }
}

test("a track change waits for its new art's fetch: the old thumbnail isn't the new picture's (#2944 review)", async () => {
  // computeArtwork sets `picture` before its fetch and `thumbnail` after: in between, the card has the new picture
  // and the old art, and a probe that took the old thumbnail as the new one would pass a capture with the old art.
  const fetches = [];
  const memo = new WeakMap();
  const imgs = images();
  // The element as it's registered may be a subclass of the class that has computeArtwork.
  const c = new (class extends Player {})(fetches);
  probe([c], memo, imgs);
  const wrapped = Player.prototype.computeArtwork;
  await imgs.settle(0);
  assert.equal(probe([c], memo, imgs).pending, 0, 'the first track drawn');
  assert.equal(Player.prototype.computeArtwork, wrapped, 'wrapped once, not again on each probe');
  // The next track: HA's state brings the new picture, and the card's next render starts its fetch.
  c.player = { picture: '/next.jpg', hasArtwork: true };
  const fetching = c.computeArtwork();
  assert.equal(c.picture, '/next.jpg');
  assert.equal(c.thumbnail, THUMB, 'the old art still up');
  assert.deepEqual(probe([c], memo, imgs).cards, [{ wait: 'fetch', artwork: 'material' }]);
  fetches[0]('url(data:image/jpeg;base64,NEXT)');
  await fetching;
  assert.deepEqual(probe([c], memo, imgs).cards, [{ wait: 'decode', artwork: 'material' }]);
  await imgs.settle(1);
  assert.equal(probe([c], memo, imgs).pending, 0, 'the new track drawn');
  // A render with no new picture starts no fetch, and waits for none.
  await c.computeArtwork();
  assert.equal(probe([c], memo, imgs).pending, 0);
});

/** [src] with its whitespace collapsed: the same tokens whatever the indent. */
const squash = (src) => src.replace(/\s+/g, ' ').trim();

test("the island pages' copy in the parity extension is the same signal, and safe in its template string", () => {
  const ours = mediaArtPending.toString();
  // content.js's island report is one template string: a backtick, a template slot or a backslash would change it.
  assert.ok(!/[`\\]|\$\{/.test(ours), 'mediaArtPending has no backtick, backslash or template slot');
  const start = CONTENT.indexOf('function mediaArtPending(');
  assert.ok(start > 0, 'content.js has the copy');
  const end = CONTENT.indexOf('\n    }\n', start) + '\n    }'.length;
  assert.equal(squash(CONTENT.slice(start, end)), squash(ours));
  // And the island report uses it, in its report.
  assert.match(CONTENT, /const art = mediaArtPending\(document, artMemo, \(\) => new Image\(\), artworkSampler\);/);
  assert.match(CONTENT, /mediaArtPending: art\.pending, mediaArt: art\.cards,/);
});

test('unreadable artwork still finishes decoding without a compositor sample', async () => {
  const memo = new WeakMap();
  const imgs = images();
  const c = card();
  const state = () => mediaArtPending(page(c), memo, imgs.newImage, () => { throw new Error('tainted canvas'); });
  assert.equal(state().pending, 1);
  await imgs.settle(0);
  assert.equal(state().pending, 0);
  assert.equal(memo.get(c).sample, undefined);
  assert.equal(imgs.made.length, 1);
});
