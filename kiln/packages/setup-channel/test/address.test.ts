// What somebody types for their Home Assistant, read as the panel's own field reads it. The cases are the panel's:
// this takes them out of TypedAddressTest.kt, so a rule changed there fails here until address.ts follows.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { atHome, candidates, serverPart } from '../src/address';

const kotlin = readFileSync(join(import.meta.dirname, '../../../../core/src/test/java/dev/glassworks/pocket/setup/TypedAddressTest.kt'), 'utf8');
const strings = (list: string) => [...list.matchAll(/"([^"]*)"/g)].map((m) => m[1]!);
/** Every match of `re`, and never fewer than there are today: a reworded test there must not empty this one. */
const cases = (re: RegExp, least: number) => {
  const all = [...kotlin.matchAll(re)];
  expect(all.length, String(re)).toBeGreaterThanOrEqual(least);
  return all;
};

describe("the panel's own cases", () => {
  it('tries the same addresses in the same order', () => {
    for (const [, list, typed] of cases(/assertEquals\((?:"[^"]*", )?listOf\(([^)]*)\), tried\("([^"]*)"\)\)/g, 7)) expect(candidates(typed!), typed).toEqual(strings(list!));
    for (const [, first, typed] of cases(/assertEquals\("([^"]*)", tried\("([^"]*)"\)\.first\(\)\)/g, 2)) expect(candidates(typed!)[0], typed).toBe(first);
  });

  it('tries a name out on the internet over https alone', () => {
    const [, list] = cases(/for \(t in listOf\(([^)]*)\)\) \{\s*assertTrue\(t, tried\(t\)\.isNotEmpty\(\)/g, 1)[0]!;
    for (const typed of strings(list!)) {
      expect(candidates(typed).length, typed).toBeGreaterThan(0);
      expect(candidates(typed).every((url) => url.startsWith('https://')), typed).toBe(true);
    }
  });

  it('tries nothing for what is no address', () => {
    const [, list] = cases(/for \(t in listOf\(([^)]*)\)\) assertEquals\(t, emptyList/g, 1)[0]!;
    expect(strings(list!).length).toBeGreaterThanOrEqual(6);
    for (const typed of strings(list!)) expect(candidates(typed), typed).toEqual([]);
  });

  it('knows what is at home', () => {
    const lists = cases(/for \(h in listOf\(([^)]*)\)\) \{\s*assert(True|False)\(h, TypedAddress\.atHome/g, 2);
    for (const [, list, yes] of lists) for (const host of strings(list!)) expect(atHome(host), host).toBe(yes === 'True');
  });

  it('cuts what is behind the server, and only then', () => {
    const [, servers, tails] = cases(/for \(server in listOf\(([^)]*)\)\)[\s\S]*?for \(tail in listOf\(([^)]*)\)\)/g, 1)[0]!;
    for (const server of strings(servers!)) {
      expect(serverPart(` ${server}/ `), server).toBeUndefined();
      for (const tail of strings(tails!)) expect(serverPart(` ${server}${tail} `), server + tail).toBe(server);
    }
    for (const [, want, typed] of cases(/assertEquals\((null|"[^"]*"), TypedAddress\.serverPart\("([^"]*)"\)\)/g, 3)) {
      expect(serverPart(typed!), typed).toBe(want === 'null' ? undefined : want!.slice(1, -1));
    }
  });
});

describe('what java.net.URI does by itself on the panel', () => {
  it.each(['home_assistant', '192.168.1', '999.1.1.1', 'bücher.local', 'ha.local:', 'ha.local:0', 'ha.local:8a', '-ha.local', '[fe80::1%25eth0]', '[::zz]', 'me@ha.local', 'ha"x.local', 'ha.local\\x', 'mailto:ha'])('%s is no address', (typed) => {
    expect(candidates(typed)).toEqual([]);
  });

  it('a default port goes, a mapped IPv4 address counts as that one, and a user name stays out', () => {
    expect(candidates('ha.local:80')).toEqual(['http://ha.local', 'https://ha.local:80']);
    expect(candidates('home.example.com:443')).toEqual(['https://home.example.com']);
    expect(atHome('[::ffff:192.168.1.20]')).toBe(true);
    expect(candidates('https://me:secret@home.example.com')).toEqual(['https://home.example.com', 'https://home.example.com:8123']);
  });
});
