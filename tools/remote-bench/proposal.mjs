import { transports, kilnDiagnostic } from './policy.mjs';

export const VALID_TRANSPORTS = new Set(transports);

export const WRITE_PATTERNS = [
  /\benv\s+(?:save|erase)\b/i,
  /\b(?:rm|mv|cp)\s+/i,
  /\bsetprop\s+persist\./i,
  /\bcmd\s+package\s+(?:install|uninstall|grant|revoke)\b/i,
  /\b(?:mke2fs|mkfs|wipefs|eraseall|blkdiscard|sgdisk|parted|make_f2fs)\b/i,
  /(?:>|\btee\s+)[\s>"']*\/(?:dev|data|system)\//i,
  /\bpush-blob\b/i,
  /\bsaveenv\b/i,
  /\bmmc\s+write\b/i,
  /\bmmc\s+erase\b/i,
  /\bext[24]write\b/i,
  /\bfatwrite\b/i,
  /\bgzwrite\b/i,
  /\bfuse\s+prog\b/i,
  /\bfastboot\s+(flash|erase|flashing)\b/i,
  /\bflash-blob\b/i,
  /\bflash:/i,
  /\bdd\b[^;|&]*\bof=/i,
  /\bflash_erase\b/i,
  /\bnand\s+(write|erase)\b/i,
  /\bsf\s+(write|erase|update)\b/i,
  /\bwrite\s+0x/i,
  /\bpm\s+(install|uninstall|disable|hide|clear|grant|revoke)\b/i,
  /\bsettings\s+put\b/i,
  /\bdpm\s+(set|remove)\b/i,
];

export const VALID_IMPACTS = new Set(['read-only', 'ram-only', 'write']);

export function detectWriteCommand(cmd) {
  for (const pat of WRITE_PATTERNS) {
    if (pat.test(cmd)) return pat.source;
  }
  return null;
}

export function validateProposal(body) {
  if (!body || typeof body !== 'object') return 'Request body must be a JSON object.';
  const { title, explanation, impact, commands, waitPrompt, timeoutMs, paceMs } = body;
  if (body.target !== undefined && body.target !== 'kiln') return 'Unknown request destination.';
  const transport = body.transport ?? 'serial';
  if (!VALID_TRANSPORTS.has(transport)) {
    return '`transport` must be one of: serial, adb, fastboot, fel, rockusb.';
  }
  if (typeof title !== 'string' || !title.trim()) return '`title` is required.';
  if (typeof explanation !== 'string' || explanation.trim().length < 8) {
    return '`explanation` is required (plain-English description of what the command does and why).';
  }
  if (body.attachment !== undefined && (body.kind !== 'action' || !['screenshot', 'artifact', 'pull', 'image'].includes(body.attachment)))
    return 'Unknown attachment request.';
  if (
    body.attachment === 'image'
      ? body.target !== 'kiln' || typeof body.part !== 'string' || !/^[a-z0-9_.-]{1,64}$/i.test(body.part)
      : body.part !== undefined
  )
    return 'Select a saved Kiln partition.';
  if (
    // eslint-disable-next-line no-control-regex -- refuses control characters in an owner-reviewed path
    body.attachment === 'pull' ? typeof body.path !== 'string' || !/^\/[^\x00-\x1f\x7f]{1,1023}$/.test(body.path) : body.path !== undefined
  )
    return 'Provide an absolute Android file path for a pull request.';
  if (body.kind === 'action') {
    return body.commands !== undefined || body.transport !== undefined || body.impact !== undefined
      ? 'Physical actions cannot carry commands, transport or impact.'
      : null;
  }
  if (body.kind !== undefined && body.kind !== 'command') return 'Unknown step kind.';
  if (!VALID_IMPACTS.has(impact)) {
    return '`impact` must be one of: read-only, ram-only, write.';
  }
  if (!Array.isArray(commands) || commands.length === 0 || !commands.every(c => typeof c === 'string' && c.trim().length > 0)) {
    return '`commands` must be a non-empty array of non-empty strings.';
  }
  if (body.target === 'kiln' && (impact !== 'read-only' || !kilnDiagnostic(transport, commands))) {
    return 'Kiln accepts only diagnostic reads, such as getprop sys.boot_completed, uptime or getvar product. Use the standalone bench for other operations.';
  }
  if (impact !== 'write') {
    for (const cmd of commands) {
      if (impact === 'read-only' && /\b(?:reboot|reset|stage-blob|stage-test|booti)\b/i.test(cmd)) {
        return 'State changes require at least ram-only impact.';
      }
      const hit = detectWriteCommand(cmd);
      if (hit) {
        return `Storage-write pattern (${hit}) requires impact="write".`;
      }
    }
  }
  if (waitPrompt !== undefined && typeof waitPrompt !== 'string') return '`waitPrompt` must be a string.';
  if (timeoutMs !== undefined && (typeof timeoutMs !== 'number' || timeoutMs < 1000 || timeoutMs > 600000)) {
    return '`timeoutMs` must be between 1000 and 600000.';
  }
  if (paceMs !== undefined && (typeof paceMs !== 'number' || paceMs < 0 || paceMs > 50)) {
    return '`paceMs` must be between 0 and 50.';
  }
  return null;
}
