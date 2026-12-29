import { checks, commands, androidResults, layoutResults, report } from './recipes.mjs';
import { read } from './read.mjs';
import { newDevice, fromFragment } from './new-device.mjs';
import { setupScript } from './script-ui.mjs';
const el = (id) => document.getElementById(id);
const fragment = location.hash.slice(1);
const check = fragment ? (checks.find((item) => item.id === fragment) ?? fromFragment(fragment)) : newDevice;
window.addEventListener('hashchange', () => location.reload());
let clearScript;
function show(rows, source) {
  el('reply').value = report(check, rows, source);
  el('reply').rows = Math.min(20, rows.length + 6);
  el('results').hidden = false;
  el('results').scrollIntoView({ block: 'nearest' });
  el('status').textContent = 'Finished locally. Nothing has been sent.';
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
  if (check.paths) clearScript = setupScript(check, el, show);
  else setupStandard();
  el('copy').onclick = async () => {
    try {
      await navigator.clipboard.writeText(el('reply').value);
      el('status').textContent = 'Copied. Review before posting.';
    } catch {
      el('reply').select();
      el('status').textContent = 'Copy the selected text.';
    }
  };
  el('download').onclick = () => {
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([el('reply').value], { type: 'text/plain' }));
    a.download = check.id + '.md';
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 5000);
  };
  el('clear').onclick = () => {
    el('results').hidden = true;
    el('values').value = '';
    el('reply').value = '';
    clearScript?.();
    el('status').textContent = 'Cleared.';
  };
} else el('unavailable').textContent = 'This check is unavailable. Ask for an updated link.';
