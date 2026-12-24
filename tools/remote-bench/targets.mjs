function pathTarget(path) {
  // eslint-disable-next-line security/detect-unsafe-regex -- each repeat ends at a slash: linear
  return path.match(/^\/dev\/block\/(?:[^/]+\/)*by-name\/([\w.-]+)$/)?.[1] ?? path;
}

export function readTarget(transport, command) {
  if (transport === 'fastboot') return command.match(/^read-blob\s+([\w.-]+)$/)?.[1];
  if (transport === 'adb') {
    // eslint-disable-next-line security/detect-unsafe-regex -- non-space and space runs cannot overlap: linear
    const path = command.match(/^pull-blob\s+(\/\S+)(?:\s+\d+)?$/)?.[1];
    if (path) return pathTarget(path);
  }
  if (transport === 'rockusb') {
    const range = command.match(/^read-blob\s+(0x[\da-f]+|\d+)\s+(0x[\da-f]+|\d+)$/i);
    if (range) return 'sectors:' + Number(range[1]) + '+' + Number(range[2]);
  }
}

export function writeTargets(cmd) {
  const targets = new Set();
  for (const m of cmd.matchAll(/\b(?:flash-blob|fastboot\s+(?:flash|erase))\s+([\w.-]+)/gi)) targets.add(m[1]);
  for (const m of cmd.matchAll(/(?:\bof=|\bpush-blob\s+\S+\s+\S+\s+|>>?\s*|\btee\s+)["']?(\/[^\s;"'|&]+)/gi)) targets.add(pathTarget(m[1]));
  if (/\b(?:saveenv|env\s+(?:save|erase))\b/i.test(cmd)) targets.add('env');
  for (const m of cmd.matchAll(/\bmmc\s+(?:write\s+\S+|erase)\s+((?:0x)?[\da-f]+)\s+((?:0x)?[\da-f]+)\b/gi)) {
    targets.add('sectors:' + parseInt(m[1], 16) + '+' + parseInt(m[2], 16));
  }
  if (/\b(?:pm|cmd\s+package|setprop\s+persist\.|settings|dpm)\b/i.test(cmd)) targets.add('userdata');
  for (const m of cmd.matchAll(/\b(?:rm|mv|cp)\s+([^;|&"']+)/g)) {
    const args = m[1]
      .trim()
      .split(/\s+/)
      .filter(a => !a.startsWith('-'));
    for (const path of m[0].startsWith('cp ') ? args.slice(-1) : args) targets.add(pathTarget(path));
  }
  return [...targets];
}
