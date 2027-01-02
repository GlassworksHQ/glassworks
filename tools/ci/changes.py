#!/usr/bin/env python3
"""Which of pr.yml's jobs a change needs (#536). Read-only: runs git diff, writes nothing but its output.

Usage:
  tools/ci/changes.py --base <commit> [--head <commit>]   # key=true|false per job, for $GITHUB_OUTPUT
                      [--summary <file>]                  # and a Markdown table of what runs and why
                      [--pull-request]                    # a pr.yml change may run only the jobs it touches
  tools/ci/changes.py --all                               # every job (a schedule, a manual run, no base)
  tools/ci/changes.py --files <path>...                   # the same from a list of changed files (tests)
  tools/ci/changes.py --table                             # the Markdown table docs/ci.md carries

It fails closed: without a base, or when git fails, every job runs. A change to any path in EVERYTHING
runs every job, but for one case: on a pull request, a change to pr.yml inside the text of jobs runs those jobs, every
job that depends on them, and what the other files need (workflow_jobs). A job skipped here still reports success, so a
required check stays green.

Patterns: a pattern matches a path and everything under it; `*` matches within one folder,
`**` across folders, and `{a,b}` either. A pattern starting with `!` takes a path back out (the last match wins).
"""
import argparse
import functools
import json
import os
import re
import subprocess
import sys
from dataclasses import dataclass

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

# The workflows, this selector and the CI scripts beside it, and the files every Gradle module builds
# with (the root build.gradle.kts reads every frame's frame.json for the ABIs). Not tools/ci's own tests or notes:
# the scripts job, which runs on every change, runs them.
EVERYTHING = (
    '.github/workflows/pr.yml', '.github/actions', 'tools/ci/*.py', 'tools/ci/*.sh',
    'settings.gradle.kts', 'build.gradle.kts', 'gradle.properties', 'gradlew', 'gradlew.bat', 'gradle',
    'frames/*/design/frame.json',
)

# Jobs installing the root workspaces use these. The web rule already includes both.
NPM_ROOT = ('package.json', 'package-lock.json')

# Every Gradle module and what builds them.
ANDROID = ('libs', 'core', 'pane-api', 'engines', 'panes', 'testing', 'build-logic',
           'frames/*/android', 'frames/*/panes')
# Main/shipped code and build files of the Gradle modules: what can change an APK or lint result.
# Markdown, unit tests, parity corpus, and androidTests never enter a release APK.
ANDROID_CODE = ('libs', 'core', 'pane-api', 'engines', 'panes', 'build-logic',
                'frames/*/android', 'frames/*/panes',
                '!**/*.md', '!**/src/test/**', '!**/src/androidTest/**')
MODULES = '{' + ','.join(ANDROID) + '}'

# What the release APKs take in from outside the modules: the licence assets and the notices check.
APK_INPUTS = ('THIRD-PARTY-NOTICES.md', 'LICENSE', 'LICENSES', 'shards/catalog.json')

# What the S1's APKs, their size check and their update check take in besides (HOTSPOT_NAME is under tools/radio).
SIZE_INPUTS = ('frame-agent', 'frames/*/budgets.json', 'tools/size', 'tools/release/frame-abis.sh', 'tools/release/check-update-compat.sh',
               'frames/aqara-s1-plus/tools/radio', 'kiln/assets.lock.json')

# What the unit tests read from the repo beyond the modules: Test.readsRepoFiles in
# build-logic/src/main/kotlin/glassworks.android.gradle.kts, plus debloat.sh (BootRestTest).
TEST_INPUTS = APK_INPUTS + (
    'CHANGELOG.md', 'README.md', 'docs/**/*.md', 'frames/*/README.md', 'frames/**/blueprints/*.yaml',
    'tools/release/frame-abis.sh', 'tools/release/check-update-compat.sh', 'tools/voice/fetch-models.sh',
    'kiln/packages/brand/src/tokens.css', 'kiln/packages/setup-channel/test/aqara-s1-plus-transcript.json',
    'branding/glass-tile/bootanimation.zip', 'frames/aqara-s1-plus/tools/bracket/base_emulator.py',
    'frames/aqara-s1-plus/tools/debloat/debloat.sh', 'frames/generic-android/installer/src/devices.ts',
    'frames/aqara-s1-plus/tools/radio/s1kiosk_radio.sh',  # CaptivePortalTest: the portal's ports are the helper's
    '**/sh/edm/**',
    'tools/i18n/message-vectors.json',  # MessageTest: the formatter cases the web's passes too
    '.github/workflows/release.yml', '.github/workflows/test-build.yml',  # ApkAbiListsTest, TestBuildLabelTest
)

# Clarity's tests: tools/perf, and the frames' budgets and published grades they read.
PERF = ('tools/perf', 'frames/*/budgets.json', 'frames/*/clarity')

LIBS = ('libs', 'build-logic')
LIBS_CODE = ('libs', 'build-logic', '!**/*.md', '!libs/*/src/{test,androidTest}/**')

HOTSPOT_NAME = 'frames/aqara-s1-plus/tools/radio/hotspot-name'

# The device parity run's comparison and gate, JVM test sources its shards run: one list, in a data file, that
# tools/vitro-parity/affected.py reads from here too. A change to the file is a harness change (tools/vitro-parity).
with open(os.path.join(ROOT, 'tools/vitro-parity/device-wide.json'), encoding='utf-8') as _f:
    DEVICE_WIDE_READERS = tuple(json.load(_f)['readers'])

# The capture and device probe suites run in the engine-vitro-parity shard's Chromium.
# Select that shard even for a test-only change, since the scripts job skips browser tests.
CHROMIUM_E2E = tuple(f'tools/vitro-parity/test/{n}.e2e.test.mjs' for n in (
    'capture-env', 'apexsettle', 'confighold', 'devicepage', 'graphsettle', 'hassettle', 'late-texts', 'masonry', 'panel-rebuild', 'popup', 'texts')) + (
    'tools/vitro-parity/test/page-script.mjs',)  # two of them read the parity extension's scripts with it

# Vitro's unit tests and host parity harness (:engine-vitro:testDebugUnitTest, app-tests-vitro and
# vitro-parity-generated): only Vitro itself, its transitive Gradle dependencies (core, pane-api,
# esphome-api*, improv, sendspin, synced-audio), test harness inputs, and build-logic.
VITRO_TESTS = (
    'engines/engine-vitro', 'core/src/main', 'core/build.gradle.kts',
    'pane-api/src/main', 'pane-api/build.gradle.kts',
    'libs/esphome-api', 'libs/esphome-api-android', 'libs/improv', 'libs/sendspin', 'libs/synced-audio',
    'testing', 'build-logic', 'tools/vitro-parity', 'tools/perf/test/stats-cases.json',
    '!**/*.md', '!libs/*/src/{test,androidTest}/**', '!tools/vitro-parity/test',
    'tools/vitro-parity/test/rest-history-urls.json',
) + CHROMIUM_E2E

# The S1 kiosk app's unit tests (:kiosk:test): main code of every module it depends on, its own tests,
# and the non-doc repo files its tests read (bootanimation, debloat.sh, setup transcript, blueprints, licences).
KIOSK_TESTS = (
    'libs', 'core', 'pane-api', 'engines', 'panes', 'testing', 'build-logic',
    'frames/aqara-s1-plus/panes', 'frames/shelly-wall-display-xl/panes',
    '!{libs,core,pane-api,engines,panes}/**/src/{test,androidTest}/**', '!engines/conformance',
    'frames/aqara-s1-plus/android', '!**/*.md',
) + APK_INPUTS + (
    'frames/**/blueprints/*.yaml',
    'kiln/packages/setup-channel/test/aqara-s1-plus-transcript.json',
    'branding/glass-tile/bootanimation.zip',
    'frames/aqara-s1-plus/tools/debloat/debloat.sh',
    'frames/aqara-s1-plus/tools/root/glassworks_bootwriter.sh',
    'frames/aqara-s1-plus/design/render.webp',
    'kiln/assets.lock.json',
    HOTSPOT_NAME,
    '**/sh/edm/**',
)

# Every other module's unit tests (`test -x :kiosk:test -x :engine-vitro:testDebugUnitTest`).
OTHERS_TESTS = ANDROID + TEST_INPUTS + (
    HOTSPOT_NAME,
    '!engines/engine-vitro/src/{test,androidTest}/**',
)

# Vitro files that site/src/lib/vitroCompat.test.ts (run in the site job) checks against the site's card lists.
SITE_VITRO_COMPAT = (
    'engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/model/LovelaceModel.kt',
    'engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/compat/VitroSupport.kt',
    'engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/AutoEntitiesCard.kt',
    'engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json',
    'engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json',
)


@dataclass(frozen=True)
class Rule:
    """`when`: the job runs if a changed file matches. `unless_only`: it runs unless every changed file matches."""
    what: str
    when: tuple = ()
    unless_only: tuple = ()
    on_delete: bool = False  # any deleted or renamed file runs it (links to it may break)


# Keys are pr.yml's job ids with `_` for `-`, or a step group inside a job (esphome, raop, urlcast, avtransport, script_engine, perf).
# `app` is the required gate check that waits for whichever of app-tests-kiosk, app-tests-others, app-tests-vitro,
# vitro-parity-generated, app-apk and size ran.
RULES = {
    # Superset of every job under the `app` required check (hotspot-name builds into the S1 release APK, #430).
    'app': Rule('app: required gate for Android unit tests and release build', when=ANDROID + TEST_INPUTS + SIZE_INPUTS + (
        'tools/vitro-parity', 'tools/perf/test/stats-cases.json',
        'frames/aqara-s1-plus/tools/root/glassworks_bootwriter.sh', 'frames/aqara-s1-plus/design/render.webp',
        '!tools/vitro-parity/test', '!tools/vitro-parity/**/*.md',
        'tools/vitro-parity/test/rest-history-urls.json') + CHROMIUM_E2E),
    'app_others': Rule('app-tests-others: core, panes, libs and other frames\' unit tests', when=OTHERS_TESTS),
    'app_kiosk': Rule('app-tests-kiosk: S1 kiosk unit tests', when=KIOSK_TESTS),
    'app_vitro': Rule('app-tests-vitro & vitro-parity-generated: Vitro unit and host parity tests', when=VITRO_TESTS),
    'esphome': Rule('app-apk: aioesphomeapi tests', when=('libs/esphome-api', 'libs/bluetooth-proxy', 'build-logic', '!**/*.md')),
    'raop': Rule('app-apk: AirPlay receiver interop (pyatv)', when=('libs/raop', 'libs/synced-audio', 'build-logic', '!**/*.md')),
    'urlcast': Rule('app-apk: FCast receiver interop (FUTO SDK)', when=('libs/urlcast', 'build-logic', '!**/*.md')),
    'avtransport': Rule('app-apk: DLNA renderer interop (async_upnp_client)', when=('libs/avtransport', 'build-logic', '!**/*.md')),
    'script_engine': Rule('app-apk: the script engine under sanitizers', when=(
        'engines/engine-vitro-scripts/native', 'engines/engine-vitro-scripts/src/main/resources')),
    'libs_api23': Rule('libs-api23: lint at minSdk 23', when=LIBS_CODE),
    'api23': Rule('api23 and api23-generic-lint', when=ANDROID_CODE + ('tools/legacy',)),
    # shards/hello: the shard template, which libs-publish builds against the shard libraries from mavenLocal (#940).
    'libs_publish': Rule('libs-publish', when=LIBS_CODE + APK_INPUTS + (
        'tools/release/check-lib-artifact.sh', 'tools/release/lib-consumer-check.sh', 'shards',
        # The shard templates, which the job builds a shard from each of (tools/shards/build-all.sh).
        'packages/shard-cli', 'skills/glassworks-shard', 'tools/shards/build-all.sh')),
    # The intercom shard (#940): its native build (cached on its own inputs) and the shard on the shard libraries.
    'intercom': Rule("intercom: the intercom shard's native build and tests", when=(
        'shards/intercom', 'libs/shard-sdk', 'libs/shard-sdk-testing', 'libs/shard-format', 'libs/shard-check', 'libs/zip-listing', 'libs/shard-gradle-plugin', 'libs/esphome-api',
        '!**/*.md', '!libs/*/src/{test,androidTest}/**')),
    'wake_word': Rule('wake-word', when=(
        'libs/voice', 'libs/esphome-api', 'build-logic', 'tools/voice',
        '!**/*.md', '!libs/esphome-api/src/{test,androidTest}/**')),
    # The non-site npm workspaces read across the repo (frames, docs' JSON and images, tools, the panes' pane.json
    # and icons, core's setup page and font, RepoFiles.kt), so this rule is the other way round: what can't reach
    # them is site/ (which runs its own tests in the site job), Markdown (their tests and sources only name it, but for
    # the restore guides, whose addresses restore-guide.test.ts checks against the recipes),
    # tools/ci's own tests (the scripts job runs them), and the modules' Kotlin, Java, resources and tests.
    'web': Rule('web', unless_only=(
        'site', '**/*.md', 'tools/ci/test', '.github/workflows', f'{MODULES}/**/{{*.kt,*.java}}', f'{MODULES}/**/src/{{test,androidTest}}/**',
        f'{MODULES}/**/src/*/res/**', 'engines/engine-vitro/src/main/resources/**',
        '!docs/restore-*.md', '!testing/kotlin/dev/glassworks/testing/RepoFiles.kt', '!core/src/main/res/font/**')),
    'refract': Rule('refract', when=('kiln/workers',)),
    # Gather's Worker and room, the bench it embeds (which runs Kiln's transports), the rules Kiln shares progress by,
    # and the frames its catalog reads.
    'gather': Rule('gather', when=NPM_ROOT + (
        'gather', 'tools/remote-bench', 'kiln/packages', 'kiln/apps/kiln/src/report',
        'frames/*/design/{frame.json,render.webp}', '!**/*.md')),
    # test_notes; the camera e2e's off-device tests; Vitro's copy of Clarity's dashboard, which test_vitro_fixture.py guards.
    'perf': Rule('scripts: Clarity tests (ffmpeg, fast and slow sets)', when=PERF + (
        'docs/perf.md', 'tools/vitro-camera-e2e', 'engines/engine-vitro/src/test/resources/clarity')),
    # The parity harness's camera still video (its committed fixtures/videos, still_video.py, #1275): its tests decode it
    # and make it again, which needs the scripts job's ffmpeg. Its other tests always run.
    'parity_ffmpeg': Rule('scripts: ffmpeg for the parity harness\'s still video tests', when=(
        'tools/vitro-parity', 'engines/engine-vitro/src/test/parity/fixtures/images/camera.png',
        'engines/engine-vitro/src/test/parity/fixtures/videos')),
    # The kiosk's content script: room.e2e.test.mjs checks Clarity's scroll room against its CSS for HA's view (#1608).
    'perf_webrtc': Rule('perf-webrtc', when=PERF + ('engines/engine-gecko/src/main/assets/extension/content.js',)),
    # Vitro's device parity run on an emulator (tools/vitro-parity/README.md, "On the device"): Vitro, the engines and the
    # corpus under engines/, the core it draws in and the build files its APK is made with, the harness and the fake HA
    # it runs against. Its emulator shards are the heaviest job, so it skips what can't change a drawn pixel (maintainer,
    # 2026-11-29): Markdown, the modules' JVM unit tests (the device run builds androidTest and reads the parity corpus,
    # device-known.json included, and HA frontend under src/test, which still count; so does its comparison, below), the
    # engine conformance module and the harness's own tests.
    'vitro_parity': Rule('vitro-parity: GeckoView and Vitro on an emulator', when=(
        'engines', 'core/src/main', 'core/build.gradle.kts', 'build-logic', 'tools/vitro-parity', 'tools/perf/fakeha.py',
        'tools/perf/hafrontend.py', 'tools/perf/dashboards.py',
        '!**/*.md', '!engines/*/src/test/{java,kotlin}/**', '!engines/conformance', '!tools/vitro-parity/test',
        # ... but the device run's comparison and gate are JVM tests the job runs on its shards (DEVICE_WIDE_READERS).
        *DEVICE_WIDE_READERS)),
    # The Immich client against real servers (#940): the library, its contract setup, and the Photos shard that uses it.
    'immich_contract': Rule('immich-contract', when=('libs/immich', 'shards/photos', '!**/*.md')),
    'nspanel_radio': Rule('nspanel-radio', when=(
        'frames/sonoff-nspanel-pro-120/tools/radio', 'frames/sonoff-nspanel-pro-120/tools/root/glassworks_modes.sh',
        'kiln/assets.lock.json')),
    'root': Rule('root', when=NPM_ROOT + ('frame-agent', 'frames/aqara-s1-plus/tools/root', 'frames/aqara-s1-plus/tools/radio', 'frames/dahua-vth5341g/tools/root', 'frames/lululemon-mirror-1.1/tools/root', 'frames/shelly-wall-display-x1i/tools/root', 'frames/shelly-wall-display-x2i/tools/root', 'frames/shelly-wall-display-xl/tools/root', 'frames/sonoff-nspanel-pro-120/tools/root', 'frames/sonoff-nspanel-pro-120/tools/serial-bridge', 'frames/sonoff-nspanel-pro-gen2/tools/root',
                         # the suites run from Kiln's assembled boot overlay
                         'frames/*/installer/src/overlay.ts', 'frames/*/installer/src/recipe.ts', 'kiln/scripts/stage-assets.mjs',
                         'kiln/packages/bootpatch/src/frame-agent.ts', 'kiln/apps/kiln/test/frame-updates-contract.test.ts',
                         # the contract test's stamp check reads the newest frame release, so a release cut alone runs it
                         'frames/*/FRAME-CHANGELOG.md')),
    'size': Rule('size: release build, update check, budget', when=ANDROID_CODE + APK_INPUTS + SIZE_INPUTS),
    # The generic app builds from no S1 module (frames/aqara-s1-plus/android or /panes), and not from its docs/installer.
    'size_generic': Rule('size-generic', when=(
        'frames/generic-android/android', 'core', 'pane-api', 'panes', 'libs', 'engines', 'build-logic',
        '!**/*.md', '!**/src/test/**', '!**/src/androidTest/**',
    ) + APK_INPUTS + (
        'frames/generic-android/budgets.json', 'tools/size', 'tools/legacy/apk-icons.py',
        'tools/release/check-update-compat.sh', 'tools/release/check-play-bundle.sh', 'tools/release/check_shard_dex.py',
        # The official shards the Play bundle carries compiled in (#2483), and its native and size check.
        'shards/photos/src/main', 'shards/nowplaying/src/main', 'shards/intercom/src/main', 'shards/gestures/src/main', 'shards/mcp/src/main', 'shards/intercom/native', 'tools/release/check_play_natives.py',
        'tools/release/check_jni_names.py', 'tools/release/check_class_names.py', 'tools/release/r8-mapping.py')),
    'branding': Rule('branding', when=(
        'branding/boot', 'branding/glass-tile', 'branding/lululemon-mirror', 'branding/bootlogos.json',
        'branding/dahua-vth5341g', 'frames/dahua-vth5341g/design/frame.json',
        'branding/shelly-wall-display-x1i', 'frames/shelly-wall-display-x1i/design/frame.json',
        'branding/shelly-wall-display-x2i', 'frames/shelly-wall-display-x2i/design/frame.json',
        'branding/sonoff-nspanel-pro-120', 'frames/sonoff-nspanel-pro-120/design/frame.json',
        'branding/sonoff-nspanel-pro-gen2', 'frames/sonoff-nspanel-pro-gen2/design/frame.json',
        'frames/aqara-s1-plus/design/frame.json', 'frames/lululemon-mirror/design/frame.json')),
    # site/scripts/api-docs.mjs reads the libraries' build files and gradle.properties; site's tests also check
    # Vitro's compat lists (SITE_VITRO_COMPAT). It formats its text with Kiln's i18n package, and /shards shows the
    # shard catalog, each shard's icon and the app's own line for it.
    'site': Rule('site', when=NPM_ROOT + (
        'site', 'packages', 'frames', '!frames/*/{android,panes}/**/{*.kt,*.java}',
        'docs', 'tools/perf/grade.ts', 'tools/perf/page/rubric.json', '**/*.md',
        'libs/*/build.gradle.kts', 'libs/*/gradle.properties', 'kiln/packages/i18n', 'shards/catalog.json', 'marketplace/shards',
        'shards/*/src/main/shard/icon.svg', 'core/src/main/resources/dev/glassworks/i18n/shards') + SITE_VITRO_COMPAT, on_delete=True),
}


# Only rule patterns are cached. Changed paths are matched against them.
@functools.cache
def _regex(pattern):
    if not any(c in pattern for c in '*{'):
        return re.compile(re.escape(pattern) + '(/.*)?')
    out, i = '', 0
    while i < len(pattern):
        if pattern.startswith('**/', i):
            out, i = out + '(.*/)?', i + 3
        elif pattern.startswith('**', i):
            out, i = out + '.*', i + 2
        elif pattern[i] == '*':
            out, i = out + '[^/]*', i + 1
        elif pattern[i] in '{,}':
            out, i = out + {'{': '(?:', ',': '|', '}': ')'}[pattern[i]], i + 1
        else:
            out, i = out + re.escape(pattern[i]), i + 1
    return re.compile(out + '(/.*)?')


def matches(path, patterns):
    hit = False
    for p in patterns:
        negate = p.startswith('!')
        if _regex(p.lstrip('!')).fullmatch(path):
            hit = not negate
    return hit


def select(changed, deleted=()):
    """{key: (runs, why)} for the changed paths. `deleted` lists the deleted ones (renames count as both)."""
    trigger = next((f for f in changed if matches(f, EVERYTHING)), None)
    if trigger:
        return {k: (True, f'{trigger} runs everything') for k in RULES}
    out = {}
    for key, rule in RULES.items():
        if rule.when:
            hit = next((f for f in changed if matches(f, rule.when)), None)
        else:
            hit = next((f for f in changed if not matches(f, rule.unless_only)), None)
        if hit is None and rule.on_delete and deleted:
            hit = f'{deleted[0]} (deleted)'
        out[key] = (hit is not None, hit or 'nothing it reads changed')
    return out


def everything(why):
    return {k: (True, why) for k in RULES}


WORKFLOW = '.github/workflows/pr.yml'
# Unit tests that read pr.yml itself: core's ApkAbiListsTest. The tests under tools/ run in the scripts job, on every
# change.
WORKFLOW_READERS = ('app', 'app_others')


class Unreadable(Exception):
    """pr.yml, or a change to it, isn't of a kind this selector can judge: every job runs."""


def split_workflow(text):
    """(what stands above `jobs:`, {job id: its text, with the comment above it}). Only pr.yml's own plain layout."""
    head, mark, body = text.partition('\njobs:\n')
    if not mark:
        raise Unreadable('pr.yml has no plain `jobs:`')
    jobs, name, comment = {}, None, []
    for line in body.split('\n'):
        job = re.fullmatch(r'  ([a-z0-9][a-z0-9_-]*):', line)
        if job:
            name = job[1]
            if name in jobs:
                raise Unreadable(f'pr.yml has two jobs named {name}')
            jobs[name], comment = comment + [line], []
        elif line.startswith('  #') or not line.strip() and (comment or name is None):
            comment.append(line)
        elif not line.strip():
            # Kept: inside a `|` or `>` block a blank line is part of the command.
            jobs[name].append(line)
        else:
            if name is None or not line.startswith('    '):
                raise Unreadable(f'a line of pr.yml that belongs to no job: {line.strip()[:60]}')
            jobs[name] += comment + [line]
            comment = []
    if any(line.strip() for line in comment):
        raise Unreadable('pr.yml ends with a comment that belongs to no job')
    return head, {k: '\n'.join(v) for k, v in jobs.items()}


def needs_of(job, text):
    """The jobs [job] waits for. Written on one line, as every job's is."""
    lines = re.findall(r'^    needs:(.*)$', text, re.M)
    if not lines and job == 'changes':
        return set()
    one = re.fullmatch(r' (?:([a-z0-9_-]+)|\[([a-z0-9_-]+(?:, [a-z0-9_-]+)*)\])', lines[0]) if len(lines) == 1 else None
    if not one:
        raise Unreadable(f"{job}'s `needs` isn't on one line")
    return set((one[1] or one[2]).split(', '))


def workflow_jobs(before, after):
    """
    The jobs a change of pr.yml from [before] to [after] touches: those whose text changed, those that use a YAML anchor
    one of them holds, and every job that needs one of them, in turn. [Unreadable] with why for anything else: what stands
    above `jobs:` (triggers, permissions, env, concurrency), `changes`, which every job needs, and a job added, removed,
    renamed or moved.
    """
    (head, old), (new_head, new) = split_workflow(before), split_workflow(after)
    if head != new_head:
        raise Unreadable('what stands above the jobs changed')
    if list(old) != list(new):
        raise Unreadable('a job was added, removed, renamed or moved')
    touched = {job for job in new if old[job] != new[job]}
    if 'changes' in touched:
        raise Unreadable('changes decides what other jobs run')
    both = {job: old[job] + '\n' + new[job] for job in new}
    needs = {job: needs_of(job, old[job]) | needs_of(job, new[job]) for job in new}
    while True:
        # Any `&name` in a touched job may be an anchor, and any `*name` its use: too many matches only run more.
        anchors = {a for job in touched for a in re.findall(r'&([A-Za-z][\w-]*)', both[job])}
        more = {job for job in new if needs[job] & touched or anchors & set(re.findall(r'\*([A-Za-z][\w-]*)', both[job]))}
        if more <= touched:
            return touched
        touched |= more


SWITCH = re.compile(r'needs\.changes\.outputs\.([a-z0-9_]+)')
# A job that runs on every change, whatever the switches say (scripts).
ALWAYS = re.compile(r'(?m)^    if: \$\{\{ !cancelled\(\) \}\}$')


def switches_of(job, jobs):
    """The switches [job] needs to run: its own, and those of every job it needs, all the way up: a job may be gated by
    another's result alone (vitro-parity-big by vitro-parity-go). None at all, unless it always runs: [Unreadable]."""
    chain, todo = set(), [job]
    while todo:
        one = todo.pop()
        if one not in chain and one != 'changes':
            chain.add(one)
            todo += needs_of(one, jobs[one])
    keys = {key for one in chain for key in SWITCH.findall(jobs[one])}
    if not keys and not ALWAYS.search(jobs[job]):
        raise Unreadable(f'no switch starts {job}')
    return keys


def narrow_workflow(before, after, changed, deleted=()):
    """[select] for a pull request whose [changed] files hold pr.yml: its touched jobs, and what the other files need."""
    try:
        touched = workflow_jobs(before, after)
        _, jobs = split_workflow(after)
        switches = {key: job for job in sorted(touched) for key in switches_of(job, jobs)}
        if not set(switches) <= set(RULES):
            raise Unreadable('a job reads a switch this selector does not have')
    except Unreadable as e:
        return everything(f'{WORKFLOW}: {e}')
    out = select([f for f in changed if f != WORKFLOW], deleted)
    for key, job in switches.items():
        out[key] = (True, f'{WORKFLOW}: its job {job} changed, or one it depends on')
    for key in WORKFLOW_READERS:
        if not out[key][0]:
            out[key] = (True, f'{WORKFLOW} changed, which a unit test reads')
    return out


# The five lockfile entries the release signs (frames/sonoff-nspanel-pro-120/tools/radio/pins.py), matched by name so a
# duplicate or a moved URL still counts as a change.
RADIO_PINS = ('ns-radio-tool', 'ns-otbr-agent', 'ns-ot-ctl', 'ns-rcp', 'ns-router')


def radio_pins(revision):
    lock = subprocess.check_output(['git', 'show', '--end-of-options', f'{revision}:kiln/assets.lock.json'])
    return [a for a in json.loads(lock)['assets'] if a['name'] in RADIO_PINS]


def from_git(base, head, pull_request=False):
    try:
        if not base or set(base) == {'0'}:
            return everything('no base commit')
        rows = subprocess.run(['git', 'diff', '--no-renames', '--name-status', '-z', '--end-of-options', base, head],
                              check=True, capture_output=True, text=True).stdout.split('\0')
    except (subprocess.CalledProcessError, OSError) as e:
        return everything(f'git diff failed ({e})')
    pairs = list(zip(rows[0::2], rows[1::2]))
    changed = [p for _, p in pairs]
    if not changed:
        return everything('git diff found no change')
    deleted = [p for s, p in pairs if s == 'D']
    if pull_request and WORKFLOW in changed and WORKFLOW not in deleted:
        try:
            before, after = (subprocess.run(['git', 'show', '--end-of-options', f'{r}:{WORKFLOW}'], check=True, capture_output=True,
                                            text=True, encoding='utf-8').stdout for r in (base, head))
        except (subprocess.CalledProcessError, OSError, UnicodeDecodeError) as e:
            return everything(f'{WORKFLOW} could not be read ({e})')
        jobs = narrow_workflow(before, after, changed, deleted)
    else:
        jobs = select(changed, deleted)
    # Only skip a lockfile-only match when both revisions prove the radio entries identical.
    lock = 'kiln/assets.lock.json'
    if lock in changed and not select([p for p in changed if p != lock])['nspanel_radio'][0]:
        try:
            if radio_pins(base) == radio_pins(head):
                jobs['nspanel_radio'] = (False, 'radio pins unchanged')
        except (subprocess.CalledProcessError, OSError, ValueError, KeyError, TypeError, AttributeError):
            pass
    return jobs


def table():
    def cell(patterns):
        return ', '.join(f'`{p}`' for p in patterns)
    lines = ['| Job or step | Runs when a PR changes |', '|---|---|',
             f'| every job | {cell(EVERYTHING)} |']
    for rule in RULES.values():
        if rule.when:
            text = cell(rule.when) + ('; or deletes or renames any file' if rule.on_delete else '')
        else:
            text = 'anything but ' + cell(rule.unless_only)
        lines.append(f'| {rule.what} | {text} |')
    return '\n'.join(lines)


def main(argv):
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    g = ap.add_mutually_exclusive_group(required=True)
    g.add_argument('--base')
    g.add_argument('--all', action='store_true')
    g.add_argument('--files', nargs='+')
    g.add_argument('--table', action='store_true')
    ap.add_argument('--head', default='HEAD')
    ap.add_argument('--pull-request', action='store_true', help='a pr.yml change may run only the jobs it touches')
    ap.add_argument('--draft', action='store_true', help='a draft: nothing but `app`, which says so, and `scripts`, which has no rule')
    ap.add_argument('--summary', help='append a Markdown table of what runs and why')
    a = ap.parse_args(argv)
    if a.table:
        print(table())
        return 0
    result = (everything('every job on this event') if a.all else select(a.files) if a.files
              else from_git(a.base, a.head, a.pull_request))
    if a.draft:
        result = {key: (key == 'app', 'a draft: mark it ready for review') for key in result}
    for key, (runs, why) in result.items():
        print(f'{key}={"true" if runs else "false"}')
    if a.summary:
        with open(a.summary, 'a') as f:
            f.write('### Jobs for this change (tools/ci/changes.py)\n\n| Job or step | Runs | Why |\n|---|---|---|\n')
            for key, (runs, why) in result.items():
                f.write(f'| {RULES[key].what} | {"yes" if runs else "no"} | `{why}` |\n')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
