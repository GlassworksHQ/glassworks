#!/usr/bin/env python3
"""Builds the reference capture's fallback for "⸱" (U+2E31, Mushroom's joiner in "Sunny ⸱ 14.2 °C") (#2907), and
installs the panel's Hebrew and Thai fonts beside it (#3086, #3144).

HA's Roboto web font has no U+2E31. A panel's GeckoView falls back to Android's own Roboto, which has it, and picks
the face by weight. A Linux host's Chromium has no font with it and draws a missing-glyph box. This writes, into a
directory you name (outside the repo):

  fonts/U2E31-Roboto-{Regular,Medium,Bold}.ttf  Roboto 2.138 (Android's), cut down to U+2E31 alone, family "Noto"
  fonts/NotoSansHebrew-{Regular,Bold}.ttf       Android 10's Noto Sans Hebrew (1.04), as AOSP ships it
  fonts/NotoSansThai-{Regular,Bold}.ttf         Android 10's Noto Sans Thai (1.04), as AOSP ships it
  fonts.conf                                    the system's fontconfig plus those fonts (and any --font-dir)

The family is named "Noto" so HA's font stack ("Roboto, Noto, sans-serif") reaches it by name, and Chromium then
matches its weight as GeckoView does. Chromium's per-character fallback alone always takes the Regular face, which
makes every bold Mushroom chip 0.85 px narrower than a panel's. It is not the Noto font family: one glyph, nothing else,
so no other character's fallback changes. Point FONTCONFIG_FILE at the fonts.conf for a capture; lib/browser.mjs's
check (checkCaptureEnv) stops a capture without it.

A panel draws Hebrew in Android's Noto Sans Hebrew, and GeckoView's `line-height: normal` line with Hebrew in it is as
tall as that font's box. A Linux host's Chromium drew it in DejaVu Sans, a shorter line (#3086). Capture environment 5
(lib/panel-fonts.mjs) gives HA's Roboto the Hebrew code points from `local("Noto Sans Hebrew")`, which this installs.

Without Noto Sans Thai the host draws boxes for Thai names (#3144). Revision 5 selects each weight as for Hebrew.
The builder downloads Roboto (Apache-2.0) from its release and the two Noto families (OFL-1.1) from AOSP's
external/noto-fonts at a pinned Android 10 tag. It checks each download by sha256.

  python3 tools/vitro-parity/u2e31_fallback.py OUT_DIR [--font-dir DIR ...]

Needs fontTools 4.69.1 exactly (pip install fonttools==4.69.1), so every host builds the same bytes.
Touches: OUT_DIR (creates it; replaces only the files above and its fc-cache), and the network for the download.
"""
import argparse
import base64
import binascii
import hashlib
import http.client
import io
import os
import sys
import tempfile
import time
import zipfile
from contextlib import closing
from pathlib import Path
from urllib.parse import urljoin, urlsplit

ROBOTO_URL = 'https://github.com/googlefonts/roboto-2/releases/download/v2.138/roboto-android.zip'
ROBOTO_SHA256 = 'c825453253f590cfe62557733e7173f9a421fff103b00f57d33c4ad28ae53baf'
# Android 10's Noto faces (the S1 Plus's Android and the device run's API 29 emulator), byte for byte. Gitiles
# serves a file at a tag as base64 (`?format=TEXT`); the sha256 is the decoded font's.
NOTO_URL = ('https://android.googlesource.com/platform/external/noto-fonts/+/refs/tags/android-10.0.0_r47/other/'
            'NotoSans{script}-{style}.ttf?format=TEXT')
NOTO_SHA256 = {
    'Hebrew': {
        'Regular': 'ef877e0e136f7942900b7ec8c866c180562d45def425b8bfe2dc0a992e3c2fd7',
        'Bold': '138a49ada08b30f301660e1da4d0004825297fc083aea344e613b90c172d5d59',
    },
    'Thai': {
        'Regular': '0dc4e81ac4fe236db1a1d8a9cdb28971b9c136de08f2e6328e365e11c76410de',
        'Bold': 'cb0c042aa09133898650ac487ce4866956b105bf1474ee82648832c500ff3c35',
    },
}
FONTTOOLS = '4.69.1'
CODEPOINT = 0x2E31
FAMILY = 'Noto'
FACES = (('Regular', 400), ('Medium', 500), ('Bold', 700))
MAX_REDIRECTS = 5
REDIRECTS = (301, 302, 303, 307, 308)


class DownloadError(Exception):
    pass


class ServerError(DownloadError):
    """A 5xx response may succeed on another connection."""


def _get(url, connect, timeout):
    """Return the body or a redirect target. Close the connection before any retry."""
    parts = urlsplit(url)
    if parts.scheme != 'https' or not parts.hostname:
        raise DownloadError(f'{url}: only https downloads are allowed')
    with closing(connect(parts.hostname, parts.port or 443, timeout=timeout)) as connection:
        connection.request('GET', parts.path + (f'?{parts.query}' if parts.query else ''),
                           headers={'User-Agent': 'glassworks-u2e31-fallback'})
        response = connection.getresponse()
        if response.status == 200:
            return response.read(), None
        if 500 <= response.status < 600:
            raise ServerError(f'{url}: HTTP {response.status}')
        if response.status not in REDIRECTS:
            raise DownloadError(f'{url}: HTTP {response.status}')
        location = response.getheader('Location')
        if not location:
            raise DownloadError(f'{url}: HTTP {response.status} without a Location')
        return None, urljoin(url, location)


def fetch(url, connect=http.client.HTTPSConnection, timeout=120):
    """Follow HTTPS redirects. All hops share one retry budget for transient failures."""
    delays = iter((2, 4, 8))
    redirects = 0
    while redirects <= MAX_REDIRECTS:
        try:
            body, location = _get(url, connect, timeout)
        except (ServerError, TimeoutError, ConnectionError, http.client.IncompleteRead) as error:
            delay = next(delays, None)
            if delay is None:
                raise DownloadError(str(error)) from error
            time.sleep(delay)
            continue
        if location is None:
            return body
        url = location
        redirects += 1
    raise DownloadError(f'more than {MAX_REDIRECTS} redirects')


def roboto_zip(out_dir):
    """The release zip, from OUT_DIR if a verified copy is there, else downloaded; its sha256 must match."""
    cached = os.path.join(out_dir, 'roboto-android-2.138.zip')
    if os.path.exists(cached):
        with open(cached, 'rb') as f:
            data = f.read()
        if hashlib.sha256(data).hexdigest() == ROBOTO_SHA256:
            return data
    try:
        data = fetch(ROBOTO_URL)
    except (DownloadError, OSError) as e:
        sys.exit(f'downloading Roboto: {e}')
    digest = hashlib.sha256(data).hexdigest()
    if digest != ROBOTO_SHA256:
        sys.exit(f'{ROBOTO_URL}: sha256 {digest}, expected {ROBOTO_SHA256}')
    with open(cached, 'wb') as f:
        f.write(data)
    return data


def install_noto(script, style, out_dir, get=fetch):
    """Install the pinned Android font unless the cached file matches. Gitiles serves base64.
    Verify the decoded bytes before replacing a file."""
    expected = NOTO_SHA256[script][style]
    path = os.path.join(out_dir, 'fonts', f'NotoSans{script}-{style}.ttf')
    if os.path.exists(path):
        with open(path, 'rb') as f:
            data = f.read()
        if hashlib.sha256(data).hexdigest() == expected:
            return
    url = NOTO_URL.format(script=script, style=style)
    try:
        data = base64.b64decode(get(url), validate=True)
    except (DownloadError, OSError, binascii.Error) as e:
        sys.exit(f'downloading Noto Sans {script} {style}: {e}')
    digest = hashlib.sha256(data).hexdigest()
    if digest != expected:
        sys.exit(f'{url}: sha256 {digest}, expected {expected}')
    # Builders can share a cache. Each publishes its own complete file on the destination filesystem.
    pending = tempfile.NamedTemporaryFile(dir=os.path.dirname(path), prefix=os.path.basename(path) + '.',
                                          suffix='.part', delete=False)
    try:
        with pending:
            pending.write(data)
            pending.flush()
            os.fsync(pending.fileno())
        os.replace(pending.name, path)
    finally:
        Path(pending.name).unlink(missing_ok=True)


def face(ttf, style, weight):
    """Roboto's [style] face cut down to U+2E31, renamed to the "Noto" family at [weight]."""
    from fontTools import subset
    from fontTools.ttLib import TTFont
    font = TTFont(io.BytesIO(ttf), recalcTimestamp=False)
    options = subset.Options()
    options.name_IDs = ['*']
    options.notdef_outline = True
    options.layout_features = []
    subsetter = subset.Subsetter(options)
    subsetter.populate(unicodes=[CODEPOINT])
    subsetter.subset(font)
    postscript = f'{FAMILY}-U2E31-Roboto-{style}'
    names = {1: FAMILY, 16: FAMILY, 2: style, 17: style, 4: f'{FAMILY} {style}', 6: postscript,
             3: f'{postscript};Roboto 2.138 cut down to U+2E31 for the Vitro reference capture (#2907)'}
    for record in font['name'].names:
        if record.nameID in names:
            record.string = names[record.nameID]
    font['OS/2'].usWeightClass = weight
    out = io.BytesIO()
    font.save(out)
    check = TTFont(io.BytesIO(out.getvalue()))
    cmap = set(check.getBestCmap())
    if cmap != {CODEPOINT}:
        sys.exit(f'Roboto-{style}: the cut-down face maps {sorted(hex(c) for c in cmap)}, not U+2E31 alone')
    return out.getvalue()


def fonts_conf(out_dir, font_dirs):
    dirs = ''.join(f'  <dir>{os.path.abspath(d)}</dir>\n' for d in font_dirs)
    return ('<?xml version="1.0"?>\n<!DOCTYPE fontconfig SYSTEM "fonts.dtd">\n<fontconfig>\n'
            '  <!-- The Vitro reference capture\'s fonts: the system\'s, any given, the U+2E31\n'
            '       fallback (#2907), Noto Sans Hebrew (#3086) and Noto Sans Thai (#3144). -->\n'
            '  <include ignore_missing="yes">/etc/fonts/fonts.conf</include>\n'
            f'{dirs}  <dir>{os.path.join(out_dir, "fonts")}</dir>\n'
            f'  <cachedir>{os.path.join(out_dir, "fc-cache")}</cachedir>\n</fontconfig>\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    parser.add_argument('out_dir')
    parser.add_argument('--font-dir', action='append', default=[], help='another font directory the capture uses')
    args = parser.parse_args()
    import fontTools
    if fontTools.version != FONTTOOLS:
        sys.exit(f'fontTools {fontTools.version}: this needs {FONTTOOLS} exactly (pip install fonttools=={FONTTOOLS})')
    out_dir = os.path.abspath(args.out_dir)
    os.makedirs(os.path.join(out_dir, 'fonts'), exist_ok=True)
    with zipfile.ZipFile(io.BytesIO(roboto_zip(out_dir))) as archive:
        for style, weight in FACES:
            data = face(archive.read(f'Roboto-{style}.ttf'), style, weight)
            with open(os.path.join(out_dir, 'fonts', f'U2E31-Roboto-{style}.ttf'), 'wb') as f:
                f.write(data)
    for script, styles in NOTO_SHA256.items():
        for style in styles:
            install_noto(script, style, out_dir)
    with open(os.path.join(out_dir, 'fonts.conf'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(fonts_conf(out_dir, args.font_dir))
    print(f'FONTCONFIG_FILE={os.path.join(out_dir, "fonts.conf")}')


if __name__ == '__main__':
    main()
