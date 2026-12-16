// Exercise the showcase panel's actual data-URL module with a small DOM and controllable HA subscriptions.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const moduleUrl = execFileSync(process.platform === 'win32' ? 'python' : 'python3',
  ['-c', 'import showcase_ha; print(showcase_ha.PANEL_CARD_URL)'],
  { cwd: fileURLToPath(new URL('../../vitro/', import.meta.url)), encoding: 'utf8' }).trim();

class Element {
  children = [];
  set textContent(value) { this.text = value; this.children = []; }
  get textContent() { return this.text; }
  appendChild(child) { this.children.push(child); }
  attachShadow() {
    let list;
    this.shadowRoot = {
      set innerHTML(_html) { list = new Element(); },
      querySelector: selector => selector === '.todo ul' ? list : new Element(),
    };
  }
}

globalThis.HTMLElement = Element;
globalThis.window = {};
globalThis.document = { createElement: () => new Element() };
const cards = new Map();
globalThis.customElements = { get: name => cards.get(name), define: (name, card) => cards.set(name, card) };
await import(moduleUrl);

function panel() {
  const card = new (cards.get('vitro-panel-card'))();
  const calls = [];
  const connection = {
    subscribeMessage(update, msg) {
      const call = { update, msg, stops: 0 };
      calls.push(call);
      return new Promise((resolve, reject) => {
        call.ready = () => resolve(() => call.stops++);
        call.fail = () => reject(new Error('Disconnected'));
      });
    },
  };
  const hass = { connection, states: { 'todo.a': { state: '1' }, 'todo.b': { state: '1' } } };
  const configure = id => card.setConfig({ rooms: [], todo_entity: id });
  const labels = () => card.shadowRoot.querySelector('.todo ul').children.map(li => li.textContent);
  configure('todo.a');
  card.isConnected = true;
  card.connectedCallback?.();
  card.hass = hass;
  return { card, calls, hass, configure, labels };
}

test('the checklist follows renames without a count change or a second subscription', async () => {
  const { card, calls, hass, configure, labels } = panel();
  assert.equal(calls.length, 1);
  const [a] = calls;
  assert.equal(a.msg.type, 'todo/item/subscribe');
  assert.equal(a.msg.entity_id, 'todo.a');
  a.ready();
  await Promise.resolve();
  a.update({ items: [{ summary: 'Old' }] });
  assert.deepEqual(labels(), ['Old']);
  card.hass = { ...hass };
  configure('todo.a');
  assert.deepEqual(labels(), ['Old']);
  a.update({ items: [{ summary: 'Renamed' }] });
  assert.deepEqual(labels(), ['Renamed']);
  assert.equal(calls.length, 1);
});

test('a list change and a detach dispose even pending subscriptions and reject stale events', async () => {
  const { card, calls, configure, labels } = panel();
  configure('todo.b');
  assert.equal(calls.length, 2);
  const [a, b] = calls;
  assert.equal(b.msg.entity_id, 'todo.b');
  a.ready();
  b.ready();
  await Promise.resolve();
  assert.equal(a.stops, 1);
  b.update({ items: [{ summary: 'Current' }] });
  a.update({ items: [{ summary: 'Stale' }] });
  assert.deepEqual(labels(), ['Current']);
  card.isConnected = false;
  card.disconnectedCallback();
  assert.equal(b.stops, 1);
  card.isConnected = true;
  card.connectedCallback();
  assert.equal(calls.length, 3);
  assert.equal(calls[2].msg.entity_id, 'todo.b');
});

test('a replacement connection clears the previous list until its own first event', async () => {
  const { card, calls, hass, labels } = panel();
  const [old] = calls;
  old.ready();
  await Promise.resolve();
  old.update({ items: [{ summary: 'Previous' }] });
  card.hass = { ...hass, connection: { ...hass.connection } };
  assert.equal(old.stops, 1);
  assert.equal(calls.length, 2);
  old.update({ items: [{ summary: 'Late' }] });
  assert.deepEqual(labels(), []);
  calls[1].update({ items: [{ summary: 'New' }] });
  assert.deepEqual(labels(), ['New']);
});

test('a failed checklist subscription recovers on the next hass update', async () => {
  const { card, calls, hass, labels } = panel();
  calls[0].fail();
  await Promise.resolve();
  assert.equal(calls.length, 1);
  card.hass = { ...hass };
  assert.equal(calls.length, 2);
  assert.deepEqual(calls[1].msg, calls[0].msg);
  calls[1].ready();
  await Promise.resolve();
  calls[1].update({ items: [{ summary: 'Recovered' }] });
  assert.deepEqual(labels(), ['Recovered']);
});
