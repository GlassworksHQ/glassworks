// native-options.json's `ignored` lists keys a config may hold that nothing reads, each proven in a file at a pinned
// version. When a pin moves, a key may be read again: check the listed files at the new version, then update `checkedAt`.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const read = (path) => JSON.parse(readFileSync(fileURLToPath(new URL(path, import.meta.url)), 'utf8'));
const { ignored, cards } = read('../../../engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json');
const pins = Object.fromEntries(read('../cards.json').cards.map((c) => [c.name, c.version]));
pins.frontend = read('../../../engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json').frontend;

test('the ignored keys were checked at the versions the harness pins', () => {
  for (const [name, version] of Object.entries(ignored.checkedAt)) {
    assert.equal(version, pins[name], `${name} moved to ${pins[name]}: read the files native-options.json's \`ignored\` names again, then update checkedAt`);
  }
});

test('every ignored key has its proof, on a card Vitro draws', () => {
  for (const [type, keys] of Object.entries(ignored.cards)) {
    assert.ok(cards[type], type);
    for (const [key, proof] of Object.entries(keys)) assert.match(proof, /src\/|elements\/|frontend/, `${type} ${key}`);
  }
  for (const [type, proof] of Object.entries(ignored.haActionsCustom ?? {})) {
    assert.ok(cards[type], type);
    assert.match(proof, /src\//, type);
  }
  for (const list of [ignored.anyCard, ignored.haActions]) for (const [key, proof] of Object.entries(list)) assert.match(proof, /src\//, key);
});

test('a card that ignores `style` is one of HA\'s or has its version checked', () => {
  const source = { mushroom: 'lovelace-mushroom', bubble: 'Bubble-Card', 'mini-graph': 'mini-graph-card', 'mini-media': 'mini-media-player',
    'clock-weather': 'clock-weather-card', 'modern-circular': 'modern-circular-gauge', bar: 'bar-card', 'vertical-stack': 'vertical-stack-in-card',
    auto: 'lovelace-auto-entities', stack: 'stack-in-card', layout: 'lovelace-layout-card', gap: 'lovelace-layout-card' };
  for (const type of Object.keys(cards).filter((t) => t.startsWith('custom:') && !ignored.anyCardExcept.includes(t))) {
    const name = Object.keys(source).find((s) => type.startsWith(`custom:${s}-`));
    assert.ok(name && ignored.checkedAt[source[name]], `${type}: check whether it reads \`style\`, or list it in anyCardExcept`);
  }
});
