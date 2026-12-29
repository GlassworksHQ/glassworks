import { connections, questions } from './new-device.mjs';
import { rates, runPath } from './read.mjs';
import { redact } from '../../tools/remote-bench/policy.mjs';

function node(tag, text, id) {
  const item = document.createElement(tag);
  if (text) item.textContent = text;
  if (id) item.id = id;
  return item;
}

function field(id, label, options) {
  const wrap = node('label', label);
  const input = node(options ? 'select' : 'input', '', id);
  input.autocomplete = 'off';
  if (options) {
    input.add(new Option('Choose if known', ''));
    for (const value of options) input.add(new Option(value, value));
  } else {
    input.maxLength = 64;
    input.spellcheck = false;
  }
  wrap.append(input);
  return wrap;
}

export function setupScript(check, el, show) {
  for (const id of ['standard', 'manual', 'run', 'commands']) el(id).hidden = true;
  el('deviceSetup').hidden = el('review').hidden = false;
  for (const id of check.questions) el('questions').append(field(id, ...questions[id]));
  const results = new Map();
  const buttons = new Map();
  const history = [];
  const attempted = new Set();
  const usbNotes = node('div');
  usbNotes.className = 'setupFields';
  let expected;
  const restartBox = node('div', '', 'restartBox');
  el('paths').after(restartBox);
  const status = el('status');
  const review = el('skip');
  const back = el('backToChecks');
  back.hidden = false;
  const simple = check.paths.length === 1;
  if (simple) review.textContent = 'Continue without ' + connections[check.paths[0]][0];
  const initialReview = review.textContent;

  function usbQuestions(selected) {
    usbNotes.replaceChildren();
    if (selected) {
      usbNotes.append(
        field('appeared', 'Did this entry appear when you connected the screen?', ['Yes', 'No', 'Not sure']),
      );
    } else {
      usbNotes.append(
        field('chooser', 'What did you see?', [
          'My device didn’t appear',
          'I wasn’t sure which device to pick',
          'I canceled',
        ]),
        field('charging', 'Did the screen charge?', ['Yes', 'No', 'Not sure']),
        field('cable', 'Has this cable transferred data before?', ['Yes', 'No', 'Not sure']),
      );
    }
    review.textContent = 'Review report';
  }

  function enable(busy) {
    for (const [path, button] of buttons)
      button.disabled =
        busy || (expected && path !== expected) || !(path === 'serial' ? navigator.serial : navigator.usb);
    review.disabled = busy;
    for (const input of el('deviceSetup').querySelectorAll('input,select')) input.disabled = busy;
  }

  function offerRestart(path, restart) {
    const target = path === 'usb' ? check.modeSwitch : 'usb';
    const name = target === 'usb' ? 'normal startup' : 'bootloader (expect ' + connections[target][0] + ')';
    const action = node('button', target === 'usb' ? 'Restart normally' : 'Restart to bootloader', 'restart');
    const approval = node('input', '', 'approveRestart');
    approval.type = 'checkbox';
    approval.autocomplete = 'off';
    const label = node('label');
    label.className = 'row';
    label.append(approval, 'This device is safe to interrupt and I know how to restore normal operation.');
    const usage = el('usage');
    const update = () => {
      action.disabled =
        !approval.checked ||
        (path === 'usb' && el('appeared')?.value !== 'Yes') ||
        !['Standalone screen', 'Detached from an appliance'].includes(usage.value);
    };
    usage.onchange = () => {
      approval.checked = false;
      update();
    };
    if (path === 'usb') el('appeared').onchange = usage.onchange;
    approval.onchange = update;
    update();
    const command =
      path === 'usb' ? 'adb reboot bootloader' : path === 'fastboot' ? 'fastboot reboot' : 'RockUSB reset(0)';
    restartBox.replaceChildren(
      node('h3', 'Optional restart · Changes device state'),
      node(
        'p',
        'Only for a detached or standalone screen. Select its use above. The screen may go dark or enter another mode.',
      ),
      ...(path === 'usb' ? [node('p', 'Confirm the USB entry appeared when you connected the screen first.')] : []),
      node('pre', command),
      label,
      action,
    );
    action.onclick = async () => {
      update();
      if (action.disabled || attempted.has(path)) return;
      attempted.add(path);
      restartBox.replaceChildren();
      usage.onchange = null;
      enable(true);
      status.textContent = 'Requesting restart…';
      expected = target;
      try {
        await restart();
        history.push(['Restart requested', name]);
      } catch {
        history.push(['Restart unconfirmed', name]);
      } finally {
        enable(false);
        status.textContent =
          'Restart unconfirmed. ' +
          (target === 'usb'
            ? 'Select Android details and choose the same USB device.'
            : 'Choose the same device in ' + connections[target][0] + '.') +
          ' Stop if it appears in a different mode. Don’t repeat the restart.';
      }
    };
  }

  function report() {
    const rows = [];
    for (const id of check.questions) {
      const value = redact(el(id).value.trim());
      if (value) rows.push([id === 'model' ? 'Model' : questions[id][0], value]);
    }
    for (const path of check.paths) {
      if (path !== 'usb') {
        rows.push(...(results.get(path) ?? [[connections[path][0], 'No device selected']]));
        continue;
      }
      const usb = results.get(path);
      if (!usb) {
        rows.push(['USB', navigator.usb ? 'Not attempted' : 'WebUSB unavailable']);
      } else if (el('appeared')) {
        rows.push(['USB entry appeared on connection', el('appeared').value || 'Unconfirmed']);
        if (el('appeared').value === 'No') rows.push(['USB', 'Selection unrelated to the screen']);
        else rows.push(...usb);
      } else {
        rows.push(...usb);
        for (const [id, label] of [
          ['chooser', 'USB list'],
          ['charging', 'Charging'],
          ['cable', 'Known data cable'],
        ]) {
          if (el(id)?.value) rows.push([label, el(id).value]);
        }
      }
    }
    if (el('approveRestart')) {
      el('approveRestart').checked = false;
      el('approveRestart').onchange();
    }
    const previous = status.textContent;
    el('deviceSetup').hidden = true;
    show(
      [...rows, ...history],
      results.size || (check.paths.includes('usb') && !navigator.usb) ? 'Browser' : 'Manual input',
    );
    const draft = el('reply').value;
    back.onclick = () => {
      if (el('reply').value !== draft && !window.confirm('Discard your report edits and return to the checks?')) return;
      el('results').hidden = true;
      el('reply').value = '';
      el('deviceSetup').hidden = false;
      status.textContent = previous;
      (el('approveRestart') ?? review).focus();
      back.onclick = null;
    };
  }
  review.onclick = report;

  for (const path of check.paths) {
    const [name, detail] = connections[path];
    const box = node('div');
    const button = node(
      'button',
      path === 'serial' ? 'Choose serial port' : 'Choose ' + name + ' device',
      'pick-' + path,
    );
    buttons.set(path, button);
    const outcome = node('small');
    box.append(node('p', detail));
    if (path === 'usb') {
      box.append(
        node(
          'small',
          'Use a data cable. Choose only the entry that appears when you connect the screen. If you’re unsure, cancel and tell us what you saw.',
        ),
      );
    }
    if (path === 'usb' && check.commands.length) {
      const opt = node('input', '', 'includeAndroid');
      opt.type = 'checkbox';
      opt.autocomplete = 'off';
      const label = node('label');
      label.className = 'row';
      label.append(opt, 'Also read Android details if ADB is available');
      const details = node('details');
      el('commands').hidden = false;
      details.append(
        node('summary', 'What will Gather read?'),
        node('p', 'Leave debugging off if it’s off. Android may ask you to authorize this computer.'),
        el('commands'),
      );
      box.append(label, details);
    }
    if (path === 'serial') {
      const speed = field('speed', 'Baud rate', rates);
      speed.querySelector('select').remove(0);
      box.append(speed);
    }
    box.append(button, outcome);
    if (path === 'usb') box.append(usbNotes);
    el('paths').append(box);
    button.onclick = async () => {
      if (button.disabled) return;
      restartBox.replaceChildren();
      if (el('usage')) el('usage').onchange = null;
      enable(true);
      status.textContent = 'Choose your device. Review any authorization prompt on its screen.';
      try {
        const { rows, restart } = await runPath(check, path, el('includeAndroid')?.checked, Number(el('speed')?.value));
        if (!(expected === 'usb' && results.has('usb'))) {
          results.set(path, rows);
          if (path === 'usb') usbQuestions(true);
        }
        outcome.textContent = rows.map(([k, v]) => k + ' · ' + v).join(' / ');
        status.textContent = 'Checked locally. Nothing has been sent.';
        if (expected === 'usb' && !rows.some(([k, v]) => k === 'ADB' && v === 'Connected')) {
          status.textContent = 'USB is visible. Android startup could not be confirmed.';
          return;
        }
        if (expected) history.push(['Observed after restart', expected === 'usb' ? 'ADB connected' : name]);
        const returned = expected === 'usb';
        expected = undefined;
        if (restart && !returned && !attempted.has(path)) {
          offerRestart(path, restart);
          restartBox.scrollIntoView({ block: 'nearest' });
        }
        if (simple && path !== 'usb') report();
      } catch (error) {
        if (path === 'usb' && !expected) {
          const canceled = error?.name === 'NotFoundError';
          results.set(path, [
            ['USB', canceled ? 'Chooser closed without a selection' : 'Could not open the connection'],
          ]);
          outcome.textContent = canceled
            ? 'No device selected. An empty list is useful information too.'
            : 'Connection unavailable.';
          usbQuestions(false);
          status.textContent = 'Answer what you can, then review the report.';
          return;
        }
        status.textContent =
          error?.name === 'NotFoundError'
            ? 'No device selected. You can skip this connection.'
            : 'Couldn’t confirm the connection. Check the device and mode, or skip this step.';
      } finally {
        enable(false);
      }
    };
  }
  enable(false);
  if (buttons.size && [...buttons.values()].every((b) => b.disabled))
    status.textContent =
      'Use desktop Chrome or Edge for device access. You can still make a report without connecting.';
  return () => {
    back.onclick = null;
    el('deviceSetup').hidden = false;
    for (const id of check.questions) el(id).value = '';
    if (el('includeAndroid')) el('includeAndroid').checked = false;
    if (el('usage')) el('usage').onchange = null;
    for (const small of el('paths').querySelectorAll('small')) small.textContent = '';
    results.clear();
    usbNotes.replaceChildren();
    review.textContent = initialReview;
    history.length = 0;
    attempted.clear();
    expected = undefined;
    restartBox.replaceChildren();
    enable(false);
  };
}
