#!/usr/bin/env python3
"""The catalogs' checks (docs/i18n.md, "Checks in CI"), for the panel's Kotlin catalogs and the web's.

A catalog is a folder of `<lang>.json` files, flat keys to ICU MessageFormat texts in the subset every Glassworks
formatter reads (pane-api's Message, kiln/packages/i18n's message.ts), English (`en.json`) the source. For each:

- every text parses, in that subset;
- every language is one of languages.json's, and has only keys English has;
- a translation uses the same arguments as English, and its plurals give each form its language needs, and no form
  it doesn't have (CLDR, languages.json);
- for Kotlin and web lookups, every key the code asks for is in `en.json`, and every key in `en.json` is asked for;
- for shards, each language the shard supplies has every English key, including keys built at run time;
- on the web, a translation may name a form of an argument English names (`{the.dat}` for `{the}`), one of its
  language's `forms` (languages.json), for a Noun the code passes (kiln/packages/i18n, translator.ts).

And each frame's translated words, `frames/<id>/design/words/<lang>.json`: only installer.json's text, in its shape,
and a `theForms` beside a `the` giving only that language's forms (docs/i18n.md, "A frame's words"). Its `frame` and
`recovery` sections are frame.json's and recovery.json's text the same way. Likewise each
pane's, `words/<lang>.json` beside its pane.json: only its `name`, `does` and blueprints' `summary` (docs/i18n.md,
"A pane's words").

Where they are:

- Kotlin: every `<module>/src/main/resources/dev/glassworks/i18n/<name>/`, asked for through a `Catalog("<name>")`
  bound to a name in that module's code (`private val T = Catalog("timers")`, then `T("timers.board.title", ...)`); a
  file that binds the name asks its own catalog, so two files of a module can each call theirs T.
- Web: each `--web CATALOGS=SOURCES` pair (default: Kiln's and the site's, where they exist), a folder of `<namespace>/<lang>.json`
  asked for as `t('key')` or `t("key", {...})` anywhere under SOURCES.
- Shards: each `shards/<id>/src/main/shard/words/`, read through the shard's Words API.

A key is asked for by its literal, the call's first argument: a key built at run time can't be checked, so the code
doesn't build them.

And a ratchet (ratchet.json): per Gradle module, how many English texts are still written straight into the code
rather than a catalog (what counts: [ui_literals]). A module's count may only go down: a higher one fails, and a lower
one fails until `--update-ratchet` writes it, so the next change can't spend it.

Exit 0 when all is well, 1 with each problem on its own line. Stdlib only.
"""
from __future__ import annotations

import argparse
import fnmatch
import json
import os
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LANGUAGES = ROOT / 'pane-api/src/main/resources/dev/glassworks/i18n/languages.json'
RATCHET = Path(__file__).resolve().parent / 'ratchet.json'
WEB_DEFAULT = ('kiln/apps/kiln/src/i18n/catalogs', 'kiln/apps/kiln/src')
# glassworks.dev's, whose pages are rendered on the server: it imports its catalogs itself, with no loaders to generate.
WEB_SITE = ('site/src/i18n/catalogs', 'site/src')
SKIP_DIRS = {'build', 'node_modules', '.gradle', '.git', '.next', 'dumps', '.kotlin'}


# ------------------------------------------------------------------------------------------------ the message subset

class MessageError(ValueError):
    pass


PLURAL_KEYS = {'zero', 'one', 'two', 'few', 'many', 'other'}
# Prepositions that merge with the article a device's name starts with ("de" + "el Mirror" is "del Mirror"), so a web text
# asks for the form. Not Portuguese `de`: before an infinitive it stays apart ("antes de o Mirror parar").
MERGES = {'es': ('de', 'a'), 'fr': ('de', 'à'), 'it': ('di', 'a', 'da', 'in', 'su'), 'pt-BR': ('em', 'a', 'por')}
EXACT = re.compile(r'=\d+$')


@dataclass
class Parsed:
    arguments: set = field(default_factory=set)
    plurals: list = field(default_factory=list)  # each plural's option keys
    # What the text says: ('text', words), ('arg', name), ('number', name) for `{n, number}` and a plural's `#`, and
    # ('plural' or 'select', name, {option: nodes}). tolgee.py compares texts by it.
    tree: list = field(default_factory=list)


def parse(src: str) -> Parsed:
    """[src] in the subset, or a MessageError: the same parser as pane-api's Message and the web's message.ts."""
    out = Parsed()
    i = 0

    def fail(what):
        raise MessageError(f'{what} at {i}')

    def ws():
        nonlocal i
        while i < len(src) and src[i].isspace():
            i += 1

    def word():
        nonlocal i
        start = i
        while i < len(src) and not src[i].isspace() and src[i] not in ',{}':
            i += 1
        if i == start:
            fail('expected a name')
        return src[start:i]

    def message(nested, in_plural):
        """The nodes up to the end, or to the `}` that closes this option. [in_plural] is the argument `#` stands for."""
        nonlocal i
        nodes, text = [], []

        def flush():
            if text:
                nodes.append(('text', ''.join(text)))
                text.clear()

        while i < len(src):
            c = src[i]
            if c == "'":
                nxt = src[i + 1] if i + 1 < len(src) else ''
                if nxt == "'":
                    text.append("'")
                    i += 2
                    continue
                if nxt in ('{', '}') or (in_plural and nxt == '#'):
                    i += 1
                    while True:
                        if i >= len(src):
                            fail('unclosed quote')
                        if src[i] == "'":
                            if i + 1 < len(src) and src[i + 1] == "'":
                                text.append("'")
                                i += 2
                                continue
                            i += 1
                            break
                        text.append(src[i])
                        i += 1
                    continue
                text.append(c)
                i += 1
                continue
            if c == '}':
                if nested:
                    flush()
                    return nodes
                fail('unmatched }')
            if c == '{':
                flush()
                nodes.append(argument(in_plural))
                continue
            if c == '#' and in_plural:
                flush()
                nodes.append(('number', in_plural))
            else:
                text.append(c)
            i += 1
        if nested:
            fail('unclosed {')
        flush()
        return nodes

    def argument(in_plural):
        nonlocal i
        i += 1
        ws()
        name = word()
        out.arguments.add(name)
        ws()
        if i < len(src) and src[i] == '}':
            i += 1
            return 'arg', name
        if i >= len(src) or src[i] != ',':
            fail('expected , or }')
        i += 1
        ws()
        kind = word()
        ws()
        if kind == 'number':
            if i >= len(src) or src[i] != '}':
                fail('a number takes no style')
            i += 1
            return 'number', name
        if kind not in ('plural', 'select'):
            fail(f'unknown type {kind}')
        if i >= len(src) or src[i] != ',':
            fail('expected ,')
        i += 1
        keys, options = [], {}
        while True:
            ws()
            if i < len(src) and src[i] == '}':
                i += 1
                break
            if i >= len(src):
                fail('unclosed {')
            key = word()
            if kind == 'plural' and key not in PLURAL_KEYS and not EXACT.match(key):
                fail(f'not a plural form: {key}')
            if kind == 'plural' and EXACT.match(key):
                key = '=' + (key[1:].lstrip('0') or '0')  # `=01` is `=1`
            if key in keys:
                fail(f'{key} twice')
            keys.append(key)
            ws()
            if i >= len(src) or src[i] != '{':
                fail('expected {')
            i += 1
            options[key] = message(True, name if kind == 'plural' else in_plural)
            i += 1
        if 'other' not in keys:
            fail(f'{kind} needs other')
        if kind == 'plural':
            out.plurals.append(keys)
        return kind, name, options

    out.tree = message(False, '')
    return out


# ------------------------------------------------------------------------------------------------ catalogs

@dataclass
class Catalog:
    """One catalog: its folder, a name for messages, and the keys its code asks for."""
    name: str
    folder: Path
    used: set
    # Where each used key is asked for, for the message.
    where: dict
    # Literal starts of keys built at run time (t(`shell.browser.${state}`)): every English key under one is asked for.
    prefixes: set = field(default_factory=set)
    # Where the code names the catalog (Kotlin: `Catalog("timers")`), if it does.
    bound_at: str = ''


def load_languages(path: Path = LANGUAGES) -> dict:
    data = json.loads(path.read_text(encoding='utf-8'))
    return {tag: {'categories': set(v['plural']) | {'other'}, 'counts': set(v['counts']), 'forms': set(v.get('forms', []))}
            for tag, v in data.items() if not tag.startswith('_')}


def walk(base: Path, pattern: str):
    """Files and folders under [base] whose name matches [pattern], build output and dependencies left out."""
    for d, dirs, files in os.walk(base):
        dirs[:] = sorted(x for x in dirs if x not in SKIP_DIRS)
        for name in dirs + sorted(files):
            if fnmatch.fnmatch(name, pattern):
                yield Path(d) / name


def rel(p: Path, root: Path) -> str:
    try:
        return p.relative_to(root).as_posix()
    except ValueError:
        return p.as_posix()


# `val T = Catalog("timers")` in code, not in a comment (a KDoc's example names no catalog).
CATALOG_BINDING = re.compile(
    r'^(?![ \t]*(?:\*|//|/\*))[^\n]*?\b(?:val|var)\s+(\w+)\s*(?::\s*Catalog\s*)?=\s*Catalog\(\s*"([^"]+)"\s*\)', re.M)


# A line that is a comment, a KDoc's or a `//` one: a key named there is an example, not a lookup.
COMMENT_LINE = re.compile(r'[ \t]*(?:\*|//|/\*)')


def kotlin_catalogs(root: Path) -> list[Catalog]:
    """Every Kotlin catalog under [root], with the keys its module's code asks for."""
    out = []
    # Every module with code or a catalog: a module's code asks only its own catalogs.
    modules = {p.parent for p in walk(root, 'build.gradle.kts') if (p.parent / 'src/main').is_dir()}
    for module in sorted(modules):
        folder = module / 'src/main/resources/dev/glassworks/i18n'
        sources = [p for d in ('src/main/java', 'src/main/kotlin', 'src/withShards/java', 'src/selfUpdate/java', 'src/shardHost/java', 'src/play/java') if (module / d).is_dir() for p in walk(module / d, '*.kt')]
        texts = {p: p.read_text(encoding='utf-8') for p in sources}
        bound = {}  # catalog name -> where the code first names it
        for p, t in texts.items():
            for m in CATALOG_BINDING.finditer(t):
                bound.setdefault(m.group(2), f'{rel(p, root)}:{t.count(chr(10), 0, m.start()) + 1}')
        have = {c.name for c in folder.iterdir() if c.is_dir()} if folder.is_dir() else set()
        for name in sorted(have | set(bound)):
            cat = folder / name
            names = {m.group(1) for t in texts.values() for m in CATALOG_BINDING.finditer(t) if m.group(2) == name}
            used, where, prefixes = set(), {}, set()
            for p, t in texts.items():
                # A file that binds a name itself asks its own catalog through it (`private val T` is the file's), so
                # two files of a module can each call theirs T; a file that doesn't asks every catalog bound to it.
                own = {m.group(1): m.group(2) for m in CATALOG_BINDING.finditer(t)}
                for n in names:
                    if own.get(n, name) != name:
                        continue
                    for m in re.finditer(r'(?<![\w.])' + re.escape(n) + r'(?:\.text)?\(\s*"([^"\\$]+)("|\$\{)', t):
                        if COMMENT_LINE.match(t, t.rfind('\n', 0, m.start()) + 1):
                            continue  # a KDoc's example (`T("timers.board.title")`) asks for nothing
                        if m.group(2) != '"':
                            prefixes.add(m.group(1))  # T("timers.${kind}"): a key built from a literal start
                            continue
                        used.add(m.group(1))
                        where.setdefault(m.group(1), f'{rel(p, root)}:{t.count(chr(10), 0, m.start()) + 1}')
            out.append(Catalog(f'{rel(module, root)}: {name}', cat, used, where, prefixes, bound.get(name, '')))
    return out


# `t('key')`, `t("key", {...})`, and a sentence with markup in it, `rich(t, 'key', {...})` (Kiln's i18n/rich.tsx). A key
# has a dot (`shell.title`), so a local helper's `t('first-start')` isn't one.
WEB_CALL = re.compile(r'''(?<![\w.$])(?:t\(|rich\(\s*t\s*,)\s*(['"])([^'"\\$\s]+\.[^'"\\$\s]+)\1''')
# t(`shell.browser.${state}`): a key built from a literal start.
WEB_TEMPLATE = re.compile(r'''(?<![\w.$])t\(\s*`([^`$\s]+\.[^`$\s]*)\$\{''')
WEB_SOURCES = ('.ts', '.tsx', '.js', '.mjs', '.svelte', '.vue', '.html')


def web_catalogs(catalogs: Path, sources: Path, root: Path) -> list[Catalog]:
    """Each namespace of a web catalog root: all of them share the keys asked for under [sources]."""
    used, where, prefixes = set(), {}, set()
    for p in walk(sources, '*'):
        if p.suffix not in WEB_SOURCES or not p.is_file() or 'test' in p.relative_to(sources).parts:
            continue
        t = p.read_text(encoding='utf-8')
        for m in WEB_CALL.finditer(t):
            used.add(m.group(2))
            where.setdefault(m.group(2), f'{rel(p, root)}:{t.count(chr(10), 0, m.start()) + 1}')
        prefixes.update(m.group(1) for m in WEB_TEMPLATE.finditer(t))
    out = [Catalog(f'{rel(ns, root)}', ns, set(), {}) for ns in sorted(catalogs.iterdir()) if ns.is_dir()]
    # The namespaces share the code: a key is used if asked for anywhere; each is checked against all of English.
    for c in out:
        c.used, c.where, c.prefixes = used, where, prefixes
    return out


def read_catalog(path: Path, problems: list, root: Path):
    try:
        data = json.loads(path.read_text(encoding='utf-8'))
    except (OSError, ValueError) as e:
        problems.append(f'{rel(path, root)}: not JSON ({e})')
        return None
    if not isinstance(data, dict):
        problems.append(f'{rel(path, root)}: not an object of keys to texts')
        return None
    out = {}
    for k, v in data.items():
        if not isinstance(v, str):
            problems.append(f'{rel(path, root)}: {k} is not a string')
        else:
            out[k] = v
    return out


def check_catalogs(catalogs: list[Catalog], languages: dict, root: Path, shared_keys: bool = False,
                   shard_words: bool = False) -> list[str]:
    problems = []
    english_all = {}
    for c in catalogs:
        en_path = c.folder / 'en.json'
        if not en_path.is_file():
            bound = f'{c.bound_at}: Catalog("{c.folder.name}") reads ' if c.bound_at else ''
            problems.append(f'{bound}{rel(c.folder, root)}: no en.json, the source every language is checked against')
            continue
        en = read_catalog(en_path, problems, root) or {}
        english_all.update(en)
        parsed_en = {}
        for k, v in en.items():
            try:
                parsed_en[k] = parse(v)
            except MessageError as e:
                problems.append(f'{rel(en_path, root)}: {k}: {e} in {json.dumps(v, ensure_ascii=False)}')
                continue
            problems += plural_problems(rel(en_path, root), k, parsed_en[k], 'en', languages)
        for f in sorted(c.folder.glob('*.json')):
            lang = f.stem
            if lang == 'en':
                continue
            where = rel(f, root)
            if lang not in languages:
                problems.append(f'{where}: {lang} is not a language in languages.json')
                continue
            texts = read_catalog(f, problems, root) or {}
            if shard_words:
                for k in sorted(en.keys() - texts.keys()):
                    problems.append(f'{where}: {k} is missing')
            for k, v in texts.items():
                problems += translation_problems(where, k, v, en, parsed_en, lang, languages, shared_keys)
        if not shared_keys and not shard_words:
            problems += usage_problems(c, set(en), root)
    if shared_keys and catalogs:
        # Web namespaces: the code's keys against every namespace's English together.
        c = catalogs[0]
        problems += usage_problems(Catalog(rel(c.folder.parent, root), c.folder.parent, c.used, c.where, c.prefixes),
                                   set(english_all), root)
    return problems


def translation_problems(where: str, k: str, v: str, en: dict, parsed_en: dict, lang: str, languages: dict,
                         shared_keys: bool) -> list[str]:
    """What is wrong with one translation, [v] of key [k]. tolgee.py asks this of each text before it lands."""
    problems = []
    if v.strip() == 'undefined':
        problems.append(f'{where}: {k} contains the literal "undefined" instead of a translation')
    if k not in en:
        problems.append(f'{where}: {k} is not in en.json')
        return problems
    try:
        p = parse(v)
    except MessageError as e:
        problems.append(f'{where}: {k}: {e} in {json.dumps(v, ensure_ascii=False)}')
        return problems
    if k in parsed_en and not same_arguments(p.arguments, parsed_en[k].arguments,
                                             languages[lang]['forms'] if shared_keys else set()):
        problems.append(f'{where}: {k} uses {sorted(p.arguments)}, English {sorted(parsed_en[k].arguments)}'
                        + (f' (forms {lang} has: {", ".join(sorted(languages[lang]["forms"]))})'
                           if shared_keys and languages[lang]['forms'] else ''))
    if shared_keys and (merged := re.search(rf"\b({'|'.join(MERGES.get(lang, ())) or '(?!)'}) \{{the\}}", v, re.IGNORECASE)):
        form = merged[1].lower().replace('à', 'a')
        problems.append(f'{where}: {k} has "{merged[0]}", where {lang} merges the two: {{the.{form}}}')
    return problems + plural_problems(where, k, p, lang, languages)


def same_arguments(translated: set, english: set, forms: set) -> bool:
    """Whether a translation names English's arguments: each one, as itself or as one of [forms] (`{the.dat}`), and no other."""
    def base(a: str) -> str | None:
        if a in english:
            return a
        name, dot, form = a.partition('.')
        return name if dot and name in english and form in forms else None
    bases = [base(a) for a in translated]
    return None not in bases and set(bases) == english


def plural_problems(where: str, key: str, parsed: Parsed, lang: str, languages: dict) -> list[str]:
    out = []
    info = languages[lang]
    for forms in parsed.plurals:
        named = {f for f in forms if not f.startswith('=')}
        extra = named - info['categories']
        if extra:
            out.append(f'{where}: {key}: {lang} has no plural form {", ".join(sorted(extra))} '
                       f'(it has {", ".join(sorted(info["categories"]))})')
        missing = info['counts'] - named
        if missing:
            out.append(f'{where}: {key}: {lang} needs plural form {", ".join(sorted(missing))} too')
    return out


def usage_problems(c: Catalog, english: set, root: Path) -> list[str]:
    out = []
    for k in sorted(c.used - english):
        out.append(f'{c.where.get(k, c.name)}: asks for {k}, which no en.json under {rel(c.folder, root)} has')
    for prefix in sorted(c.prefixes):
        if not any(k.startswith(prefix) for k in english):
            out.append(f'{rel(c.folder, root)}: the code builds keys from {prefix}..., and en.json has none')
    for k in sorted(k for k in english - c.used if not any(k.startswith(p) for p in c.prefixes)):
        out.append(f'{rel(c.folder, root)}/en.json: {k} is never asked for in the code')
    return out


# ------------------------------------------------------------------------------------------------ a frame's words

# installer.json's sections with text a person reads, and in each, the keys that aren't: notes for maintainers (`why`),
# the names a browser's USB list shows (`pick`, `felPick`, `pickNames`, `listed`), links and commands, and what the code reads as
# data (a release line, a board, an ABI, asset and storage names, a status's tone, a row's id). In `flows` and
# `onDevice`, only a step's `title` is text, and what the on-device page says it needs (`onDevice.needs`). And whatever the key, an English value that reads as a link, a path or an
# identifier (`kiln.mirror.flashed`, `arm64-v8a`, `msm8916`) isn't text either. Two `line`s are text: a Silent updates
# state's (`silent.on.line`), the sentence Done shows under its word, and the one on Kiln's Screen lock card
# (`screenLock.line`); elsewhere a `line` is a release line.
FRAME_TEXT = ('words', 'device', 'picker', 'flows', 'onDevice')
FRAME_TITLES_ONLY = {'flows', 'onDevice'}
NOT_FRAME_TEXT = {'$comment', 'why', 'pick', 'picks', 'felPick', 'pickNames', 'listed', 'help', 'undoCli', 'follow', 'route', 'id',
                  'action', 'guide', 'line', 'abi', 'board', 'assets', 'storage', 'tone', 'level3'}
NOT_TEXT_VALUE = re.compile(r'\S*(://|[/_.:#@=])\S*|\S*\d\S*|[a-z]+(-[a-z0-9]+)+')


# A words file's other sections, each from a file beside installer.json: which of its strings a person reads.
OTHER_FRAME_TEXT = {
    'frame': ('frame.json', re.compile(r'frame\.(?:summary|legacy)')),
    'recovery': ('recovery.json', re.compile(r'recovery\.(?:button\.what|button\.bridge\.header\.(?:orientation|warning)|uart\.what|ready\.says|labels\.\w+)')),
}


def not_frame_text(key: str, path: str) -> bool:
    """Whether [key] at [path] (where its object sits) is data, not text: NOT_FRAME_TEXT, except a Silent updates or Screen lock line."""
    return key in NOT_FRAME_TEXT and not (key == 'line' and ('.silent.' in f'.{path}.' or path.endswith('.screenLock')))


def is_frame_text(english: str) -> bool:
    """Whether an installer.json string reads as text a person reads, not a link, path or identifier."""
    return bool(english.strip()) and not NOT_TEXT_VALUE.fullmatch(english.strip())


def check_frame_words(root: Path, languages: dict) -> list[str]:
    problems = []
    for words in sorted((root / 'frames').glob('*/design/words/*.json')):
        where = rel(words, root)
        lang = words.stem
        if lang == 'en' or lang not in languages:
            problems.append(f'{where}: {lang} is not a translation languages.json has (English is installer.json)')
            continue
        design = words.parent.parent
        installer = design / 'installer.json'
        try:
            data = json.loads(words.read_text(encoding='utf-8'))
            # A tested device has no install of its own, so its words are only frame.json's.
            only_other = isinstance(data, dict) and set(data) <= set(OTHER_FRAME_TEXT) and not installer.is_file()
            english = {} if only_other else json.loads(installer.read_text(encoding='utf-8'))
        except (OSError, ValueError) as e:
            problems.append(f'{where}: not JSON beside an installer.json ({e})')
            continue
        if not isinstance(data, dict):
            problems.append(f'{where}: not an object')
            continue
        for k, v in data.items():
            if k in OTHER_FRAME_TEXT:
                problems += other_words_problems(where, design, k, v)
            elif k not in FRAME_TEXT:
                problems.append(f'{where}: {k}: not a section with text ({", ".join([*FRAME_TEXT, *OTHER_FRAME_TEXT])})')
            elif k not in english:
                problems.append(f'{where}: {k}: installer.json has none')
            else:
                problems += frame_words_problems(where, k, v, english[k], languages[lang]['forms'], k in FRAME_TITLES_ONLY)
    return problems


def other_words_problems(where: str, design: Path, section: str, value) -> list[str]:
    """A words file's [section] against its own source beside installer.json: only the text a person reads."""
    source, text = OTHER_FRAME_TEXT[section]
    try:
        english = json.loads((design / source).read_text(encoding='utf-8'))
    except (OSError, ValueError) as e:
        return [f'{where}: {section}: no {source} to translate ({e})']

    def leaves(v, path):
        if isinstance(v, dict):
            for k, x in v.items():
                yield from leaves(x, f'{path}.{k}')
        else:
            yield path
    out = [f'{where}: {p}: not text a person reads' for p in leaves(value, section) if not text.fullmatch(p)]
    return out or frame_words_problems(where, section, value, english, set(), False, source)


def frame_words_problems(where: str, path: str, value, english, forms: set, titles_only: bool,
                         source: str = 'installer.json') -> list[str]:
    """[value] against [source]'s [english] at [path]: the same shape, text only, and `theForms` beside `the`."""
    if isinstance(english, str):
        if (titles_only and not path.endswith('.title') and not path.startswith('onDevice.needs.')) or not is_frame_text(english):
            return [f'{where}: {path}: not text a person reads']
        return [] if isinstance(value, str) and value.strip() else [f'{where}: {path}: should be text, as in {source}']
    if isinstance(english, list):
        if not isinstance(value, list) or len(value) != len(english):
            return [f'{where}: {path}: should be a list of {len(english)}, as in {source}']
        out = []
        for i, (v, e) in enumerate(zip(value, english)):
            out += frame_words_problems(where, f'{path}[{i}]', v, e, forms, titles_only, source)
        return out
    if isinstance(english, dict):
        if not isinstance(value, dict):
            return [f'{where}: {path}: should be an object, as in {source}']
        out = []
        for k, v in value.items():
            at = f'{path}.{k}'
            if k == 'theForms' and isinstance(english.get('the'), str):
                if not isinstance(v, dict):
                    out.append(f'{where}: {at}: should be an object of forms to text')
                    continue
                for form, text in v.items():
                    if form not in forms:
                        has = ', '.join(sorted(forms)) or 'none'
                        out.append(f'{where}: {at}.{form}: not a form this language has (languages.json: {has})')
                    elif not isinstance(text, str) or not text.strip():
                        out.append(f'{where}: {at}.{form}: should be text')
            elif not_frame_text(k, path):
                out.append(f'{where}: {at}: not text a person reads, so not translated')
            elif k not in english:
                out.append(f'{where}: {at}: {source} has none')
            else:
                out += frame_words_problems(where, at, v, english[k], forms, titles_only, source)
        return out
    return [f'{where}: {path}: not text a person reads']


# ------------------------------------------------------------------------------------------------ a pane's words

# Where pane.json files are (packages/frame-card/scripts/panes.mjs's MODULE_ROOTS), and the parts of one a person
# reads: its name, its one line, and each blueprint's summary. Its id, stage, hardware, frame, docs path and the
# blueprints' files are data. A pane's words go in `words/<lang>.json` beside its pane.json and icon.svg; a blueprint's
# summary there goes with its `file`, pane.json's id for it, so the list's order doesn't matter.
PANE_ROOTS = ('libs', 'core', 'pane-api', 'engines', 'panes', 'frames')
PANE_TEXT = ('name', 'does', 'blueprints')
NOT_WALKED = {'build', '.gradle', '.kotlin', 'node_modules', '.git'}


def pane_files(root: Path) -> list[Path]:
    """Every pane.json in a module's src/main, under [PANE_ROOTS]."""
    out = []
    for top in PANE_ROOTS:
        if (root / top).is_dir():
            out += [p for p in (root / top).rglob('pane.json')
                    if '/src/main/' in p.as_posix() and not NOT_WALKED & set(p.relative_to(root).parts)]
    return sorted(out)


def check_pane_words(root: Path, languages: dict) -> list[str]:
    problems = []
    for pane in pane_files(root):
        for words in sorted((pane.parent / 'words').glob('*')):
            where = rel(words, root)
            lang = words.stem
            if words.suffix != '.json' or lang == 'en' or lang not in languages:
                problems.append(f'{where}: not <lang>.json for a translation languages.json has (English is pane.json)')
                continue
            try:
                english = json.loads(pane.read_text(encoding='utf-8'))
                data = json.loads(words.read_text(encoding='utf-8'))
            except (OSError, ValueError) as e:
                problems.append(f'{where}: not JSON beside a pane.json ({e})')
                continue
            if not isinstance(data, dict):
                problems.append(f'{where}: not an object')
                continue
            for k, v in data.items():
                if k not in PANE_TEXT:
                    problems.append(f'{where}: {k}: not text a person reads ({", ".join(PANE_TEXT)} are)')
                elif k not in english:
                    problems.append(f'{where}: {k}: pane.json has none')
                elif k == 'blueprints':
                    problems += blueprint_words_problems(where, v, english[k])
                else:
                    problems += frame_words_problems(where, k, v, english[k], set(), False, 'pane.json')
    return problems


def blueprint_words_problems(where: str, value, english) -> list[str]:
    """A words file's blueprints: a list of `{file, summary}`, each `file` one of pane.json's blueprints, once."""
    files = {b.get('file') for b in english if isinstance(b, dict)} if isinstance(english, list) else set()
    if not isinstance(value, list):
        return [f'{where}: blueprints: should be a list of {{file, summary}}']
    out, seen = [], set()
    for i, b in enumerate(value):
        at = f'blueprints[{i}]'
        if not isinstance(b, dict):
            out.append(f'{where}: {at}: should be an object with a file and a summary')
            continue
        f = b.get('file')
        if f not in files:
            out.append(f'{where}: {at}.file: names no blueprint of pane.json ({f!r})')
        elif f in seen:
            out.append(f'{where}: {at}.file: {f} twice')
        seen.add(f)
        for k, v in b.items():
            if k == 'summary':
                if not isinstance(v, str) or not v.strip():
                    out.append(f'{where}: {at}.summary: should be text, as in pane.json')
            elif k != 'file':
                out.append(f'{where}: {at}.{k}: not text a person reads')
    return out


# ------------------------------------------------------------------------------------------------ the ratchet

# The ratchet counts what a person could read: every literal in a module's main Kotlin code that looks like English
# text (a word, and a space or a capital: so not "tnum", a prefs key or a catalog key), but
# - not on a line that logs (Log.w, EspHomeLog.i, log(...), println) or in a comment;
# - not an exception's or a check's message (error, require, check, throw ...Exception), which a person reads only in
#   the log;
# - not an identifier, a URL or a path (no space, and a `-_.:/@#=`), nor one word in capitals (an enum, an HTTP verb);
# - not an entity's `name = "..."`: entity names stay English in 1.2 (docs/i18n.md);
# - not a thread's, a bake's or a tag's name.
# Matching only UI calls (setText, `text =`, a SettingsItem's title) missed most of it: the settings pass their texts
# positionally, through helpers (switch("Full screen", ...)) and constants. This errs the other way, and counts the
# odd string no one reads; the count only has to go down.
TEMPLATE = re.compile(r'\$\{[^}]*\}|\$\w+')
LOG_LINE = re.compile(r'\b\w*Log\.\w+\(|\blog\w*\(|\bwarn\w*\(|\bprintln\(|\bprint\(|System\.(?:out|err)')
NOT_TEXT_BEFORE = re.compile(
    r'(?:\b(?:error|require|requireNotNull|check|checkNotNull|TODO|assert)\s*\(\s*\{?\s*'
    r'|\b\w*(?:Exception|Error)\(\s*|\bthrow\s+\w+\(\s*'
    r'|\bTAG\s*(?::\s*String\s*)?=\s*|\bname\s*=\s*|\b(?:brand|modelName)\s*=\s*|\bmodel\s*==\s*|\bThread\([^"\n]*,\s*|\bBakery\.bake\(\s*|\bnewThread\(\s*'
    r'|@\w+\(\s*)$')
# An identifier, not text: a token with a separator in it, all capitals, or one word in camel case with at least two
# humps (`AndroidKeyStore`, `ClickableViewAccessibility`) or with a digit inside it followed by lower case
# (`SHA256withECDSA`). Prose has neither. `Calling`, `Front door`, and names and units people read (`AirPlay`,
# `ChromeOS`, `Zigbee2MQTT`, `MiB`, which French writes `Mio`) stay text.
IDENTIFIER = re.compile(r'^[^\s]*[-_.:/@#=][^\s]*$|^[A-Z0-9_]+$'
                        r'|^[A-Za-z]*[a-z][A-Z][a-z]+[A-Z][A-Za-z0-9]*$|^[A-Za-z]+[0-9]+[a-z][A-Za-z0-9]*$')


def english(s: str) -> bool:
    words = TEMPLATE.sub(' ', s).strip()
    if not re.search(r'[A-Za-z]{2,}', words) or IDENTIFIER.match(words):
        return False
    return ' ' in words or bool(re.match(r'[A-Z]', words))


def literals(code: str):
    """The string literals on one line of Kotlin, each template (`$x`, `${...}`, quotes inside it too) made a space."""
    i, n = 0, len(code)
    while i < n:
        if code[i] == "'":  # a char literal: '"' isn't a string
            j = code.find("'", i + 2 if i + 1 < n and code[i + 1] == '\\' else i + 1)
            i = (j + 1) if j > i else n
            continue
        if code[i] != '"':
            i += 1
            continue
        start, i, out = i, i + 1, []
        while i < n and code[i] != '"':
            if code[i] == '\\':
                out.append(code[i:i + 2]); i += 2
            elif code.startswith('${', i):
                depth, i = 1, i + 2
                while i < n and depth:
                    depth += {'{': 1, '}': -1}.get(code[i], 0)
                    i += 1
                out.append(' ')
            else:
                out.append(code[i]); i += 1
        yield start, ''.join(out)
        i += 1


def ui_literals(text: str) -> int:
    n = 0
    in_comment = False
    for line in text.splitlines():
        s = line.strip()
        if in_comment:
            if '*/' in s:
                in_comment = False
            continue
        if s.startswith('/*') and '*/' not in s:
            in_comment = True
            continue
        if s.startswith(('//', '*', '/*', 'import ', 'package ')) or LOG_LINE.search(s):
            continue
        code = line.split(' // ')[0]
        for start, content in literals(code):
            if english(content) and not NOT_TEXT_BEFORE.search(code[:start]):
                n += 1
    return n


def gradle_modules(root: Path) -> list[Path]:
    """The Gradle modules that can draw text: not libs/, which don't depend on Glassworks, so have no catalog."""
    return sorted(p.parent for p in walk(root, 'build.gradle.kts')
                  if (p.parent / 'src/main').is_dir() and p.parent.relative_to(root).parts[:1] != ('libs',))


def ratchet_counts(root: Path) -> dict:
    out = {}
    modules = gradle_modules(root)
    for m in modules:
        # A module nested in another (a test app) is its own: the outer one doesn't count it.
        inner = [o for o in modules if o != m and m in o.parents]
        n = 0
        for d in ('src/main/java', 'src/main/kotlin', 'src/withShards/java', 'src/selfUpdate/java', 'src/shardHost/java', 'src/play/java'):
            if (m / d).is_dir():
                for p in walk(m / d, '*.kt'):
                    if not any(o in p.parents for o in inner):
                        n += ui_literals(p.read_text(encoding='utf-8'))
        out[rel(m, root)] = n
    return out


# The web's own count, for Kiln (WEB_RATCHET: module key, sources, what isn't counted under them).
WEB_RATCHET = ('kiln/apps/kiln', 'kiln/apps/kiln/src', ('i18n',))
WEB_LOG_LINE = re.compile(LOG_LINE.pattern + r'|\bconsole\.|\bnote\(')
# A literal that is markup, not text: an attribute that never reads as words.
WEB_NOT_TEXT_BEFORE = re.compile(NOT_TEXT_BEFORE.pattern[:-2] + r'|\b(?:className|class|id|href|rel|target|type|role|accept|'
                                 r'autoComplete|inputMode|viewBox|d|fill|stroke\w*|transform|key|htmlFor|name|lang|value|'
                                 r'data-[\w-]+|aria-(?:hidden|current|controls|describedby|labelledby|live|pressed|expanded))'
                                 r'=\{?`?\s*)$')
# JSX text between two tags; never code, so a TypeScript generic (`<T>(x) => Promise<T>`) isn't counted.
JSX_TEXT = re.compile(r'(?<![=-])>([^<>{}`()=;|]*[A-Za-z][^<>{}`()=;|]*)<')


def web_english(s: str) -> bool:
    """Reads as a person's text: its first letter a capital, a lower-case letter after it, not an identifier."""
    words = TEMPLATE.sub(' ', s).strip()
    first = re.search(r'[A-Za-z]', words)
    return bool(first and first.group().isupper() and re.search(r'[a-z]', words) and not IDENTIFIER.match(words))


def web_literals_on(code: str):
    """The string literals on one line of TypeScript: '…', "…" and `…` (each `${…}` made a space)."""
    i, n = 0, len(code)
    while i < n:
        q = code[i]
        if q not in '\'"`':
            i += 1
            continue
        start, i, out = i, i + 1, []
        while i < n and code[i] != q:
            if code[i] == '\\':
                out.append(code[i:i + 2]); i += 2
            elif q == '`' and code.startswith('${', i):
                depth, i = 1, i + 2
                while i < n and depth:
                    depth += {'{': 1, '}': -1}.get(code[i], 0)
                    i += 1
                out.append(' ')
            else:
                out.append(code[i]); i += 1
        yield start, ''.join(out)
        i += 1


def web_ui_literals(text: str) -> int:
    """English texts in a TypeScript or TSX file: its string literals and JSX text, apart from logs, errors and markup."""
    n = 0
    in_comment = False
    for line in text.splitlines():
        s = line.strip()
        if in_comment:
            if '*/' in s:
                in_comment = False
            continue
        if s.startswith('/*') and '*/' not in s:
            in_comment = True
            continue
        if s.startswith(('//', '*', '/*', 'import ', 'export {', '{/*')) or WEB_LOG_LINE.search(s):
            continue
        code = line.split(' // ')[0]
        for start, content in web_literals_on(code):
            if web_english(content) and not WEB_NOT_TEXT_BEFORE.search(code[:start]):
                n += 1
        n += sum(1 for m in JSX_TEXT.finditer(code) if web_english(m.group(1)))
    return n


def web_ratchet_count(root: Path) -> dict:
    key, src, skip = WEB_RATCHET
    base = root / src
    if not base.is_dir():
        return {}
    n = 0
    for p in walk(base, '*'):
        if p.suffix in ('.ts', '.tsx') and not set(p.relative_to(base).parts[:-1]) & set(skip):
            n += web_ui_literals(p.read_text(encoding='utf-8'))
    return {key: n}


def check_ratchet(counts: dict, baseline: dict) -> list[str]:
    out = []
    for m, n in sorted(counts.items()):
        was = baseline.get(m, 0)
        if n > was:
            out.append(f'{m}: {n} English texts written straight into UI code, {was} before: new text goes through the '
                       f'catalog (pane-api README, "Adding text")')
        elif n < was:
            out.append(f'{m}: {n} English texts in UI code, down from {was}: run tools/i18n/check.py --update-ratchet '
                       f'so the count stays there')
    for m in sorted(set(baseline) - set(counts) - {'_comment'}):
        out.append(f'{m}: in ratchet.json but no longer a module: run tools/i18n/check.py --update-ratchet')
    return out


# ------------------------------------------------------------------------------------------------ main

# Next.js and Vite both need literal imports, and /setup must not pull in Kiln's other screens or frame data.
# Keep each table separately tree-shakeable, including the default panel's words.
def check_loaders(root: Path, languages: dict, update: bool) -> list[str]:
    catalogs = root / WEB_DEFAULT[0]
    files = {ns: {p.stem for p in (catalogs / ns).glob('*.json')} for ns in ('kiln', 'setup')}
    found = {'en'}.union(*files.values())
    missing = [f'{ns}/{lang}.json: missing catalog for {lang}' for ns, tags in files.items()
               for lang in sorted(found - tags)]
    if missing:
        return missing
    available = [lang for lang in languages if lang in found]
    header = '// Generated by python3 tools/i18n/check.py --update-loaders.\n'

    def table(name, folder, tags):
        lines = [f'export const {name}: Loaders = {{']
        for tag in tags:
            if tag != 'en':
                path = json.dumps(f'{folder}/{tag}.json')
                lines.append(f'  {json.dumps(tag)}: () => import({path}),')
        return '\n'.join([*lines, '};', ''])

    kiln = header + "import type { Catalog } from '@glassworks/i18n';\n\n"
    kiln += 'type Loaders = Readonly<Record<string, () => Promise<{ default: Catalog }>>>;\n'
    kiln += f'export const AVAILABLE: readonly string[] = {json.dumps(available)};\n'
    for ns in files:
        kiln += table(ns, f'./catalogs/{ns}', available)

    frames = header + 'type Loaders = Readonly<Record<string, () => Promise<{ default: unknown }>>>;\n'
    rows = []
    default = 'aqara-s1-plus'
    ids = {p.parents[2].name for p in (root / 'frames').glob('*/design/words/*.json')}
    # The shared /setup bundle needs the noun alone. Importing this frame's file there would ship
    # device-specific recovery instructions and product names in every frame's APK.
    nouns = {}
    for frame in sorted(ids):
        folder = f'frames/{frame}/design/words'
        tags = [lang for lang in languages if (root / folder / f'{lang}.json').is_file()]
        name = 'words' + str(len(rows))
        frames += table(name, f'../../../{folder}', tags)
        rows.append(f'  {json.dumps(frame)}: {name},')
        if frame == default:
            for lang in tags:
                words = json.loads((root / folder / f'{lang}.json').read_text(encoding='utf-8')).get('words', {})
                nouns[lang] = {k: words[k] for k in ('the', 'theForms') if k in words}
    frames += 'export const panelNouns: Readonly<Record<string, Record<string, unknown>>> = ' + json.dumps(
        nouns, ensure_ascii=False, indent=2) + ';\n'
    frames += 'export const FRAME_WORDS: Readonly<Record<string, Loaders>> = {\n' + '\n'.join(rows) + '\n};\n'

    problems = []
    for path, text in [(catalogs.parent / 'loaders.generated.ts', kiln),
                       (root / 'packages/frames/src/words.generated.ts', frames)]:
        if path.is_file() and path.read_text(encoding='utf-8') == text:
            continue
        if update:
            path.write_text(text, encoding='utf-8', newline='\n')
        else:
            problems.append(f'{rel(path, root)}: run python3 tools/i18n/check.py --update-loaders')
    return problems


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    ap.add_argument('--root', type=Path, default=ROOT, help='the repo (default: this one)')
    ap.add_argument('--kotlin', type=Path, action='append',
                    help="a folder to find Kotlin modules' catalogs under (default: the repo)")
    ap.add_argument('--web', action='append', metavar='CATALOGS=SOURCES',
                    help=f'a web catalog root and the code that asks for its keys (default: {"=".join(WEB_DEFAULT)} and {"=".join(WEB_SITE)}, if there)')
    ap.add_argument('--update-loaders', action='store_true', help='regenerate Kiln and frame word imports')
    ap.add_argument('--no-web', action='store_true', help='check no web catalogs')
    ap.add_argument('--languages', type=Path, default=None, help='languages.json (default: pane-api\'s)')
    ap.add_argument('--ratchet', type=Path, default=None, help='the ratchet baseline (default: tools/i18n/ratchet.json)')
    ap.add_argument('--no-ratchet', action='store_true', help='check the catalogs only')
    ap.add_argument('--update-ratchet', action='store_true', help='write the counts as they are now to the baseline')
    a = ap.parse_args(argv)
    root = a.root.resolve()
    languages = load_languages(a.languages or root / LANGUAGES.relative_to(ROOT))
    ratchet = a.ratchet or root / RATCHET.relative_to(ROOT)

    problems = []
    for k in a.kotlin or [root]:
        problems += check_catalogs(kotlin_catalogs(k.resolve()), languages, root)
    webs = [] if a.no_web else a.web if a.web is not None else ['='.join(WEB_DEFAULT), '='.join(WEB_SITE)]
    for w in webs:
        cats, _, src = w.partition('=')
        cats_p, src_p = root / cats, root / (src or cats)
        if not cats_p.is_dir():
            if a.web is not None:
                problems.append(f'{cats}: no such folder')
            continue
        problems += check_catalogs(web_catalogs(cats_p, src_p, root), languages, root, shared_keys=True)

    problems += check_frame_words(root, languages)
    if not a.no_web and a.web is None and (root / WEB_DEFAULT[0]).is_dir() and not problems:
        problems += check_loaders(root, languages, a.update_loaders)
    problems += check_pane_words(root, languages)
    shards = [Catalog(rel(folder, root), folder, set(), {})
              for folder in sorted(root.glob('shards/*/src/main/shard/words')) if folder.is_dir()]
    problems += check_catalogs(shards, languages, root, shard_words=True)

    if not a.no_ratchet:
        counts = {**ratchet_counts(root), **web_ratchet_count(root)}
        if a.update_ratchet:
            old = json.loads(ratchet.read_text(encoding='utf-8')) if ratchet.is_file() else {}
            # Once there is a baseline, a new module starts at 0 like any other.
            grew = [m for m, n in counts.items() if n > old.get(m, 0)] if old else []
            if grew:
                problems += [f'{m}: {counts[m]} English texts in UI code, more than the {old.get(m, 0)} recorded: the '
                             f'ratchet only goes down' for m in grew]
            else:
                body = {'_comment': old.get('_comment', ''), **dict(sorted(counts.items()))}
                ratchet.write_text(json.dumps(body, indent=1, ensure_ascii=False) + '\n', encoding='utf-8', newline='\n')
                print(f'wrote {rel(ratchet, root)}')
        else:
            baseline = json.loads(ratchet.read_text(encoding='utf-8')) if ratchet.is_file() else {}
            problems += check_ratchet(counts, baseline)

    for p in problems:
        print(p)
    if problems:
        print(f'\n{len(problems)} problem(s). The rules: docs/i18n.md and the pane API README, "Adding text".', file=sys.stderr)
        return 1
    print('i18n: catalogs and ratchet OK')
    return 0


if __name__ == '__main__':
    sys.exit(main())
