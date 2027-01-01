#!/usr/bin/env node
// Points a subdomain's incoming mail at Gather's Worker, for answers by email (src/mail-in.mjs), and touches nothing else
// of the zone. Without --go it only reads and says what it would do. Every DNS record is saved first. If turning it on
// changed the zone's own mail or took a record away, that is put back at once, the zone's own mail first. A run that was
// cut off can't do that any more, so the next one stops when the zone's own mail isn't as it should be.
//
//   node …/route-answers.mjs --zone example.com --domain help.example.com < token-file
//   … --go     does it
//   … --undo   puts the subdomain's incoming mail back as it was before the first run. Never the zone's own mail: that
//              may have changed on purpose since, so it only says what is different there
//
// What it saves goes to dns-records.jsonl in the folder it is started in, one line for each event. So start it in a private
// folder, and always the same one. A record it doesn't know is somebody else's. It says so and leaves it. The token comes on
// stdin, never as an argument. It needs, for this one zone only:
// Zone: Read, DNS: Edit, Zone Settings: Edit, Email Routing Rules: Edit.
import { appendFileSync, chmodSync, existsSync, readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { parseArgs } from 'node:util';

const api = 'https://api.cloudflare.com/client/v4';
/** Who gets mail at the subdomain: answers, and the address our mails come from. Cloudflare bounces all others. */
const names = ['reply', 'hi'];
/** Cloudflare's signing key for forwarded mail. It may add it at the top of the zone. It is a name of its own there. */
const ownKey = /^cf\d{4}-\d+\._domainkey\./;
const nameOf = (r) => String(r.name ?? '').toLowerCase().replace(/\.$/, '');
const keyOf = (r) => [r.type, nameOf(r), r.priority ?? '', r.content].join(' ');
const isSpf = (r) => r.type === 'TXT' && /^"?v=spf1\b/i.test(r.content);
const isMail = (r) => r.type === 'MX' || isSpf(r);
/** What Email Routing adds, whoever turned it on. */
const isCloudflares = (r) =>
  (r.type === 'MX' && /\.mx\.cloudflare\.net\.?$/i.test(r.content)) ||
  (isSpf(r) && /\sinclude:_spf\.mx\.cloudflare\.net[\s"]/i.test(r.content + ' ')) ||
  (r.type === 'TXT' && ownKey.test(nameOf(r)));
/** What Email Routing leaves at the top of a zone when it took over the zone's own mail. */
const tookOver = (r) => isCloudflares(r) || (isSpf(r) && /_spf\.mx\.cloudflare\.net/i.test(r.content));
/** Mail records in full, because somebody may have to type them in. */
const shown = (r) => `${r.type} ${r.name} ${r.priority === undefined ? '' : r.priority + ' '}${isMail(r) ? r.content : String(r.content ?? '').slice(0, 90)}`;

export function difference(before, after) {
  const had = new Set(before.map(keyOf)),
    has = new Set(after.map(keyOf));
  return { added: after.filter((r) => !had.has(keyOf(r))), gone: before.filter((r) => !has.has(keyOf(r))) };
}

/** An error is `clear` when Cloudflare said no. After any other, it may still do what it was asked. */
export function client(token, ask = fetch) {
  return async (method, path, body) => {
    const r = await ask(api + path, { method, headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' }, body: body && JSON.stringify(body), signal: AbortSignal.timeout(30_000) });
    const answer = await r.json().catch(() => undefined);
    if (!r.ok || !answer || answer.success === false) {
      const error = Error(`${method} ${path}: ${r.status} ${(answer?.errors ?? []).map((e) => `${e.code} ${e.message}`).join('; ')}`);
      throw Object.assign(error, { clear: !!answer && r.status < 500 && r.status !== 408 });
    }
    return answer;
  };
}

/** A whole list, page by page. Not every list says how many pages it has, but then it says how long it is. */
async function everything(call, path, size) {
  const all = [];
  for (let page = 1; ; page++) {
    const { result, result_info: info } = await call('GET', `${path}?per_page=${size}&page=${page}`);
    all.push(...result);
    if (!result.length || !(page < info?.total_pages || all.length < info?.total_count)) return all;
  }
}

/** In the folder this is started in. Lines are only ever added. */
const file = 'dns-records.jsonl';
const placeOf = ({ line }) => `${file}, line ${line}`;
/** `before` and `undo` are written before anything is changed, `after` when a run got to its end. */
const isSaved = (e) =>
  ['before', 'after', 'undo'].includes(e?.event) &&
  [e.run, e.zone, e.domain].every((value) => typeof value === 'string') &&
  Array.isArray(e.records) &&
  e.records.every((r) => typeof r?.type === 'string' && typeof r.name === 'string') &&
  (e.event !== 'before' || (Array.isArray(e.rules) && typeof e.subaddress === 'boolean'));
const parsed = (text) => {
  try {
    return JSON.parse(text);
  } catch {
    // The caller says which line it is.
  }
};

/** Everything that was saved here. One line that can't be read is a reason to stop: it may be the one that matters. */
export function readSaved() {
  if (!existsSync(file)) return [];
  const lines = readFileSync(file, 'utf8').split('\n');
  // Each line ends with a line break, so after the last one there is nothing, or a line that was cut off.
  const all = lines.at(-1) === '' ? lines.slice(0, -1) : lines;
  return all.map((text, i) => {
    const entry = i < lines.length - 1 && parsed(text);
    if (isSaved(entry)) return { ...entry, line: i + 1 };
    throw Error(
      `${file}, line ${i + 1} of ${all.length}, is damaged or only half written. Nothing was changed. Copy the file, then look at that line. ` +
        'If it is the last one, the run that wrote it was cut off right there, and the line can be deleted.',
    );
  });
}

/** Adds one line, for its owner's eyes only, and returns where. It is on the disk before anything else happens. */
export function keep(entry) {
  const text = JSON.stringify(entry);
  appendFileSync(file, '', { mode: 0o600 });
  chmodSync(file, 0o600);
  appendFileSync(file, text + '\n', { flush: true });
  const lines = readFileSync(file, 'utf8').split('\n');
  if (lines.at(-2) !== text || lines.at(-1)) throw Error(`${file} doesn't end with what was just written to it.`);
  return placeOf({ line: lines.length - 1 });
}

/**
 * `saved` is what `readSaved` found, `save` is `keep`. `say` prints, `pause` waits. Resolves to whether the subdomain is as
 * it should be.
 */
export async function route({ call, zone, domain, worker, go, undo, saved = [], save, say, pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms)) }) {
  if (!domain.endsWith('.' + zone)) throw Error('This is only for a subdomain of ' + zone + '. The zone itself has mail of its own.');
  const addresses = names.map((name) => name + '@' + domain);
  const found = (await call('GET', '/zones?name=' + encodeURIComponent(zone))).result.filter((z) => z.name === zone);
  if (found.length !== 1) throw Error('The token sees no zone ' + zone + '.');
  const { id } = found[0];
  const at = `/zones/${id}/email/routing`;
  const records = () => everything(call, `/zones/${id}/dns_records`, 100);
  const allRules = () => everything(call, at + '/rules', 50);
  const ruleId = (rule) => rule.id ?? rule.tag;
  const goesTo = (rule, address) => rule.matchers?.some((m) => m.value?.toLowerCase() === address);
  const isOurs = (rule) => rule.actions?.some((a) => a.type === 'worker' && a.value?.includes(worker));

  const atDomain = (r) => nameOf(r) === domain;
  const within = (r) => atDomain(r) || nameOf(r).endsWith('.' + domain);
  const ownMail = (r) => nameOf(r) === zone && isMail(r);
  const isZoneKey = (r) => r.type === 'TXT' && ownKey.test(nameOf(r)) && nameOf(r).replace(ownKey, '') === zone;
  const ownMailChange = (saved, now) => difference(saved.filter(ownMail), now.filter(ownMail));

  /**
   * Mail records somebody put where `r` was. Both together would break it, so then `r` isn't put back. But the zone's own MX
   * always is.
   */
  function inPlaceOf(saved, now) {
    const strange = difference(saved, now).added.filter((r) => isMail(r) && !isCloudflares(r));
    return (r) => (isMail(r) && !(r.type === 'MX' && nameOf(r) === zone) ? strange.filter((s) => nameOf(s) === nameOf(r) && s.type === r.type) : []);
  }

  /** One step back. It tells what it did, and a failure doesn't keep the others from happening. */
  async function step(what, act) {
    try {
      await act();
      if (what) say(what);
      return true;
    } catch (error) {
      say('! ' + error.message);
      return false;
    }
  }
  /**
   * Makes the records that `mine` is about what `saved` says, again and again until they are. It takes away only what
   * Email Routing adds. Mail records beside one that neither knows would break it, so there it writes nothing. But the
   * zone's own MX always comes back: that is where its mail arrives.
   *
   * Cloudflare's MX goes even while the old one can't be put back. At the zone itself Cloudflare has no rule for anybody, so
   * it refuses every mail for good. Without any MX, most servers try again for days. At the subdomain it makes no difference
   * to senders, because our rules go too. And Cloudflare may not let another server's MX in beside its own.
   */
  async function putBack(saved, mine, lock, rounds = 5) {
    for (let round = 0; round < rounds; round++) {
      if (round) await pause(1000 * 2 ** round);
      let now;
      if (!(await step('', async () => (now = await records())))) continue;
      const { added, gone } = difference(saved, now);
      const others = inPlaceOf(saved, now);
      const missing = gone.filter((r) => mine(r) && !others(r).length),
        extra = added.filter((r) => mine(r) && isCloudflares(r));
      if (!missing.length && !extra.length) return;
      let good = true;
      // First what is missing, so that there is no moment without any if that works.
      for (const r of missing) {
        const { type, name, content, priority, ttl, proxied, comment, tags, data } = r;
        good = (await step('Put back: ' + shown(r), () => call('POST', `/zones/${id}/dns_records`, { type, name, content, priority, ttl, proxied, comment, tags, data }))) && good;
      }
      for (const r of extra) good = (await step('Took away: ' + shown(r), () => call('DELETE', `/zones/${id}/dns_records/${r.id}`))) && good;
      // Email Routing may lock the records it made.
      if (!good) await step('', () => call('PATCH', at + '/dns', lock));
    }
  }
  /**
   * The last and loudest words of a run: what somebody has to add by hand. The zone's own mail comes first. Not what has
   * `others` in its place: to add it beside them would break both.
   */
  function byHand(missing, sure = true, others = () => []) {
    for (const r of missing.filter((r) => (ownMail(r) || within(r)) && others(r).length))
      say(`! Don't just add ${shown(r)}. Somebody put this there instead, and only one of the two can stay: ${others(r).map(shown).join(', ')}`);
    const free = missing.filter((r) => !others(r).length);
    const first = free.filter(ownMail),
      list = [...first, ...free.filter((r) => within(r))];
    if (!list.length) return;
    say(`!!! ${sure ? 'THESE ARE STILL MISSING. ADD THEM BY HAND NOW' : 'LOOK NOW WHETHER THESE ARE THERE, AND ADD WHAT IS MISSING BY HAND'}, at Cloudflare under DNS > Records${first.length ? `. Until then, mail to ${zone} may not arrive` : ''}:`);
    for (const r of list) say(`!!!   ${shown(r)}`);
  }
  /** Rules that weren't there, and plus addresses. Those are for the whole zone, so they stay while a newer rule may need them. */
  async function settingsBack({ rules, subaddress }) {
    for (let round = 0; round < 3; round++) {
      if (round) await pause(1000 * 2 ** round);
      let newer;
      let good = await step('', async () => {
        const all = await allRules();
        newer = all.filter((rule) => !rules.includes(ruleId(rule)) && rule.enabled !== false && !addresses.some((a) => goesTo(rule, a)) && rule.matchers?.some((m) => m.value));
        for (const rule of all)
          if (isOurs(rule) && addresses.some((a) => goesTo(rule, a)) && !rules.includes(ruleId(rule)))
            await call('DELETE', at + '/rules/' + ruleId(rule)).then(() => say('Took away: the rule for ' + rule.matchers[0].value));
      });
      if (!subaddress && newer?.length) say('! Plus addresses stay on for the zone. This rule may need them: ' + newer.map((rule) => rule.matchers.find((m) => m.value).value).join(', '));
      else if (!subaddress && newer)
        good = (await step('', async () => {
          if (!(await call('GET', at)).result?.support_subaddress) return;
          await call('PATCH', at, { support_subaddress: false });
          say('Turned off: plus addresses');
        })) && good;
      if (good) return true;
    }
    return false;
  }

  const before = await records();
  // Whatever did this, it must not be taken for the zone's own mail, and there is no telling here what was there before.
  const own = before.filter(ownMail);
  const isBroken = (mail) => [
    ...mail.filter(tookOver).map((r) => `The mail of ${zone} itself is changed to Cloudflare: ` + shown(r)),
    ...(mail.filter(isSpf).length > 1 ? [zone + ' has more than one SPF record, so none of them counts.'] : []),
  ];
  const broken = isBroken(own);
  const mineOf = (event) => saved.filter((e) => e.event === event && e.zone === zone && e.domain === domain);
  const [first] = mineOf('before');
  const repair = `Compare DNS > Records with ${first ? 'the FIRST saved line, ' + placeOf(first) : 'what was there before the first run'}, and put the MX and SPF records of ${zone} back by hand as they are there.`;
  const onPurpose = 'If you changed them on purpose since, ';

  const settings = (await call('GET', at)).result;
  const rules = await allRules();
  const now = { run: new Date().toISOString(), zone, domain, rules: rules.map(ruleId), subaddress: !!settings?.support_subaddress, records: before };

  if (undo) {
    if (!first) throw Error(`No run for ${domain} is saved in ${file} in this folder. Start this where the first run was started.`);
    say(`Going back to ${placeOf(first)}, saved at ${first.run}.`);
    // Only the subdomain's own incoming mail. What else is at it, somebody may have changed since.
    const mine = (r) => (atDomain(r) && isMail(r)) || (within(r) && isCloudflares(r));
    const report = (records) => {
      const change = difference(first.records, records);
      const own = ownMailChange(first.records, records);
      for (const r of change.added.filter(mine)) say((isCloudflares(r) ? '- ' : '! not saved there, so it stays: ') + shown(r));
      for (const r of change.gone.filter(mine)) say('+ ' + shown(r));
      for (const r of own.gone) say(`! ${zone} had this then, and it isn't put back: ` + shown(r));
      for (const r of own.added) say(`! ${zone} has this now, and it stays: ` + shown(r));
      for (const r of change.added) if (!within(r) && ownKey.test(nameOf(r))) say('  Cloudflare’s key stays too. It does no harm: ' + shown(r));
      return !change.added.some(mine) && !change.gone.some(mine);
    };
    report(before);
    // This is about the subdomain only, so it can go on. But it isn't the most urgent thing then.
    if (broken.length) for (const line of [...broken, repair]) say('! ' + line);
    if (!go) return say('Nothing was changed. Add --go to do it.') ?? true;
    say('Saved every record as it is now to ' + save({ event: 'undo', ...now }));
    await putBack(first.records, mine, { name: domain });
    const set = await settingsBack(first);
    say('Now:');
    let after;
    await step('', async () => (after = await records()));
    if (!after) {
      say('Not everything could be checked.');
      byHand(first.records.filter((r) => ownMail(r) || mine(r)), false);
      return false;
    }
    const done = report(after) && set;
    const change = ownMailChange(first.records, after);
    const wrong = isBroken(after.filter(ownMail));
    const same = !change.added.length && !change.gone.length && !wrong.length;
    say(!done ? 'Not everything could be put back. See above.' : `The incoming mail of ${domain} is as it was${same ? '.' : `, but the mail of ${zone} itself isn't as it should be.`}`);
    say(`Cloudflare may still list ${domain} under Email Routing > Settings > Subdomains. It can go there by hand.`);
    if (!same) {
      for (const line of [...wrong, repair]) say('! ' + line);
      say(onPurpose + 'they can stay.');
    }
    byHand(difference(first.records, after).gone.filter(mine), true, inPlaceOf(first.records, after));
    return done && same;
  }

  if (!first) say(`No run for ${domain} is saved in ${file} in this folder. If there was one, stop, and start this where it was started.`);
  const ended = new Set(mineOf('after').map((e) => e.run));
  for (const e of mineOf('before')) {
    if (e !== first && ended.has(e.run)) continue;
    say(ended.has(e.run) ? `The first run saved ${placeOf(e)}.` : `An earlier run didn't get to its end. It saved ${placeOf(e)}.`);
    const { added, gone } = ownMailChange(e.records, before);
    for (const r of gone) broken.push(`${zone} had this in line ${e.line}: ` + shown(r));
    for (const r of added) broken.push(`${zone} didn't have this in line ${e.line}: ` + shown(r));
  }
  if (broken.length) {
    for (const line of [...broken, repair]) say('! ' + line);
    if (first) say(onPurpose + `rename ${file} and keep it: going back needs it.`);
    say('Nothing was changed.');
    return false;
  }

  const wanted = (await call('GET', at + '/dns?subdomain=' + encodeURIComponent(domain))).result;
  const list = (Array.isArray(wanted) ? wanted : [...(wanted?.record ?? []), ...(wanted?.records ?? [])]).map((r) => ({ ...r, name: r.name ?? '(no name)', content: r.content ?? '' }));
  const replaced = before.filter((r) => atDomain(r) && r.type === 'MX' && !isCloudflares(r));
  const isOn = before.some((r) => atDomain(r) && r.type === 'MX' && isCloudflares(r));
  const without = addresses.filter((address) => !rules.some((rule) => goesTo(rule, address)));
  say(`Zone ${zone}: ${before.length} records. Its own mail stays as it is:`);
  for (const r of own) say('  ' + shown(r));
  say(`For ${domain}, this would change:`);
  for (const r of replaced) say('- ' + shown(r));
  for (const r of difference(before, list).added) say('+ ' + shown(r) + (isZoneKey(r) ? '  (harmless, for forwarding)' : ''));
  say(settings?.support_subaddress ? '  Plus addresses are on already.' : '+ plus addresses on, for the zone');
  for (const address of addresses) say(without.includes(address) ? `+ rule: ${address} → Worker ${worker}` : `  There is a rule for ${address} already.`);
  if (isOn) say(`  ${domain} is on at Cloudflare already, maybe from a run that was cut off. To go back, start this with --undo where that run was started.`);

  // Anything that isn't as expected is a reason to stop before the first change.
  const wrong = [];
  if (!before.some((r) => nameOf(r) === zone && r.type === 'MX')) wrong.push(zone + ' has no MX record. Check that the token sees all of the zone.');
  if (before.some((r) => atDomain(r) && isSpf(r) && !isCloudflares(r))) wrong.push(domain + ' has an SPF record already. A second one would break both.');
  if (before.some((r) => atDomain(r) && r.type === 'CNAME')) wrong.push(domain + ' is a CNAME, so it can have no records of its own.');
  if (!isOn && !list.some((r) => atDomain(r) && r.type === 'MX' && isCloudflares(r))) wrong.push(`Cloudflare doesn't say which MX records ${domain} would get.`);
  for (const r of list) if (!within(r) && !isZoneKey(r)) wrong.push(`Cloudflare wants to change something outside ${domain}: ` + shown(r));
  for (const r of list) if (within(r) && !isCloudflares(r)) wrong.push('Cloudflare wants to add something unexpected: ' + shown(r));
  for (const address of addresses) if (rules.some((rule) => goesTo(rule, address) && !isOurs(rule))) wrong.push('The rule for ' + address + ' goes somewhere else.');
  for (const address of addresses) if (rules.some((rule) => goesTo(rule, address) && isOurs(rule) && rule.enabled === false)) wrong.push('The rule for ' + address + ' is turned off. Turn it on at Cloudflare, or delete it there.');
  if (wrong.length) {
    for (const reason of wrong) say('! ' + reason);
    say('Nothing was changed.');
    return false;
  }
  if (isOn && !replaced.length && settings?.support_subaddress && !without.length) {
    say('This is all set up already. Nothing was changed.');
    return true;
  }
  if (!go) {
    say('Nothing was changed. Add --go to do it.');
    return true;
  }

  const place = save({ event: 'before', ...now });
  say('Saved every record to ' + place);
  // What is saved has to be what is there, or nothing could be put back.
  const last = difference(before, await records());
  if ([...last.added, ...last.gone].some((r) => ownMail(r) || within(r))) {
    say('! Somebody changed the records just now. Nothing was changed by this.');
    return false;
  }

  /** What has to be undone, and what is new but somebody else's. */
  const check = async () => {
    const after = await records();
    const change = difference(before, after);
    const old = new Set(replaced.map(keyOf));
    const bad = [
      ...change.gone.filter((r) => !old.has(keyOf(r))).map((r) => 'gone: ' + shown(r)),
      ...change.added.filter((r) => ownMail(r) || (atDomain(r) && isMail(r) && !isCloudflares(r))).map((r) => 'added: ' + shown(r)),
    ];
    return { after, change, bad, strange: change.added.filter((r) => !isCloudflares(r)) };
  };
  let asked = false,
    // Whatever it answers, short of a clear no, Cloudflare may still be at it.
    pending = false;
  const watch = async (look) => {
    say('Cloudflare may still be changing something. Watching the records for a minute…');
    for (let i = 0; i < 12; i++) {
      await pause(5000);
      await look();
    }
  };
  const again = `Wait five minutes, then compare DNS > Records with ${first ? placeOf(first) : place} again, the MX and SPF records of ${zone} first.`;
  try {
    for (const r of replaced) await call('DELETE', `/zones/${id}/dns_records/${r.id}`);
    if (!isOn) {
      asked = pending = true;
      await call('POST', at + '/dns', { name: domain }).catch((error) => {
        pending = !error.clear;
        throw error;
      });
      const { bad, after } = await check();
      if (bad.length) throw Object.assign(Error(bad.join('\n  ')), { clear: true });
      if (!after.some((r) => atDomain(r) && r.type === 'MX' && isCloudflares(r))) throw Error('Cloudflare added no MX record for ' + domain);
    }
    if (!now.subaddress) await call('PATCH', at, { support_subaddress: true });
    for (const address of without)
      await call('POST', at + '/rules', { name: 'Gather: ' + address.split('@')[0], enabled: true, matchers: [{ type: 'literal', field: 'to', value: address }], actions: [{ type: 'worker', value: [worker] }] });
    // One look that fails is no reason to undo it all. The last one, below, has to work.
    await watch(async () => {
      const seen = await check().catch((error) => void say('! ' + error.message));
      if (seen?.bad.length) throw Object.assign(Error(seen.bad.join('\n  ')), { clear: true });
    });
    const { bad, after, change, strange } = await check();
    if (bad.length) throw Object.assign(Error(bad.join('\n  ')), { clear: true });
    say('Saved the new ones to ' + save({ event: 'after', run: now.run, zone, domain, records: after }));
    say('What changed:');
    for (const r of change.gone) say('- ' + shown(r));
    for (const r of change.added) if (!strange.includes(r)) say('+ ' + shown(r));
    for (const r of strange) say('! New meanwhile, and not by this. It stays: ' + shown(r));
    say(`Done. ${zone}'s own MX and SPF records are as before.`);
    say(again);
    return true;
  } catch (error) {
    say('! ' + error.message);
    say('Putting back what this changed…');
    // The zone's own mail first, and only if it was our call that can have changed it.
    const back = async (rounds) => {
      if (asked) await putBack(before, ownMail, {}, rounds);
      await putBack(before, (r) => within(r) || (asked && isZoneKey(r)), { name: domain }, rounds);
    };
    await back();
    let set = await settingsBack(now);
    const unsure = pending || !error.clear;
    if (unsure) {
      await watch(() => back(1));
      await back();
      set = await settingsBack(now);
    }
    let left, others;
    await step('', async () => {
      const after = await records();
      left = difference(before, after);
      others = inPlaceOf(before, after);
    });
    const all = left && [...left.gone.map((r) => ['missing', r]), ...left.added.map((r) => ['new', r])];
    for (const [what, r] of all ?? []) say(`! still different, ${what}: ` + shown(r));
    const done = !!all && set && !all.some(([what, r]) => what === 'missing' || ownMail(r) || isCloudflares(r) || (atDomain(r) && isMail(r)));
    if (done && unsure) say(`Right now ${all.length ? 'what this changed' : 'everything'} is as it was. But Cloudflare may still change something.`);
    else if (done) say(all.length ? 'What this changed is as it was. The rest above is somebody else’s, and stays.' : 'Everything is as it was.');
    else say('NOT everything could be put back. ' + (first ? placeOf(first) : place) + ' has every record. Compare it with DNS > Records at Cloudflare now.');
    if (unsure) say(again);
    if (done && !unsure && /\b2008\b/.test(error.message)) say(`Cloudflare won't take the mail of ${domain} while another server takes that of ${zone}. Nothing has to be repaired.`);
    if (left) byHand(left.gone, true, others);
    else byHand(before.filter((r) => ownMail(r) || (within(r) && isMail(r))), false);
    return false;
  }
}

async function main() {
  const { values: o } = parseArgs({
    options: { zone: { type: 'string' }, domain: { type: 'string' }, worker: { type: 'string', default: 'glassworks-gather' }, undo: { type: 'boolean', default: false }, go: { type: 'boolean', default: false } },
  });
  if (!o.zone || !o.domain) throw Error('Needs --zone and --domain.');
  if (process.stdin.isTTY) throw Error('Give the token on stdin: … < token-file');
  const token = readFileSync(0, 'utf8').trim();
  if (!/^[\w-]{20,200}$/.test(token)) throw Error('That is no Cloudflare API token.');
  const good = await route({ call: client(token), zone: o.zone.toLowerCase(), domain: o.domain.toLowerCase(), worker: o.worker, go: o.go, undo: o.undo, saved: readSaved(), save: keep, say: (line) => console.log(line) });
  if (!good) process.exitCode = 1;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href)
  main().catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
