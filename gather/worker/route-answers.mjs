#!/usr/bin/env node
// Points a subdomain's incoming mail at Gather's Worker, for answers by email (src/mail-in.mjs), and touches nothing else
// of the zone. Without --go it only reads and says what it would do. Every DNS record is saved first. If turning it on
// changed the zone's own mail or took a record away, that is put back at once, the zone's own mail first. A run that was
// cut off can't do that any more, so the next one stops when the zone's own mail isn't as it should be.
//
//   node route-answers.mjs --zone example.com --domain help.example.com --save ~/private-folder < token-file
//   … --go            does it
//   … --undo FILE     what FILE, saved by --go, says about the subdomain's incoming mail. Never the zone's own mail:
//                     that may have changed on purpose since, so it only says what is different there
//
// A record it doesn't know is somebody else's. It says so and leaves it. The token comes on stdin or from --token-file,
// never as an argument. It needs, for this one zone only:
// Zone: Read, DNS: Edit, Zone Settings: Edit, Email Routing Rules: Edit.
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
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
const shown = (r) => `${r.type} ${r.name} ${r.priority === undefined ? '' : r.priority + ' '}${String(r.content ?? '').slice(0, 90)}`;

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

async function allRecords(call, id) {
  const records = [];
  for (let page = 1; ; page++) {
    const { result, result_info: info } = await call('GET', `/zones/${id}/dns_records?per_page=100&page=${page}`);
    records.push(...result);
    if (!info || page >= (info.total_pages ?? 1)) return records;
  }
}

/** What the first run saved in this folder before it began, and every later one that didn't get to its end (`open`). */
export function savedBefore(folder, domain) {
  if (!existsSync(folder)) return [];
  const files = readdirSync(folder).filter((name) => name.startsWith(domain + '-'));
  const isOpen = (name) => !files.includes(name.replace(/before\.json$/, 'after.json'));
  const all = files.filter((name) => name.endsWith('-before.json')).sort();
  return all.filter((name, i) => !i || isOpen(name)).map((name) => {
    const file = join(folder, name);
    try {
      const { zone, records } = JSON.parse(readFileSync(file, 'utf8'));
      if (zone && Array.isArray(records)) return { file, zone, records, open: isOpen(name) };
    } catch {
      // The same as a file that says something else.
    }
    throw Error(`${file} can't be read. Look at it, and move it away if nothing is in it.`);
  });
}

/** Keeps a private file, and has it on the disk before anything is changed. */
export function keep(folder, name, text) {
  mkdirSync(folder, { recursive: true, mode: 0o700 });
  const file = join(folder, name);
  writeFileSync(file, text, { mode: 0o600, flag: 'wx', flush: true });
  return file;
}

/**
 * `save(name, text)` keeps a private file and returns where. `earlier` is what `savedBefore` found. `say` prints, `pause`
 * waits. Resolves to whether the subdomain is as it should be.
 */
export async function route({ call, zone, domain, worker, go, undo, earlier = [], save, say, pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms)) }) {
  if (!domain.endsWith('.' + zone)) throw Error('This is only for a subdomain of ' + zone + '. The zone itself has mail of its own.');
  const addresses = names.map((name) => name + '@' + domain);
  const found = (await call('GET', '/zones?name=' + encodeURIComponent(zone))).result.filter((z) => z.name === zone);
  if (found.length !== 1) throw Error('The token sees no zone ' + zone + '.');
  const { id } = found[0];
  const at = `/zones/${id}/email/routing`;
  const records = () => allRecords(call, id);
  const allRules = async () => (await call('GET', at + '/rules?per_page=50')).result;
  const ruleId = (rule) => rule.id ?? rule.tag;
  const goesTo = (rule, address) => rule.matchers?.some((m) => m.value?.toLowerCase() === address);
  const isOurs = (rule) => rule.actions?.some((a) => a.type === 'worker' && a.value?.includes(worker));

  const atDomain = (r) => nameOf(r) === domain;
  const within = (r) => atDomain(r) || nameOf(r).endsWith('.' + domain);
  const ownMail = (r) => nameOf(r) === zone && isMail(r);
  const isZoneKey = (r) => r.type === 'TXT' && ownKey.test(nameOf(r)) && nameOf(r).replace(ownKey, '') === zone;
  const ownMailChange = (saved, now) => difference(saved.filter(ownMail), now.filter(ownMail));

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
   */
  async function putBack(saved, mine, lock, rounds = 5) {
    for (let round = 0; round < rounds; round++) {
      if (round) await pause(1000 * 2 ** round);
      let now;
      if (!(await step('', async () => (now = await records())))) continue;
      const { added, gone } = difference(saved, now);
      const strange = added.filter((r) => isMail(r) && !isCloudflares(r));
      const free = (r) => mine(r) && (!isMail(r) || (r.type === 'MX' && nameOf(r) === zone) || !strange.some((s) => nameOf(s) === nameOf(r) && s.type === r.type));
      const missing = gone.filter(free),
        extra = added.filter((r) => mine(r) && isCloudflares(r));
      if (!missing.length && !extra.length) return;
      let good = true;
      // First what is missing, so that there is never a moment without any.
      for (const r of missing) {
        const { type, name, content, priority, ttl, proxied, comment, tags, data } = r;
        good = (await step('Put back: ' + shown(r), () => call('POST', `/zones/${id}/dns_records`, { type, name, content, priority, ttl, proxied, comment, tags, data }))) && good;
      }
      for (const r of extra) good = (await step('Took away: ' + shown(r), () => call('DELETE', `/zones/${id}/dns_records/${r.id}`))) && good;
      // Email Routing may lock the records it made.
      if (!good) await step('', () => call('PATCH', at + '/dns', lock));
    }
  }
  /** Rules that weren't there, and plus addresses. */
  async function settingsBack({ rules, subaddress }) {
    for (let round = 0; round < 3; round++) {
      if (round) await pause(1000 * 2 ** round);
      let good = await step('', async () => {
        for (const rule of await allRules())
          if (isOurs(rule) && addresses.some((a) => goesTo(rule, a)) && !rules.includes(ruleId(rule)))
            await call('DELETE', at + '/rules/' + ruleId(rule)).then(() => say('Took away: the rule for ' + rule.matchers[0].value));
      });
      if (!subaddress)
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
  const first = earlier[0]?.file;
  const repair = `Compare DNS > Records with the FIRST saved file${first ? ', ' + first : ''}, and put the MX and SPF records of ${zone} back by hand as they are there.`;
  const onPurpose = 'If you changed them on purpose since, ';

  const settings = (await call('GET', at)).result;
  const rules = await allRules();

  if (undo) {
    if (undo.zone !== zone || undo.domain !== domain) throw Error('That file is about something else.');
    if (!Array.isArray(undo.records) || !Array.isArray(undo.rules) || typeof undo.subaddress !== 'boolean') throw Error("That file doesn't say how everything was before. Take the one that ends with before.json.");
    // Only the subdomain's own incoming mail. What else is at it, somebody may have changed since.
    const mine = (r) => (atDomain(r) && isMail(r)) || (within(r) && isCloudflares(r));
    const report = (now) => {
      const change = difference(undo.records, now);
      const own = ownMailChange(undo.records, now);
      for (const r of change.added.filter(mine)) say((isCloudflares(r) ? '- ' : '! not in that file, so it stays: ') + shown(r));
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
    await putBack(undo.records, mine, { name: domain });
    const set = await settingsBack(undo);
    say('Now:');
    const now = await records();
    const done = report(now) && set;
    const change = ownMailChange(undo.records, now);
    const wrong = isBroken(now.filter(ownMail));
    const same = !change.added.length && !change.gone.length && !wrong.length;
    say(!done ? 'Not everything could be put back. See above.' : `The incoming mail of ${domain} is as in that file${same ? '.' : `, but the mail of ${zone} itself isn't as it should be.`}`);
    say(`Cloudflare may still list ${domain} under Email Routing > Settings > Subdomains. It can go there by hand.`);
    if (!same) {
      for (const line of [...wrong, repair]) say('! ' + line);
      say(onPurpose + 'they can stay.');
    }
    return done && same;
  }

  for (const { file, records: then, open } of earlier) {
    const { added, gone } = ownMailChange(then, before);
    say(open ? `An earlier run didn't get to its end. It saved ${file}.` : `The first run saved ${file}.`);
    for (const r of gone) broken.push(`${zone} had this in that file: ` + shown(r));
    for (const r of added) broken.push(`${zone} didn't have this in that file: ` + shown(r));
  }
  if (broken.length) {
    for (const line of [...broken, repair]) say('! ' + line);
    if (first) say(onPurpose + 'move the files saved before that to another folder.');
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
  if (isOn) say(`  ${domain} is on at Cloudflare already, maybe from a run that was cut off. To go back, use the file that run saved.`);

  // Anything that isn't as expected is a reason to stop before the first change.
  const wrong = [];
  if (!before.some((r) => nameOf(r) === zone && r.type === 'MX')) wrong.push(zone + ' has no MX record. Check that the token sees all of the zone.');
  if (before.some((r) => atDomain(r) && isSpf(r) && !isCloudflares(r))) wrong.push(domain + ' has an SPF record already. A second one would break both.');
  if (before.some((r) => atDomain(r) && r.type === 'CNAME')) wrong.push(domain + ' is a CNAME, so it can have no records of its own.');
  if (!isOn && !list.some((r) => atDomain(r) && r.type === 'MX' && isCloudflares(r))) wrong.push(`Cloudflare doesn't say which MX records ${domain} would get.`);
  for (const r of list) if (!within(r) && !isZoneKey(r)) wrong.push(`Cloudflare wants to change something outside ${domain}: ` + shown(r));
  for (const r of list) if (within(r) && !isCloudflares(r)) wrong.push('Cloudflare wants to add something unexpected: ' + shown(r));
  for (const address of addresses) if (rules.some((rule) => goesTo(rule, address) && !isOurs(rule))) wrong.push('The rule for ' + address + ' goes somewhere else.');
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

  const was = { rules: rules.map(ruleId), subaddress: !!settings?.support_subaddress };
  const file = save('before', JSON.stringify({ zone, domain, ...was, records: before }, null, 1));
  say('Saved every record to ' + file);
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
  const again = `Wait five minutes, then compare DNS > Records with ${first ?? file} again, the MX and SPF records of ${zone} first.`;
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
    if (!was.subaddress) await call('PATCH', at, { support_subaddress: true });
    for (const address of without)
      await call('POST', at + '/rules', { name: 'Gather: ' + address.split('@')[0], enabled: true, matchers: [{ type: 'literal', field: 'to', value: address }], actions: [{ type: 'worker', value: [worker] }] });
    // One look that fails is no reason to undo it all. The last one, below, has to work.
    await watch(async () => {
      const seen = await check().catch((error) => void say('! ' + error.message));
      if (seen?.bad.length) throw Object.assign(Error(seen.bad.join('\n  ')), { clear: true });
    });
    const { bad, after, change, strange } = await check();
    if (bad.length) throw Object.assign(Error(bad.join('\n  ')), { clear: true });
    say('Saved the new ones to ' + save('after', JSON.stringify({ zone, domain, records: after }, null, 1)));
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
    let set = await settingsBack(was);
    const unsure = pending || !error.clear;
    if (unsure) {
      await watch(() => back(1));
      await back();
      set = await settingsBack(was);
    }
    let left;
    await step('', async () => (left = difference(before, await records())));
    const all = left && [...left.gone.map((r) => ['missing', r]), ...left.added.map((r) => ['new', r])];
    for (const [what, r] of all ?? []) say(`! still different, ${what}: ` + shown(r));
    const done = !!all && set && !all.some(([what, r]) => what === 'missing' || ownMail(r) || isCloudflares(r) || (atDomain(r) && isMail(r)));
    if (done && unsure) say(`Right now ${all.length ? 'what this changed' : 'everything'} is as it was. But Cloudflare may still change something.`);
    else if (done) say(all.length ? 'What this changed is as it was. The rest above is somebody else’s, and stays.' : 'Everything is as it was.');
    else say('NOT everything could be put back. The first saved file has every record. Compare it with DNS > Records at Cloudflare now.');
    if (unsure) say(again);
    if (done && !unsure && /\b2008\b/.test(error.message)) say(`Cloudflare won't take the mail of ${domain} while another server takes that of ${zone}. Nothing has to be repaired.`);
    return false;
  }
}

async function main() {
  const { values: o } = parseArgs({
    options: { zone: { type: 'string' }, domain: { type: 'string' }, worker: { type: 'string', default: 'glassworks-gather' }, save: { type: 'string' }, 'token-file': { type: 'string' }, undo: { type: 'string' }, go: { type: 'boolean', default: false } },
  });
  if (!o.zone || !o.domain || (o.go && !o.undo && !o.save)) throw Error('Needs --zone, --domain and, with --go, --save FOLDER for the private copies.');
  if (!o['token-file'] && process.stdin.isTTY) throw Error('Give the token on stdin or with --token-file.');
  const token = readFileSync(o['token-file'] ?? 0, 'utf8').trim();
  if (!/^[\w-]{20,200}$/.test(token)) throw Error('That is no Cloudflare API token.');
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  const save = (name, text) => keep(resolve(o.save), `${o.domain.toLowerCase()}-${stamp}-${name}.json`, text);
  const undo = o.undo ? JSON.parse(readFileSync(o.undo, 'utf8')) : undefined;
  const earlier = o.save ? savedBefore(resolve(o.save), o.domain.toLowerCase()).filter((e) => e.zone === o.zone.toLowerCase()) : [];
  const good = await route({ call: client(token), zone: o.zone.toLowerCase(), domain: o.domain.toLowerCase(), worker: o.worker, go: o.go, undo, earlier, save, say: (line) => console.log(line) });
  if (!good) process.exitCode = 1;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href)
  main().catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
