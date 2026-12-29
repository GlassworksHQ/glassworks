/* global __GATHER_MODELS__ */
import { checks, commands, androidResults, layoutResults, report } from './recipes.mjs';
import { read } from './read.mjs';
import { newDevice, fromFragment, scriptFile } from './new-device.mjs';
import { evidenceFile } from './evidence.mjs';
import { setupScript } from './script-ui.mjs';
import { stage, themeControl } from '../worker/public/uplight.mjs';
import { rail, reportEditor } from './owner.mjs';
const el = (id) => document.getElementById(id);
themeControl(el('theme'));
const fragment = location.hash.slice(1);
const check = fragment ? (checks.find((item) => item.id === fragment) ?? fromFragment(fragment)) : newDevice;
window.addEventListener('hashchange', () => location.reload());
let clearScript;
function download(name, value) {
  const a = document.createElement('a');
  const json = name.endsWith('.json');
  a.href = URL.createObjectURL(
    new Blob([json ? JSON.stringify(value, null, 2) : value], { type: json ? 'application/json' : 'text/plain' }),
  );
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 5000);
}
function show(rows, source) {
  rail(2);
  el('intro').hidden = !!check.paths;
  el('reply').value = report(check, rows, source);
  el('reply').rows = Math.min(20, rows.length + 6);
  el('results').hidden = false;
  const save = el('saveEvidence');
  function reviewed(included) {
    const text = el('reply').value;
    save.disabled = false;
    save.onclick = () => {
      if (el('reply').value !== text) return;
      download('gather-evidence.json', evidenceFile(check, included, source));
    };
  }
  reviewed(rows);
  el('reply').oninput = () => {
    save.disabled = true;
    el('privacy').textContent = 'Save your edited text as Markdown. JSON is disabled to keep removed details out.';
  };
  const changed = check.paths ? reportEditor(check, el, rows, source, reviewed) : null;
  el('reviewTitle').focus();
  el('results').scrollIntoView({ block: 'nearest' });
  el('status').textContent = 'Finished locally. Nothing has been sent.';
  return changed;
}
function setupStandard() {
  const loader = check.usb === 'Loader';
  el('tool').textContent = check.tool;
  el('guide').textContent = loader
    ? 'Enter the userdata start sector and sector count as decimal numbers, one per line. Do not paste raw output.'
    : 'Enter the two command results in order, one per line. Use ? for a failed read. No raw output is included in the generated report.';
  el('run').disabled = !navigator.usb;
  if (!navigator.usb) el('status').textContent = 'WebUSB unavailable. Try desktop Chrome or Edge, or run manually.';
  el('run').onclick = async () => {
    el('run').disabled = true;
    el('results').hidden = true;
    el('status').textContent = 'Choose the device. If asked, review the ADB prompt on the panel.';
    try {
      show(await read(check), 'Browser');
    } catch {
      el('status').textContent =
        'Could not complete the check. Verify the selected device and connection, or use the manual steps.';
    } finally {
      el('run').disabled = false;
    }
  };
  el('compare').onclick = () => {
    const raw = el('values').value.replaceAll('\r', '').split('\n');
    try {
      if (loader && (raw.length < 2 || !raw.slice(0, 2).every((v) => /^\d{1,12}$/.test(v.trim())))) throw Error();
      const rows = loader
        ? layoutResults([{ name: 'userdata', startLba: Number(raw[0]), sectors: Number(raw[1]) }])
        : androidResults(check, raw.slice(0, 2));
      show(rows, 'Manual input');
    } catch {
      el('results').hidden = true;
      el('status').textContent = 'Enter the two decimal values on separate lines.';
    }
  };
}
if (check) {
  el('checkPage').hidden = false;
  el('name').textContent = check.name + ' · ' + check.usb;
  el('title').textContent = check.title;
  el('description').textContent = check.description;
  el('requires').textContent = check.requires;
  el('commands').textContent = commands(check);
  if (check.issue) {
    el('issue').href = 'https://github.com/GlassworksHQ/glassworks/issues/' + check.issue;
    el('issue').textContent = 'Open #' + check.issue + ' ↗';
    el('issue').hidden = false;
  }
  const model = new Map(__GATHER_MODELS__).get(check.name);
  const paint = stage(el('illustration'), { ...check, model });
  if (check.paths) clearScript = setupScript(check, el, show, paint);
  else {
    paint([
      [true, 'Device', 'Selected'],
      [false, 'USB', 'Not checked'],
      [false, 'Android', 'Unknown'],
    ]);
    rail(1);
    setupStandard();
  }
  el('copy').onclick = async () => {
    try {
      await navigator.clipboard.writeText(el('reply').value);
      el('status').textContent = 'Copied. Review before posting.';
    } catch {
      if (el('reply').hidden) el('textTab').click();
      el('reply').select();
      el('status').textContent = 'Copy the selected text.';
    }
  };
  el('download').onclick = () => download(check.id + '.md', el('reply').value);
  el('saveScript').onclick = () => download('gather-script.json', scriptFile(check));
  el('clear').onclick = () => {
    el('saveEvidence').onclick = el('reply').oninput = el('note').oninput = null;
    el('rowsTab').onclick = el('textTab').onclick = null;
    el('results').hidden = true;
    el('values').value = '';
    el('reply').value = '';
    el('summary').replaceChildren();
    el('note').value = '';
    el('privacy').textContent = '';
    el('intro').hidden = false;
    if (!check.paths) rail(1);
    clearScript?.();
    el('status').textContent = 'Cleared.';
  };
} else el('unavailable').textContent = 'This check is unavailable. Ask for an updated link.';
