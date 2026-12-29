import { part } from '../worker/public/uplight.mjs';
import { questions } from './new-device.mjs';
import { redact } from '../../tools/remote-bench/policy.mjs';
import { report } from './recipes.mjs';

const prompts = {
  model: [
    'What’s the make and model?',
    'Look for a model name on the case. Leave out serial numbers, addresses and QR codes.',
  ],
  port: ['Which port can you see?', 'Look along the edges and on the back. No need to open anything.'],
  computer: ['What computer are you using?', 'You can finish without a USB connection.'],
  usage: [
    'How is it set up today?',
    'Tell us if something depends on this screen. This answer never authorizes a restart.',
  ],
  power: ['How does it usually get power?', 'Leave it powered the way you normally use it.'],
  zigbee: ['How is Zigbee connected?', 'Answer only if you already know. Leave any adapters plugged in.'],
};

export function rail(step) {
  document.querySelectorAll('.rail li').forEach((item, i) => {
    if (i === step) item.setAttribute('aria-current', 'step');
    else item.removeAttribute('aria-current');
  });
}

export function clean(text) {
  return redact(text).replace(/[\w.+-]+@[\w.-]+\.[a-z]{2,}/gi, '[email removed]');
}

export function questionFlow(check, el, showReport, paint) {
  const ids = check.questions;
  let index = 0;
  const named = check.name !== 'New device';
  const groups = ids.map((id) => {
    const box = part('fieldset', '', 'opts');
    box.append(part('legend', questions[id][0], 'vh'));
    const input = part('input');
    input.autocomplete = 'off';
    input.id = id;
    input.maxLength = 64;
    input.spellcheck = false;
    const model = id === 'model';
    const options = model ? (named ? [check.name, 'other', 'unsure'] : []) : questions[id][1];
    if (!model) input.type = 'hidden';
    if (!model && id !== 'usage') box.classList.add('pills');
    for (const value of options) {
      const label = part('label', '', 'opt');
      const radio = part('input');
      radio.type = 'radio';
      radio.name = id;
      radio.value = value;
      const text = part('span');
      const display = model
        ? value === 'other'
          ? 'It says something else'
          : value === 'unsure'
            ? 'I can’t tell'
            : 'Yes, ' + check.name
        : value;
      text.append(part('b', display));
      if (model && value === check.name) text.append(part('small', 'Usually printed on the back'));
      label.append(radio, text);
      box.append(label);
      radio.onchange = () => {
        input.hidden = !model || value !== 'other';
        input.value = model && value === 'other' ? '' : model && value === 'unsure' ? 'Owner unsure' : value;
        if (!input.hidden) input.focus();
        input.onchange?.();
        sync();
      };
    }
    input.hidden = options.length > 0;
    input.setAttribute('aria-label', questions[id][0]);
    input.placeholder = 'Make and model only';
    input.oninput = sync;
    box.append(input);
    el('questions').append(box);
    return box;
  });
  function sync() {
    const key = ids[index];
    el('next').disabled = !!key && !el(key).value.trim();
    paint();
  }
  function draw(focus = true) {
    if (el('approveRestart')) {
      el('approveRestart').checked = false;
      el('approveRestart').onchange();
    }
    const key = ids[index];
    const connecting = !key;
    el('questions').hidden = connecting;
    el('questionActions').hidden = connecting;
    el('restartBox').hidden = el('paths').hidden = el('connectionActions').hidden = !connecting;
    el('backQuestions').hidden = !ids.length;
    el('prev').hidden = index === 0;
    groups.forEach((g, i) => (g.hidden = i !== index));
    rail(connecting ? 1 : 0);
    el('name').textContent = connecting
      ? check.name + ' · ' + check.usb
      : 'Question ' + (index + 1) + ' of ' + ids.length;
    const [title, detail] = connecting
      ? ['Connect your device', 'Choose the connection you have or continue without one.']
      : prompts[key];
    el('title').textContent = key === 'model' && named ? 'Is this the one you have?' : title;
    el('description').textContent = detail;
    el('requires').textContent = connecting
      ? check.requires
      : index === 0
        ? 'Your answers stay on this computer until you share a report.'
        : '';
    el('requires').hidden = !el('requires').textContent;
    if (!connecting) el('status').textContent = '';
    else if (check.paths.includes('usb') && !navigator.usb)
      el('status').textContent =
        'Use desktop Chrome or Edge for device access. You can still make a report without connecting.';
    el('next').textContent = index === ids.length - 1 && !check.paths.length ? 'Review report' : 'Continue';
    sync();
    paint(key === 'port' ? 'edge' : key === 'model' && named ? 'back' : 'front');
    if (focus) el('title').focus();
  }
  function advance() {
    if (index + 1 === ids.length && !check.paths.length) return showReport();
    index++;
    draw();
  }
  el('next').onclick = advance;
  el('skipQuestion').onclick = () => {
    const group = groups[index];
    for (const radio of group.querySelectorAll('input[type=radio]')) radio.checked = false;
    const input = el(ids[index]);
    input.value = '';
    if (group.querySelector('input[type=radio]')) input.hidden = true;
    advance();
  };
  el('prev').onclick = el('backQuestions').onclick = () => {
    index--;
    draw();
  };
  draw(false);
  return {
    resume() {
      draw();
    },
    reset() {
      index = 0;
      for (const g of groups) {
        for (const radio of g.querySelectorAll('input[type=radio]')) radio.checked = false;
        g.lastElementChild.hidden = !!g.querySelector('input[type=radio]');
      }
      draw();
    },
  };
}

export function reportEditor(check, el, rows, source) {
  const omitted = new Set();
  const reply = el('reply');
  const summary = el('summary');
  const note = el('note');
  const tabs = el('reportTools');
  const privateDetails = el('privacy');
  tabs.hidden = false;
  note.value = '';

  function switchTo(text) {
    el('rowsTab').setAttribute('aria-pressed', String(!text));
    el('textTab').setAttribute('aria-pressed', String(text));
    summary.hidden = text;
    reply.hidden = !text;
    el('noteWrap').hidden = text;
  }
  function update() {
    const included = rows.filter((_, i) => !omitted.has(i));
    const cleaned = clean(note.value.trim());
    privateDetails.textContent = cleaned !== note.value.trim() ? 'Private details were removed from the copy.' : '';
    if (cleaned) included.push(['Note', cleaned.replaceAll('\n', ' ')]);
    reply.value = report(check, included, source);
    reply.rows = Math.min(22, included.length + 6);
  }
  summary.replaceChildren();
  for (const [i, [name, value]] of rows.entries()) {
    const row = part('div', '', 'row');
    const button = part('button', 'Leave out');

    button.onclick = () => {
      if (omitted.has(i)) omitted.delete(i);
      else omitted.add(i);
      row.classList.toggle('out', omitted.has(i));
      button.textContent = omitted.has(i) ? 'Put back' : 'Leave out';
      button.setAttribute('aria-label', button.textContent + ' ' + name);
      update();
    };
    button.setAttribute('aria-label', 'Leave out ' + name);
    row.append(part('span', name, 'quiet'), part('span', value), button);
    summary.append(row);
  }
  note.oninput = update;
  el('textTab').onclick = () => switchTo(true);
  el('rowsTab').onclick = () => switchTo(false);
  el('rowsTab').disabled = false;
  reply.oninput = () => {
    el('rowsTab').disabled = true;
    privateDetails.textContent = 'Using your edited text. Check it for private details before sharing.';
  };
  switchTo(false);
  update();
  return () => omitted.size > 0 || !!note.value || el('rowsTab').disabled;
}
