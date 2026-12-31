import { label, script, scriptSchema } from './new-device.mjs';

export const frameIdPattern = /^[a-z0-9][a-z0-9.-]{0,80}$/;
const mm = { type: 'number', minimum: 0, maximum: 3000 };
const pixels = { type: 'integer', minimum: 1, maximum: 16384 };
export const frameSchema = {
  id: {
    type: 'string',
    pattern: frameIdPattern.source,
    description: 'Stable frames/ slug. Reuse it for the draft, PR and merged design.',
  },
  name: { type: 'string', pattern: label.source, description: 'Public product name only.' },
  pr: {
    type: 'integer',
    minimum: 1,
    maximum: 999999999,
    description: 'Optional Glassworks pull request number, including research-only PRs.',
  },
  display: {
    type: 'object',
    additionalProperties: false,
    properties: { width: pixels, height: pixels },
    required: ['width', 'height'],
  },
  body: {
    type: 'object',
    additionalProperties: false,
    description: 'Optional dimensions in mm for a 3D draft. Use measured values only.',
    properties: { width: mm, height: mm, depth: mm, radius: mm, bezel: mm },
    required: ['width', 'height', 'depth', 'radius', 'bezel'],
  },
  scripts: {
    type: 'array',
    maxItems: 12,
    description:
      'Named scripts to add or update. Omit to keep existing scripts. Use the same array as gather in design/frame.json.',
    items: {
      type: 'object',
      additionalProperties: false,
      required: ['title', 'steps'],
      properties: {
        title: { type: 'string', pattern: label.source },
        steps: scriptSchema.steps,
        modeSwitch: scriptSchema.modeSwitch,
      },
    },
  },
};

function exact(value, schema) {
  return (
    value &&
    typeof value === 'object' &&
    !Array.isArray(value) &&
    Object.keys(value).every((key) => Object.hasOwn(schema, key))
  );
}

export function validateScripts(scripts = []) {
  if (!Array.isArray(scripts) || scripts.length > frameSchema.scripts.maxItems)
    throw Error('Use up to 12 scripts per frame.');
  const seen = new Set();
  for (const item of scripts) {
    if (
      !exact(item, frameSchema.scripts.items.properties) ||
      typeof item.title !== 'string' ||
      !label.test(item.title) ||
      seen.has(item.title) ||
      !Array.isArray(item.steps)
    )
      throw Error('Each script needs a unique title and a list of steps.');
    script({ steps: item.steps, modeSwitch: item.modeSwitch });
    seen.add(item.title);
  }
  return scripts;
}

export function draft(data) {
  if (
    !exact(data, frameSchema) ||
    typeof data.id !== 'string' ||
    !frameIdPattern.test(data.id) ||
    data.id === 'other' ||
    typeof data.name !== 'string' ||
    !label.test(data.name) ||
    (data.pr !== undefined && (!Number.isInteger(data.pr) || data.pr < 1 || data.pr > frameSchema.pr.maximum))
  )
    throw Error('Use a stable frame id, public product name and optional PR number.');
  if (
    data.display !== undefined &&
    (!exact(data.display, frameSchema.display.properties) ||
      ![data.display.width, data.display.height].every((n) => Number.isInteger(n) && n > 0 && n <= pixels.maximum))
  )
    throw Error('Use screen dimensions in pixels.');
  if (data.body !== undefined) {
    const b = data.body;
    if (
      !exact(b, frameSchema.body.properties) ||
      !frameSchema.body.required.every((k) => Number.isFinite(b[k]) && b[k] >= 0 && b[k] <= mm.maximum) ||
      b.depth <= 0 ||
      Math.min(b.width, b.height) <= 2 * b.bezel ||
      2 * b.radius > Math.min(b.width, b.height)
    )
      throw Error('Use valid body dimensions in millimeters.');
  }
  validateScripts(data.scripts);
  return data;
}

export function scriptLinks(id, name, scripts) {
  return validateScripts(scripts).map(({ title, steps, modeSwitch }) => {
    const plan = script({ device: label.test(name) ? name : id.slice(0, 80), steps, modeSwitch });
    return { frame: id, title, id: plan.fragment, usb: plan.usb, modeSwitch };
  });
}

export function mergeScripts(prior = [], additions = []) {
  return [...new Map([...prior, ...additions].map((s) => [s.title, s])).values()];
}

// The catalog can be newer than the running Worker. Reject a bad entry in
// isolation on reads, while still validating every script on write and build.
export function catalogScripts(id, name, scripts = []) {
  if (!Array.isArray(scripts)) return [];
  return scripts.slice(0, frameSchema.scripts.maxItems).flatMap((item) => {
    try {
      return scriptLinks(id, name, [item]);
    } catch {
      console.warn('Skipped an unsupported Gather script');
      return [];
    }
  });
}
