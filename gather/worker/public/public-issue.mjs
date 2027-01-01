// The public issue about a report. Kiln shows this text before anything is sent, and Gather opens the issue with it, so what
// people see is what becomes public. It is made of ids from fixed lists and of our own sentences. Nothing somebody typed is ever
// in it, nor how often they tried, their computer, a log line or an error's own words.
import { noFrame, told } from './kiln-report.mjs';
import { errors, kilnBuildTime, steps } from './install-stats.mjs';

export const repository = 'GlassworksHQ/glassworks';
export const labels = ['bug', 'area: kiln', 'kiln report'];

/**
 * Codes that say little about Kiln: no code at all, or mostly somebody's own computer, cable, network or choice. A report
 * with one stays in the inbox, and a maintainer can open the issue.
 */
const own = new Set([
  'other', 'usbNotPicked', 'usbClaimed', 'usbDenied', 'adbAuth', 'storageFull', 'backupSave', 'browserKey', 'wifiSetup', 'wrongPanel', 'wrongFrame', 'unsupportedDevice',
]);
/** Choosing and opening the device is the connect part. A report that says anything else isn't from Kiln. */
const fits = (check, step) => !['pick', 'open'].includes(step) || check === 'connectStopped';

/**
 * What of a report may be public, or undefined when nothing is: a good result has nothing to fix. `automatic`: for a known
 * failure, where every report of it shares one issue. Any other issue only a maintainer opens, for one report.
 */
export function publicFacts({ frame, check, stop = {}, device, summary }) {
  if (check === 'works') return;
  const { reason, step, kiln } = stop;
  const automatic = !told.includes(check) && frame !== noFrame && Object.hasOwn(errors, reason ?? '') && !own.has(reason) && fits(check, step);
  return {
    automatic,
    frame,
    device: device?.id,
    check,
    step: step && Object.hasOwn(steps, step) ? step : undefined,
    reason: reason && Object.hasOwn(errors, reason) ? reason : undefined,
    kiln: kilnBuildTime(kiln) === undefined ? undefined : kiln,
    summary: told.includes(check) ? summary : undefined,
  };
}
/** Reports with the same one are about the same problem. */
export const problemOf = ({ frame, device, check, step, reason }) => JSON.stringify([device ?? frame, check, step ?? null, reason ?? null]);

const date = (at) => new Date(at).toLocaleDateString('en-US', { timeZone: 'UTC', year: 'numeric', month: 'long', day: 'numeric' });
const shown = 10;

/**
 * The issue. `names`: device names from our list, by id. `words`: Kiln's English texts. `count` and `last` are of all its
 * reports, `references` of those that are still there, and `before` is the number of the issue that was closed as fixed.
 */
export function issueText(facts, { names, words, count = 1, last, references, before }) {
  const { automatic, frame, device, check, step, reason, kiln, summary } = facts;
  const unlisted = frame === 'generic-android' && !device;
  const name = frame === noFrame ? 'Kiln' : names[device ?? frame];
  const mine = told.includes(check);
  const what = reason ? errors[reason] : mine ? 'a reported problem' : 'a stop without a known cause';
  const where = [step && steps[step], reason && `${errors[reason]} (\`${reason}\`)`].filter(Boolean).join(': ');
  const happened = [mine ? 'Somebody reported a problem. Their own words stay private.' : words['diagnosis.check.' + check], where, summary && words['problem.diagnostic.' + summary]];
  const known = [frame !== noFrame && `Device: ${name}${unlisted ? ', model not in our list' : ''}`, kiln && `Kiln: ${kiln}`].filter(Boolean);
  const more = references.length - shown;
  const details = references.length
    ? `Private details: Gather report${references.length > 1 ? 's' : ''} ${references.slice(0, shown).map((r) => `\`${r}\``).join(', ')}${more > 0 ? ` and ${more} more` : ''}`
    : 'The private details are gone. They\'re deleted after a month without activity.';
  const parts = [
    '### What happened\n' + happened.filter(Boolean).join('\n'),
    known.length && '### Facts\n' + known.join('\n'),
    `### Reports\n${count} so far, the last on ${date(last)}\n${details}${before ? `\nReported again after #${before} was closed as fixed.` : ''}`,
    `Opened ${automatic ? 'automatically' : 'by a maintainer'}, with fixed facts only. Glassworks maintainers and coding agents they authorize can open the private details.`,
  ];
  return { title: `${name}: ${what}`, body: parts.filter(Boolean).join('\n\n') };
}
