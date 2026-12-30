#!/usr/bin/env python3
"""Writes the shard SDK's reference, skills/glassworks-shard/references/sdk.md, from the KDoc in libs/shard-sdk and the
entity classes of libs/esphome-api, so it says what the code says.

  python3 tools/shards/sdk_reference.py           # writes it
  python3 tools/shards/sdk_reference.py --check   # CI: fails when it isn't what the KDoc says now

One file for people and for agents: glassworks.dev shows it at /docs/shards/sdk, the agent skill reads it, and
`npx @glassworks/shard new` puts it in every new shard. The full HTML reference (Dokka) comes with each library's release.
"""
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'skills/glassworks-shard/references/sdk.md'
SDK = ROOT / 'libs/shard-sdk/src/main/kotlin/dev/glassworks/shard'
ESPHOME = ROOT / 'libs/esphome-api/src/main/kotlin/dev/glassworks/esphome'

# The order a shard meets them in. A public type missing here fails the run, so a new one can't go undocumented.
SECTIONS = [
    ('Your shard', ['Shard', 'ShardContext', 'ShardSdk']),
    ('Events', ['ShardEvent', 'PanelEventKind', 'KeyPress', 'VoiceState', 'PlaybackState', 'TouchGesture', 'ScreenCorner', 'SwipeDirection']),
    ('Settings', ['SettingsHost', 'Setting', 'SettingEntity']),
    ('On the screen', ['OverlayHost', 'OverlayOptions', 'Overlay', 'ScreensaverHost', 'Screensaver', 'FullScreenHost', 'FullScreen', 'ShardTheme', 'ButtonKind', 'ShardStatus', 'ShardDiagnostics', 'PanelControls', 'PanelLight']),
    ('Sound, microphone and camera', ['Claim', 'PanelVolume', 'ShardCamera', 'CameraAnalyzer', 'CameraFrame', 'CameraPlane']),
    ('Words, files and secrets', ['Words', 'ShardAssets', 'SecretStore']),
    ('Home Assistant and other panels', ['HomeAssistantMedia', 'HomeAssistantImage', 'MediaPlayers', 'MediaPlayer', 'MediaPlayerState', 'MediaPlayback', 'MediaCommand',
                                         'MediaCommandResult', 'PeerDirectory', 'Peer']),
]
ENTITIES = ['DeviceIdentity', 'ApiEntity', 'EntityCategory', 'ButtonEntity', 'SwitchEntity', 'NumberEntity', 'SelectEntity', 'TextEntity', 'SensorEntity', 'BinarySensorEntity',
            'TextSensorEntity', 'EventEntity', 'ApiAction', 'ActionArg', 'ActionArgType', 'ActionResponse', 'ActionCall']


@dataclass
class Declaration:
    kind: str       # interface, class, object, enum, entry, fun, val
    name: str
    signature: str
    doc: str
    members: list = field(default_factory=list)


HEAD = re.compile(r'^(?:@\w+(?:\([^)]*\))?\s+)*(?:public\s+)?(?P<mods>(?:(?:abstract|open|sealed|data|enum|override|internal|private|const|fun|companion|inline|operator|protected)\s+)*)'
                  r'(?P<kind>interface|class|object|val|var|fun)\b\s*(?P<name>\w+)?')


def parse(text):
    """The documented public declarations of one Kotlin file, nested ones under the type they're in."""
    lines = text.split('\n')
    top = []
    stack = [(0, None)]  # (indent of the type's own line, its Declaration)
    doc = ''
    i = 0
    while i < len(lines):
        line = lines[i]
        s = line.strip()
        indent = len(line) - len(line.lstrip())
        if s.startswith('/**'):
            block = [s]
            while '*/' not in lines[i]:
                i += 1
                block.append(lines[i].strip())
            doc = kdoc(block)
            i += 1
            continue
        if not s or s.startswith(('//', '@', 'import', 'package')):
            i += 1
            continue
        while len(stack) > 1 and indent <= stack[-1][0]:
            stack.pop()
        parent = stack[-1][1]
        entry = parent is not None and parent.kind == 'enum' and re.match(r'^([A-Z][A-Z_0-9]*)(\(.*\))?[,;]?$', s)
        if entry:
            parent.members.append(Declaration('entry', entry[1], entry[1], doc))
        elif (m := HEAD.match(s)) and (m['name'] or m['kind'] == 'object'):
            mods = m['mods'].split()
            kind = 'interface' if m['kind'] == 'interface' else 'enum' if 'enum' in mods else m['kind']
            if m['kind'] == 'var':
                kind = 'val'
            signature = s
            # A declaration runs on until its brackets close.
            while signature.count('(') > signature.count(')'):
                i += 1
                signature += ' ' + re.sub(r'//.*$', '', lines[i]).strip()
            hidden = {'private', 'internal', 'override', 'protected'} & set(mods) or s.startswith(('private', 'internal'))
            direct = parent is None and indent == 0 or parent is not None and indent == stack[-1][0] + 4
            # What's said beside a parameter goes with the others.
            beside = re.findall(r'/\*\*\s*(.*?)\s*\*/\s*(?:(?:public|override)\s+)*(?:val|var)\s+(\w+)', signature)
            doc += ''.join(f'\n@property {n} {kdoc([t])}' for t, n in beside)
            d = Declaration(kind, m['name'] or 'Companion', tidy(signature), doc)
            if not hidden and direct and (doc or kind in ('interface', 'class', 'object', 'enum')):
                (parent.members if parent else top).append(d)
            if kind in ('interface', 'class', 'object', 'enum') and signature.rstrip().endswith('{') and direct:
                stack.append((indent, d if not hidden else Declaration(kind, '', '', '')))
        doc = ''
        i += 1
    return top


def tidy(signature):
    """A declaration as a reader needs it: without its body, `public` and `override`."""
    s = re.sub(r'\s+', ' ', re.sub(r'/\*.*?\*/', '', signature, flags=re.S))
    depth = 0
    cut = len(s)
    for n, c in enumerate(s):
        if c in '(<[':
            depth += 1
        elif c in ')]' or c == '>' and s[n - 1] != '-':
            depth -= 1
        elif depth == 0 and (c == '{' or c == '=' and s[n - 1] == ' ' or s.startswith(' get()', n)):
            cut = n
            break
    s = s[:cut].strip()
    s = re.sub(r'\b(public|override|internal constructor\(\)|sealed)\s*', '', s)
    s = re.sub(r'\bprivate val (?=\w+:)', '', s)
    s = re.sub(r'(enum class \w+)\((?:private |internal )?val \w+: \w+\)', r'\1', s)  # a number for the wire, no one else's
    s = re.sub(r'\(\s+', '(', re.sub(r',?\s+\)', ')', s))
    return re.sub(r'\s+', ' ', s).strip().removesuffix(':').strip()


def kdoc(block):
    text = '\n'.join(re.sub(r'^(/\*\*|\*/|\*)\s?', '', b).removesuffix('*/').rstrip() for b in block).strip()
    out = []
    code = False
    for line in text.split('\n'):
        if line.startswith('```'):
            code = not code
        if code or line.startswith('```'):
            out.append(line)
            continue
        out.append(re.sub(r'\[([^\]]+)\](?:\[[^\]]+\])?', r'`\1`', line))
    return '\n'.join(out)


def split_tags(doc):
    """KDoc's prose, and its @property and @param lines as (name, text)."""
    prose, tags = [], []
    for line in doc.split('\n'):
        m = re.match(r'^@(?:property|param) (\w+) (.*)$', line)
        if m:
            tags.append([m[1], m[2]])
        elif re.match(r'^@(return|throws|see)\b', line):
            tags.append(['', line])
        elif tags and line.strip():
            tags[-1][1] += ' ' + line.strip()
        else:
            prose.append(line)
    return '\n'.join(prose).strip(), tags


def flat(text):
    return re.sub(r'\s+', ' ', text).strip()


def render(d, level):
    prose, tags = split_tags(d.doc)
    out = [f'{"#" * level} {d.name}', '']
    if prose:
        out += [prose, '']
    out += ['```kotlin', d.signature, '```', '']
    out += [f'- `{n}`: {flat(t)}' if n else f'- {flat(t)}' for n, t in tags]
    nested = [m for m in d.members if m.kind in ('class', 'interface', 'object', 'enum') and m.name != 'Companion']
    inner = [x for m in d.members if m.name == 'Companion' for x in m.members]
    for m in [m for m in d.members if m not in nested and m.name != 'Companion'] + inner:
        body, more = split_tags(m.doc)
        extra = ''.join(f' `{n}`: {flat(t)}' if n else f' {flat(t)}' for n, t in more)
        out.append(f'- `{m.name if m.kind == "entry" else m.signature}`: {flat(body)}{extra}')
    if out[-1]:
        out.append('')
    for m in nested:
        m = Declaration(m.kind, f'{d.name}.{m.name}', m.signature, m.doc, m.members)
        out += render(m, level + 1)
    return out


def reference():
    types = {}
    for f in sorted(SDK.glob('*.kt')):
        types.update({d.name: d for d in parse(f.read_text(encoding='utf-8')) if d.kind in ('interface', 'class', 'object', 'enum')})
    entities = {}
    for name in ('ApiServer.kt', 'Entities.kt', 'Actions.kt'):
        entities.update({d.name: d for d in parse((ESPHOME / name).read_text(encoding='utf-8'))})
    listed = [n for _, names in SECTIONS for n in names]
    if missing := sorted(set(types) - set(listed)):
        sys.exit(f'sdk_reference.py: put {", ".join(missing)} in a section (SECTIONS)')
    if gone := sorted((set(listed) - set(types)) | (set(ENTITIES) - set(entities))):
        sys.exit(f"sdk_reference.py: {', '.join(gone)} isn't public in the source any more")
    version = re.search(r'API_VERSION: Int get\(\) = (\d+)|API_VERSION: Int = (\d+)', (SDK / 'ShardSdk.kt').read_text(encoding='utf-8'))
    out = [
        '# Shard SDK reference', '',
        '<!-- Written by tools/shards/sdk_reference.py from the KDoc. Change the KDoc, then run it. -->', '',
        f'Everything a shard can call, for SDK `apiVersion` {version[1] or version[2]}. SDK types are in `dev.glassworks.shard`, and entities in '
        '`dev.glassworks.esphome`. A panel gives a shard these, Kotlin\'s standard library, Java and Android, and nothing else.', '',
        'Later SDKs only add: keep an `else` in every `when` over `ShardEvent`, `Setting` and the enums.', '',
    ]
    for title, names in SECTIONS:
        out += [f'## {title}', '']
        for n in names:
            out += render(types[n], 3)
    out += ['## Entities and actions', '', 'What `Shard.entities()` returns. Make every object id with `context.objectId("name")`. A panel takes at most five '
            'entities without a category; actions don\'t count.', '']
    for n in ENTITIES:
        out += render(entities[n], 3)
    return re.sub(r'\n{3,}', '\n\n', '\n'.join(out)).rstrip() + '\n'


def main():
    text = reference()
    if '--check' in sys.argv[1:]:
        if not OUT.is_file() or OUT.read_text(encoding='utf-8') != text:
            sys.exit(f"{OUT.relative_to(ROOT).as_posix()} isn't what the KDoc says: run python3 tools/shards/sdk_reference.py")
        return
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(text, encoding='utf-8', newline='\n')
    print(f'{OUT.relative_to(ROOT).as_posix()}: {len(text)} characters')


if __name__ == '__main__':
    main()
