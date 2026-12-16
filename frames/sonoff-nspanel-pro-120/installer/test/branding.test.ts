import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, it } from 'vitest';

const repo = join(__dirname, '../../../..');
const out = join(repo, 'branding/sonoff-nspanel-pro-120');
const sha = (file: string) => createHash('sha256').update(readFileSync(file)).digest('hex');

it('ships the boot artwork generated for the NSPanel Pro 120 display and scale', () => {
  const frame = JSON.parse(readFileSync(join(__dirname, '../../design/frame.json'), 'utf8'));
  const manifest = JSON.parse(readFileSync(join(out, 'outputs.json'), 'utf8'));
  expect(manifest.target).toEqual({
    name: frame.name, width: frame.display.width, height: frame.display.height,
    android_api: frame.boot.androidApi, splash: frame.boot.splash, scale_floor: frame.boot.scaleFloor, fps: frame.boot.fps,
    zip_budget: null, rotate: null, compact_budget: null,
  });
  for (const file of ['generate.py', 'stack.py', 'formats.py', 'target.py', 'compact.py']) {
    const path = `branding/boot/${file}`;
    expect(sha(join(repo, path)), path).toBe(manifest.inputs[path]);
  }
  for (const file of ['bootanimation.zip', 'bootlogo.bmp', 'preview.webp', 'splash-landscape.png']) {
    expect(sha(join(out, file)), file).toBe(manifest.outputs[file]);
  }
});
