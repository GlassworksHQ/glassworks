"""tools/ci/changes.py: which of pr.yml's jobs a change runs, and that pr.yml and docs/ci.md follow its table."""
import contextlib
import importlib.util
import io
import json
import os
import re
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('changes', ROOT / 'tools/ci/changes.py')
changes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(changes)


def running(*files, deleted=()):
    return {k for k, (runs, _) in changes.select(list(files), list(deleted)).items() if runs}


class PrTypes(unittest.TestCase):
    def test_shard_hosts_and_hello_run_their_ci_checks(self):
        self.assertIn('app_others', running('core/src/withShards/java/dev/glassworks/shards/ShardOverlays.kt'))
        self.assertIn('libs_publish', running('shards/hello/src/main/kotlin/dev/glassworks/shard/hello/HelloShard.kt'))
        for library in ('shard-sdk', 'voice'):
            jobs = running(f'libs/{library}/src/main/kotlin/Example.kt')
            self.assertTrue({'app_others', 'libs_publish'} <= jobs)

    def test_the_intercom_shard_runs_its_native_build_only_when_it_or_the_shard_libraries_change(self):
        self.assertIn('intercom', running('shards/intercom/native/jni/intercom.c'))
        self.assertIn('intercom', running('shards/intercom/src/main/kotlin/dev/glassworks/shard/intercom/Calls.kt'))
        self.assertIn('intercom', running('libs/shard-sdk/src/main/kotlin/dev/glassworks/shard/ShardContext.kt'))
        self.assertNotIn('intercom', running('shards/intercom/README.md'))
        self.assertNotIn('intercom', running('shards/hello/src/main/kotlin/dev/glassworks/shard/hello/HelloShard.kt'))
        self.assertNotIn('intercom', running('core/src/withShards/java/dev/glassworks/shards/ShardPane.kt'))

    def test_the_immich_contract_runs_only_when_the_client_or_the_photos_shard_changes(self):
        self.assertIn('immich_contract', running('libs/immich/src/main/kotlin/dev/glassworks/immich/ImmichClient.kt'))
        self.assertIn('immich_contract', running('libs/immich/contract/setup.py'))
        self.assertIn('immich_contract', running('shards/photos/src/main/kotlin/dev/glassworks/shard/photos/PhotosShard.kt'))
        self.assertNotIn('immich_contract', running('libs/immich/README.md'))
        self.assertNotIn('immich_contract', running('shards/intercom/src/main/kotlin/dev/glassworks/shard/intercom/Calls.kt'))
        self.assertNotIn('immich_contract', running('libs/shard-sdk/src/main/kotlin/dev/glassworks/shard/ShardContext.kt'))

    def test_docs_markdown_runs_the_unit_tests_that_read_docs_and_the_site_only(self):
        # Docs/changelog PRs run only app-tests-others (+ app gate) and site: never Vitro's 6 runners or kiosk.
        self.assertEqual(running('docs/esphome.md'), {'app', 'app_others', 'site'})
        # Kiln's restore-guide.test.ts holds these to the recipes' addresses
        for guide in ('docs/restore-rockusb.md', 'docs/restore-mirror-1.1.md'):
            self.assertIn('web', running(guide))
        self.assertEqual(running('CHANGELOG.md'), {'app', 'app_others', 'site'})

    def test_a_docs_image_runs_the_site_and_web_which_stages_one(self):
        self.assertEqual(running('docs/img/fel-button.jpg'), {'site', 'web'})

    def test_site_changes_run_site_only_not_web(self):
        # site runs its own unit tests (`npm test -w site`), so site-only PRs skip Kiln's web job.
        self.assertEqual(running('site/src/lib/obtainium.ts'), {'site'})
        # Obtainium-style PR: site + generic-android README/CHANGELOG must skip Vitro, kiosk, web, and size-generic.
        self.assertEqual(
            running('site/src/lib/obtainium.ts', 'frames/generic-android/README.md', 'frames/generic-android/CHANGELOG.md'),
            {'app', 'app_others', 'site'},
        )

    def test_the_vitro_files_the_site_checks_its_lists_against_run_site(self):
        # site/src/lib/vitroCompat.test.ts (in the site job's `npm test -w site`) reads these five.
        self.assertIn('site', running('engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/compat/VitroSupport.kt'))
        self.assertIn('site', running('engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/model/LovelaceModel.kt'))
        # auto-entities' filter keys (AutoEntitiesFilter.RULE_KEYS) are in the published manifest too.
        self.assertIn('site', running('engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/AutoEntitiesCard.kt'))
        # The strict compat rule: its declaration and the cases the site's test shares with the engine's.
        self.assertIn('site', running('engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json'))
        self.assertIn('site', running('engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json'))
        self.assertNotIn('web', running('engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/compat/VitroSupport.kt'))

    def test_the_shard_catalog_and_the_app_text_the_shards_page_shows_run_site(self):
        self.assertIn('site', running('shards/catalog.json'))
        self.assertIn('site', running('shards/photos/src/main/shard/icon.svg'))
        self.assertIn('site', running('core/src/main/resources/dev/glassworks/i18n/shards/de.json'))
        self.assertIn('site', running('kiln/packages/i18n/src/message.ts'))
        self.assertNotIn('site', running('core/src/main/resources/dev/glassworks/i18n/settings/de.json'))

    def test_kiln_runs_web_only(self):
        self.assertEqual(running('kiln/apps/kiln/src/wizard/Flow.tsx'), {'web'})

    def test_the_root_side_runs_root_web_which_stages_its_scripts_and_the_site_which_reads_frames(self):
        self.assertEqual(running('frames/aqara-s1-plus/tools/root/s1kiosk_root.sh'), {'root', 'web', 'site'})
        self.assertEqual(running('frames/shelly-wall-display-xl/tools/root/glassworks_agent.sh'), {'root', 'web', 'site'})
        self.assertEqual(running('frames/sonoff-nspanel-pro-120/tools/root/glassworks_agent.sh'), {'root', 'web', 'site'})
        self.assertEqual(running('frame-agent/glassworks_agent_lib.sh'), {'app', 'root', 'size', 'web'})

    def test_every_frames_root_shell_suite_runs_in_the_root_job(self):
        # Mirror 1.1's suite existed for weeks without CI running it: neither the root job nor its path rule knew it.
        suites = sorted(ROOT.glob('frames/*/tools/root/test/run.sh'))
        self.assertGreaterEqual(len(suites), 3)
        # Active `run:` lines only: a commented-out step doesn't run.
        runs = set(re.findall(r'^\s*(?:- )?run: (\S+)\s*$', PrYmlFollowsTheTable.jobs['root'], flags=re.M))
        for suite in suites:
            rel = suite.relative_to(ROOT).as_posix()
            self.assertIn(rel, runs, f'{rel} is not a step of pr.yml\'s root job')
            self.assertIn('root', running(rel.replace('test/run.sh', 'glassworks_agent.sh')), f'{rel}: its tools/root does not select the root job')

    def test_every_full_frame_has_a_root_shell_suite_in_the_root_job(self):
        # The S1's root side came before the frame agent, so its suite sits under tools/radio.
        suite = {'aqara-s1-plus': 'tools/radio/test/run.sh'}
        runs = set(re.findall(r'^\s*(?:- )?run: (\S+)\s*$', PrYmlFollowsTheTable.jobs['root'], flags=re.M))
        for design in sorted(ROOT.glob('frames/*/design/frame.json')):
            if json.loads(design.read_text()).get('kind') != 'full':
                continue
            frame = design.parent.parent.name
            rel = f'frames/{frame}/' + suite.get(frame, 'tools/root/test/run.sh')
            self.assertTrue((ROOT / rel).is_file(), f'{frame} is a full frame without {rel}')
            self.assertIn(rel, runs, f'{rel} is not a step of pr.yml\'s root job')

    def test_a_frame_release_cut_runs_the_root_job_and_its_stamp_check(self):
        self.assertIn('root', running('frames/lululemon-mirror-1.1/FRAME-CHANGELOG.md'))

    def test_the_radio_also_runs_the_s1_size_check_which_bundles_it(self):
        self.assertEqual(running('frames/aqara-s1-plus/tools/radio/firmware/x.gbl'), {'app', 'root', 'size', 'web', 'site'})

    def test_the_radio_helper_also_runs_the_unit_tests_that_pin_its_ports(self):
        # CaptivePortalTest (#197): the app's portal ports are the helper's PORTAL_DNS and PORTAL_HTTP.
        self.assertEqual(running('frames/aqara-s1-plus/tools/radio/s1kiosk_radio.sh'),
                         {'app', 'app_others', 'root', 'size', 'web', 'site'})

    def test_a_frame_module_runs_the_android_jobs(self):
        self.assertTrue({'app', 'app_kiosk', 'app_others', 'api23', 'size'} <=
                        running('frames/aqara-s1-plus/android/src/main/java/a/B.kt'))
        self.assertNotIn('app_vitro', running('frames/aqara-s1-plus/android/src/main/java/a/B.kt'))

    def test_frame_sources_alone_do_not_build_or_deploy_the_site(self):
        for path in ('frames/aqara-s1-plus/android/src/main/java/a/B.kt',
                     'frames/generic-android/android/src/test/java/a/B.java',
                     'frames/aqara-s1-plus/panes/wall-base/src/main/java/a/B.kt'):
            self.assertNotIn('site', running(path))
            self.assertIn('site', running(path, 'frames/aqara-s1-plus/design/render.webp'))
            self.assertIn('site', running(path, deleted=[path]))

    def test_core_kotlin_runs_the_android_jobs_but_not_the_libraries_or_web(self):
        # And Vitro's tests and device parity, which draw in the core.
        self.assertEqual(running('core/src/main/java/dev/glassworks/setup/SetupOverlay.kt'),
                         {'app', 'app_others', 'app_kiosk', 'app_vitro', 'api23', 'size', 'size_generic', 'vitro_parity'})

    def test_unit_test_edits_skip_apk_builds_size_and_lint(self):
        self.assertEqual(running('engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/TileCardTest.kt'),
                         {'app', 'app_vitro'})
        self.assertEqual(running('core/src/test/java/dev/glassworks/KioskForegroundTest.kt'),
                         {'app', 'app_others'})

    def test_vitro_the_engines_the_corpus_and_the_harness_run_device_parity(self):
        for f in ('engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/ui/VitroView.kt',
                  'engines/engine-gecko/src/main/java/dev/glassworks/engine/gecko/GeckoEngine.kt',
                  'engines/engine-vitro/src/test/parity/corpus/tile-light.json', 'tools/vitro-parity/device.mjs',
                  'tools/perf/fakeha.py', 'core/build.gradle.kts', 'engines/engine-vitro/build.gradle.kts',
                  'build-logic/src/main/kotlin/glassworks.android.gradle.kts'):
            self.assertIn('vitro_parity', running(f), f)
        for f in ('libs/voice/src/main/java/dev/glassworks/voice/WakeWords.kt', 'kiln/apps/kiln/src/wizard/Flow.tsx', 'docs/esphome.md'):
            self.assertNotIn('vitro_parity', running(f), f)

    def test_device_parity_skips_what_cant_change_a_drawn_pixel(self):
        for f in ('engines/engine-vitro/README.md', 'tools/vitro-parity/README.md',
                  'engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/HaDashboardClientTest.kt',
                  'engines/engine-gecko/src/test/java/dev/glassworks/engine/gecko/GeckoEngineTest.kt',
                  'engines/conformance/src/androidTest/java/dev/glassworks/engine/ContractTest.kt',
                  'tools/vitro-parity/test/test_report_issues.py'):
            self.assertNotIn('vitro_parity', running(f), f)
        # What the device run builds or reads under src/test still runs it.
        for f in ('engines/engine-vitro/src/test/parity/open.json', 'engines/engine-vitro/src/test/ha-frontend/x.js',
                  'engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/DeviceParityTest.kt'):
            self.assertIn('vitro_parity', running(f), f)
        # The device comparison's own objects: the spill masks DeviceParityReportTest scores with (PR #799's review,
        # finding 6), its gates and its crops.
        for name in ('DeviceParityReportTest', 'DeviceTextRuns', 'NeighbourSpill', 'CardOverflow', 'ParityGates', 'ParityDiff'):
            f = f'engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/{name}.kt'
            self.assertIn('vitro_parity', running(f), f)
        # A test with a drawing change beside it still runs it.
        self.assertIn('vitro_parity', running('engines/engine-vitro/src/test/java/a/BTest.kt',
                                               'engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/TileCard.kt'))

    def test_a_library_runs_its_own_checks(self):
        # libs/voice runs wake_word but skips Vitro's 6 runners and unrelated library interop tests.
        self.assertEqual(running('libs/voice/src/main/java/dev/glassworks/voice/WakeWords.kt'),
                         {'app', 'app_others', 'app_kiosk', 'libs_api23', 'api23', 'libs_publish', 'wake_word', 'size', 'size_generic'})
        self.assertIn('esphome', running('libs/esphome-api/src/main/kotlin/dev/glassworks/esphome/ApiServer.kt'))
        self.assertNotIn('urlcast', running('libs/esphome-api/src/main/kotlin/dev/glassworks/esphome/ApiServer.kt'))
        self.assertIn('urlcast', running('libs/urlcast/src/main/java/dev/glassworks/urlcast/Receiver.kt'))
        self.assertNotIn('wake_word', running('libs/urlcast/src/main/java/dev/glassworks/urlcast/Receiver.kt'))

    def test_an_s1_only_module_skips_the_generic_size_check(self):
        self.assertNotIn('size_generic', running('frames/aqara-s1-plus/panes/wall-base/src/main/java/a/B.kt'))

    def test_the_capture_browser_check_runs_where_ci_runs_it(self):
        # app-tests' engine-vitro-parity shard runs it (#1869).
        self.assertIn('capture-env.e2e.test.mjs', (ROOT / '.github/workflows/pr.yml').read_text())
        self.assertTrue({'app', 'app_vitro'} <= running('tools/vitro-parity/test/capture-env.e2e.test.mjs'))
        self.assertNotIn('app_vitro', running('tools/vitro-parity/test/test_report_issues.py'))

    def test_a_text_reader_test_change_runs_the_chromium_step(self):
        suite = 'tools/vitro-parity/test/texts.e2e.test.mjs'
        pr = (ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8')
        self.assertRegex(pr, rf"GW_VITRO_TEXTS_E2E: '1'\n\s+run: node --test {re.escape(suite)}\n")
        self.assertTrue({'app', 'app_vitro'} <= running(suite))

    def test_the_devicepage_e2e_suites_run_where_ci_runs_them(self):
        # Every suite GW_VITRO_DEVICEPAGE_E2E gates runs in app-tests' engine-vitro-parity shard, which has Chromium
        # (#1874), and a change to one runs that shard: a new suite fails here until it's wired in.
        suites = sorted(p.name for p in (ROOT / 'tools/vitro-parity/test').glob('*.e2e.test.mjs')
                        if 'GW_VITRO_DEVICEPAGE_E2E' in p.read_text(encoding='utf-8'))
        self.assertIn('confighold.e2e.test.mjs', suites)
        pr = (ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8')
        step = re.search(r"GW_VITRO_DEVICEPAGE_E2E: '1'\n\s+run: node --test (.+)\n", pr)
        self.assertIsNotNone(step, "pr.yml has no step that runs the devicepage e2e suites with GW_VITRO_DEVICEPAGE_E2E: '1'")
        self.assertEqual(sorted(Path(f).name for f in step.group(1).split()), suites)
        for name in suites:
            self.assertTrue({'app', 'app_vitro'} <= running(f'tools/vitro-parity/test/{name}'), name)

    def test_clarity_runs_its_tests(self):
        self.assertEqual(running('tools/perf/perfrun.py'), {'perf', 'perf_webrtc', 'web'})

    def test_vitros_clarity_fixture_runs_the_test_that_guards_it(self):
        # tools/perf/test/test_vitro_fixture.py checks the engine's copy of Clarity's dashboard against Clarity's own.
        self.assertIn('engines/engine-vitro/src/test/resources/clarity', (ROOT / 'tools/perf/test/test_vitro_fixture.py').read_text())
        self.assertIn('perf', running('engines/engine-vitro/src/test/resources/clarity/clarity-lovelace.json'))

    def test_the_kiosks_content_script_runs_the_scroll_room_check(self):
        self.assertIn('perf_webrtc', running('engines/engine-gecko/src/main/assets/extension/content.js'))

    def test_workflows_and_shared_build_files_run_everything(self):
        for f in ('.github/workflows/pr.yml', 'settings.gradle.kts', 'build.gradle.kts', 'gradle/wrapper/gradle-wrapper.properties',
                  'tools/ci/changes.py', 'frames/lululemon-mirror/design/frame.json'):
            self.assertEqual(running(f), set(changes.RULES), f)

    def test_root_npm_inputs_run_the_jobs_that_install_them(self):
        consumers = {'web', 'site', 'gather', 'root'}
        android = 'core/src/main/java/dev/glassworks/MainActivity.kt'
        for path in ('package.json', 'package-lock.json'):
            self.assertEqual(running(path), consumers)
            self.assertEqual(running(path, android), consumers | running(android))

    def test_non_pr_workflows_are_scoped(self):
        for f in ('.github/workflows/core-emulators.yml', '.github/workflows/web-deploy.yml',
                  '.github/workflows/discord-releases.yml'):
            self.assertEqual(running(f), set(), f)
        for f in ('.github/workflows/release.yml', '.github/workflows/test-build.yml'):
            jobs = running(f)
            self.assertTrue({'app', 'app_others'} <= jobs, (f, jobs))
            self.assertNotIn('vitro_parity', jobs, f)
            self.assertNotEqual(jobs, set(changes.RULES), f)

    def test_the_device_wide_readers_are_one_data_file(self):
        # The device comparison's readers live in tools/vitro-parity/device-wide.json, which affected.py reads through
        # this selector: an edit to the file runs Vitro's tests and the device run, as an edit to affected.py does,
        # not every job.
        data = json.loads((ROOT / 'tools/vitro-parity/device-wide.json').read_text(encoding='utf-8'))
        self.assertEqual(tuple(data['readers']), changes.DEVICE_WIDE_READERS)
        for f in changes.DEVICE_WIDE_READERS:
            self.assertTrue((ROOT / f).is_file(), f)
            self.assertIn('vitro_parity', running(f), f)
        jobs = running('tools/vitro-parity/device-wide.json')
        self.assertTrue({'app', 'app_vitro', 'vitro_parity'} <= jobs, jobs)
        self.assertNotEqual(jobs, set(changes.RULES))
        self.assertEqual(jobs, running('tools/vitro-parity/affected.py'))
        for f in ('root', 'refract', 'branding', 'immich_contract', 'perf_webrtc', 'app_kiosk', 'site'):
            self.assertNotIn(f, jobs)

    def test_tools_ci_tests_run_only_the_scripts_job(self):
        # The scripts job runs on every change (pr.yml: `if: ${{ !cancelled() }}`) and runs tools/ci/test: a change to
        # those tests alone needs no other job.
        self.assertRegex((ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8'),
                         r"(?m)^  scripts:\n    needs: changes\n    if: \$\{\{ !cancelled\(\) \}\}\n")
        self.assertEqual(running('tools/ci/test/test_changes.py'), set())
        self.assertEqual(running('tools/ci/test/test_rerun_flakes.py', 'tools/ci/test/fixtures/x.json'), set())

    def test_the_selector_its_scripts_and_the_workflows_still_run_everything(self):
        for f in ('tools/ci/changes.py', 'tools/ci/rerun_flakes.py', 'tools/ci/gradle-without-central.sh',
                  '.github/workflows/pr.yml', '.github/actions/setup/action.yml'):
            self.assertEqual(running(f), set(changes.RULES), f)

    def test_a_module_build_file_is_not_the_root_one(self):
        self.assertNotEqual(running('core/build.gradle.kts'), set(changes.RULES))

    def test_the_s1_hotspot_name_overlay_runs_app_and_its_release_build(self):
        self.assertTrue({'app', 'size'} <= running('frames/aqara-s1-plus/tools/radio/hotspot-name/build.sh'))

    def test_a_packaged_licence_runs_the_publishing_dry_run(self):
        self.assertIn('libs_publish', running('LICENSES/BSD-3-Clause.txt'))

    def test_a_librarys_build_file_runs_the_site_which_lists_its_api_reference(self):
        self.assertIn('site', running('libs/voice/build.gradle.kts'))
        self.assertIn('site', running('libs/voice/gradle.properties'))
        self.assertNotIn('site', running('libs/voice/src/main/java/dev/glassworks/voice/WakeWords.kt'))

    def test_a_deleted_file_runs_the_site_whose_docs_may_link_to_it(self):
        self.assertIn('site', running('tools/mictest/x.py', deleted=['tools/mictest/x.py']))
        self.assertNotIn('site', running('tools/mictest/x.py'))


class WhatTheWorkspacesRead(unittest.TestCase):
    def test_web_runs_for_files_the_workspaces_read_from_the_modules(self):
        for f in ('testing/kotlin/dev/glassworks/testing/RepoFiles.kt', 'core/src/main/res/font/inter.ttf',
                  'core/src/main/assets/setup/setup.js', 'panes/camera/src/main/java/dev/glassworks/camera/pane.json',
                  'panes/camera/blueprints/x.yaml', 'tools/mirror/probe-app/src/main/java/dev/glassworks/mirror/probe/Probe.java'):
            self.assertIn('web', running(f), f)

    def test_web_skips_module_code_resources_tests_and_markdown(self):
        for f in ('core/src/main/java/a/B.kt', 'frames/aqara-s1-plus/android/src/main/res/values/strings.xml',
                  'panes/camera/src/test/resources/golden.txt', 'core/src/androidTest/java/a/C.kt', 'README.md'):
            self.assertNotIn('web', running(f), f)


class TheUnitTestsRepoInputs(unittest.TestCase):
    def test_self_contained_panes_do_not_read_repo_files(self):
        gradle = (ROOT / 'build-logic/src/main/kotlin/glassworks.android.gradle.kts').read_text()
        block = re.search(r'val selfContainedPanes = setOf\((.*?)\)', gradle, re.S).group(1)
        panes = re.findall(r'":pane-([^"]+)"', block)
        self.assertTrue(panes)
        for pane in panes:
            tests = ROOT / 'panes' / pane / 'src/test'
            self.assertTrue(tests.is_dir(), pane)
            for source in tests.rglob('*'):
                if source.suffix in ('.kt', '.java'):
                    self.assertNotRegex(source.read_text(encoding='utf-8'), r'\b(RepoFiles|FrameAgentContract)\b',
                                        f'{source} needs repo inputs. Remove :pane-{pane} from selfContainedPanes.')

    def test_each_file_tests_read_outside_the_modules_runs_app(self):
        gradle = (ROOT / 'build-logic/src/main/kotlin/glassworks.android.gradle.kts').read_text()
        files = re.search(r'val files = listOf\((.*?)\n    \)', gradle, re.S).group(1)
        for f in re.findall(r'"([^"]+)"', files):
            self.assertIn('app', running(f), f)


class Patterns(unittest.TestCase):
    def test_a_plain_path_matches_itself_and_below_not_a_longer_name(self):
        self.assertTrue(changes.matches('libs/voice/x', ['libs']))
        self.assertTrue(changes.matches('LICENSE', ['LICENSE']))
        self.assertFalse(changes.matches('LICENSES/x.txt', ['LICENSE']))

    def test_star_stays_in_one_folder_and_double_star_crosses(self):
        self.assertTrue(changes.matches('frames/a/android/x', ['frames/*/android']))
        self.assertFalse(changes.matches('frames/a/b/android/x', ['frames/*/android']))
        self.assertFalse(changes.matches('frames/a/androidx', ['frames/*/android']))
        self.assertTrue(changes.matches('docs/a/b.md', ['docs/**/*.md']))
        self.assertTrue(changes.matches('docs/b.md', ['docs/**/*.md']))

    def test_the_last_match_wins(self):
        self.assertFalse(changes.matches('core/a.kt', ['**/*.kt', '!core/**']))
        self.assertTrue(changes.matches('core/a.kt', ['!core/**', '**/*.kt']))


class StepScripts(unittest.TestCase):
    def test_a_step_reads_only_the_report_it_names_itself_and_checks_that_nothing_skipped(self):
        steps = re.split(r'\n {6}- ', (ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8'))
        named = [s for s in steps if re.search(r'^ +report=\S+TEST-', s, re.M)]
        self.assertTrue(any('ControlPointInteropTest' in s for s in named))
        for step in steps:
            if '"$report"' in step:
                self.assertRegex(step, r'(?m)^ +(for )?report[= ]', step.splitlines()[0])
        for step in named:
            self.assertIn('skipped="0"', step, step.splitlines()[0])


class NSPanelRadio(unittest.TestCase):
    def test_inputs_select_the_build(self):
        for path in ('radio/radio-tool.c', 'radio/build-otbr.sh', 'radio/config/zcl/zcl_config.zap',
                     'root/glassworks_modes.sh'):
            self.assertIn('nspanel_radio', running('frames/sonoff-nspanel-pro-120/tools/' + path))

    def test_only_radio_lock_changes_select_the_build(self):
        radio = {'name': 'ns-router', 'url': '/blobs/nspanel-radio/v1/router.gbl', 'sha256': 'old'}
        bridge = {'name': 'ns-serial-bridge', 'url': '/blobs/nspanel-serial-bridge/v1/bridge'}

        def runs(assets, extra=''):
            diff = subprocess.CompletedProcess([], 0, stdout='M\0kiln/assets.lock.json\0' + extra)
            locks = [json.dumps({'assets': a}) for a in ([radio, bridge], assets)]
            with patch.object(subprocess, 'run', return_value=diff), patch.object(subprocess, 'check_output', side_effect=locks):
                return changes.from_git('base', 'head')['nspanel_radio'][0]

        self.assertFalse(runs([radio]))
        self.assertTrue(runs([bridge]))
        self.assertTrue(runs([dict(radio, sha256='new'), bridge]))
        self.assertTrue(runs([radio], 'M\0frames/sonoff-nspanel-pro-120/tools/radio/build.sh\0'))
        # a second entry under a radio name runs the build, wherever its URL points
        self.assertTrue(runs([radio, bridge, dict(radio, url='/elsewhere/router.gbl')]))


class AWorkflowChange(unittest.TestCase):
    """A pull request that changes pr.yml: only the jobs it touches, and everything whenever that isn't certain."""
    yml = (ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8')
    # Every job nothing else needs or takes text from.
    ALONE = {'libs-api23', 'api23', 'api23-generic-lint', 'vitro-parity-coverage', 'vitro-parity-issues', 'libs-publish', 'intercom', 'wake-word', 'web', 'refract',
             'scripts', 'vitro-parity-web-cache', 'vitro-parity-kept', 'perf-webrtc', 'immich-contract', 'nspanel-radio', 'root', 'size-generic', 'branding', 'site'}

    def edited(self, *jobs, line='    # edited'):
        text = self.yml
        for job in jobs:
            self.assertEqual(text.count(f'\n  {job}:\n'), 1, job)
            text = text.replace(f'\n  {job}:\n', f'\n  {job}:\n{line}\n')
        return text

    def runs(self, after, *others, before=None):
        out = changes.narrow_workflow(before or self.yml, after, [changes.WORKFLOW, *others])
        return {k for k, (r, _) in out.items() if r}, {why for _, why in out.values()}

    def everything(self, after, why, before=None):
        ran, said = self.runs(after, before=before)
        self.assertEqual(ran, set(changes.RULES), why)
        self.assertEqual(len(said), 1)
        self.assertRegex(said.pop(), why)

    def test_a_change_inside_one_job_runs_it_and_the_tests_that_read_the_file(self):
        self.assertEqual(self.runs(self.edited('root'))[0], {'root', 'app', 'app_others'})
        self.assertEqual(self.runs(self.edited('api23', 'branding'))[0], {'api23', 'branding', 'app', 'app_others'})
        # Always runs, and holds the switches of its own ffmpeg steps.
        self.assertEqual(self.runs(self.edited('scripts'))[0], {'perf', 'parity_ffmpeg', 'app', 'app_others'})

    def test_the_other_files_still_run_what_they_need(self):
        site = 'site/src/app/page.tsx'
        self.assertEqual(self.runs(self.edited('root'), site)[0], {'root', 'app', 'app_others'} | running(site))
        self.assertEqual(self.runs(self.edited('root'), 'gradle.properties')[0], set(changes.RULES))

    def would_run(self, jobs, on, big, *, event='pull_request', ref='refs/pull/1/merge', labels=(), select_result='success'):
        """The jobs of [jobs] a ready pull request (or other event) runs with the switches [on], by each one's own `if` and `needs`. [big]:
        whether the case selection asks for 10 shards or more, which decides between the two picture jobs."""
        results = {}

        def value(name):
            if name in ('true', 'false'):
                return name == 'true'
            fixed = {'github.event_name': event, 'github.ref': ref, 'github.event.pull_request.draft': False, 'inputs.base': ''}
            if name in fixed:
                return fixed[name]
            job, what = re.fullmatch(r'needs\.([a-z0-9-]+)\.(.+)', name).groups()
            if what == 'result':
                return result(job)
            if result(job) != 'success':
                return ''
            if job == 'changes':
                return 'true' if what.removeprefix('outputs.') in on else 'false'
            return {'outputs.mode': 'selected', 'outputs.big': 'true' if big else 'false', 'outputs.web_cache_key': 'k',
                    'outputs.web_prove': 'true', 'outputs.web_fresh': ''}[what]

        def judge(text):
            """GitHub's expression, of what the jobs' conditions use: names, 'strings', contains(...), ==, !=, &&, ||, ! and brackets."""
            tokens = re.findall(r"!cancelled\(\)|contains\([^)]+\)|&&|\|\||[!=]=|[()]|'[^']*'|[A-Za-z][\w.-]*", text)
            self.assertEqual(re.sub(r'\s', '', text), ''.join(re.sub(r'\s', '', t) for t in tokens), 'an expression this test cannot read')

            def either():
                out = both()
                while tokens and tokens[0] == '||':
                    tokens.pop(0)
                    out = both() or out
                return out

            def both():
                out = one()
                while tokens and tokens[0] == '&&':
                    tokens.pop(0)
                    out = one() and out
                return out

            def one():
                t = tokens.pop(0)
                if t == '(':
                    out = either()
                    self.assertEqual(tokens.pop(0), ')')
                    return out
                if t == '!cancelled()':
                    return True
                if t.startswith('contains('):
                    hay, needle = re.fullmatch(r"contains\(([^,]+),\s*'([^']*)'\)", t).groups()
                    self.assertEqual(hay.strip(), 'github.event.pull_request.labels.*.name')
                    return needle in labels
                left = t[1:-1] if t[0] == "'" else value(t)
                if tokens and tokens[0] in ('==', '!='):
                    same = tokens.pop(0) == '=='
                    t = tokens.pop(0)
                    return (left == (t[1:-1] if t[0] == "'" else value(t))) is same
                return left

            out = either()
            self.assertEqual(tokens, [])
            return bool(out)

        def result(job):
            if job == 'changes':
                return 'success'
            if job not in results:
                condition = re.search(r'(?m)^    if: \$\{\{ (.*) \}\}$', jobs[job])[1]
                if not judge(condition):
                    results[job] = 'skipped'
                elif job == 'vitro-parity-select':
                    results[job] = select_result
                else:
                    results[job] = 'success'
            return results[job]

        return {job for job in jobs if result(job) == 'success'}

    def test_failed_parity_selection_skips_pr_draw_unless_full_is_wanted(self):
        """#4808 (run 52110057385): when vitro-parity-select fails or times out on a pull request without device-full,
        no device parity job may fall back to a 48-shard full draw. Nightly, branch push, manual and device-full runs
        keep the emergency full fallback."""
        _, jobs = changes.split_workflow(self.yml)
        all_on = set(changes.RULES)
        for bad in ('failure', 'cancelled'):
            pr_no_label = self.would_run(jobs, all_on, big=False, select_result=bad)
            for dev_job in ('vitro-parity-apk', 'vitro-parity', 'vitro-parity-go', 'vitro-parity-big', 'vitro-parity-kept'):
                self.assertNotIn(dev_job, pr_no_label, (bad, dev_job))

            pr_full_label = self.would_run(jobs, all_on, big=False, labels=('device-full',), select_result=bad)
            self.assertTrue({'vitro-parity-apk', 'vitro-parity-go', 'vitro-parity-big'} <= pr_full_label, (bad, pr_full_label))
            self.assertNotIn('vitro-parity', pr_full_label)

            for event, ref in (('schedule', 'refs/heads/main'), ('push', 'refs/heads/exp/vitro'), ('workflow_dispatch', 'refs/heads/main')):
                non_pr = self.would_run(jobs, all_on, big=False, event=event, ref=ref, select_result=bad)
                self.assertTrue({'vitro-parity-apk', 'vitro-parity'} <= non_pr, (event, bad, non_pr))

        pr_small = self.would_run(jobs, all_on, big=False, select_result='success')
        self.assertTrue({'vitro-parity-apk', 'vitro-parity'} <= pr_small)
        self.assertNotIn('vitro-parity-big', pr_small)
        pr_big = self.would_run(jobs, all_on, big=True, select_result='success')
        self.assertTrue({'vitro-parity-apk', 'vitro-parity-go', 'vitro-parity-big'} <= pr_big)
        self.assertNotIn('vitro-parity', pr_big)

    def test_an_edited_job_really_runs(self):
        """By its own `if` and `needs`, with the switches its edit turns on: whatever a pull request can run at all."""
        _, jobs = changes.split_workflow(self.yml)
        possible = {big: self.would_run(jobs, set(changes.RULES), big) for big in (True, False)}
        never = set(jobs) - possible[True] - possible[False]
        self.assertEqual(never, {'vitro-parity-issues', 'vitro-parity-web-cache'})  # main, the nightly and manual runs
        self.assertIn('vitro-parity-big', possible[True] - possible[False])
        self.assertIn('scripts', self.would_run(jobs, set(), False))
        self.assertNotIn('root', self.would_run(jobs, set(), False))
        for job in set(jobs) - {'changes'}:
            ran, _ = self.runs(self.edited(job))
            for big in (True, False):
                self.assertEqual(job in self.would_run(jobs, ran, big), job in possible[big], (job, big, sorted(ran)))

    def test_a_touched_job_no_switch_starts_runs_everything(self):
        gated = "    if: ${{ !cancelled() && (needs.changes.result != 'success' || needs.changes.outputs.refract != 'false') }}\n"
        self.assertIn(gated, self.yml)
        alone = self.yml.replace(gated, "    if: ${{ !cancelled() && github.event_name == 'pull_request' }}\n")
        self.everything(alone.replace('\n  refract:\n', '\n  refract:\n    # edited\n'), 'no switch starts refract', before=alone)
        odd = self.yml.replace(gated, gated.replace('refract', 'nobody'))
        self.everything(odd.replace('\n  refract:\n', '\n  refract:\n    # edited\n'), 'a switch this selector does not have', before=odd)

    def test_a_blank_line_inside_a_command_is_a_change(self):
        for job in ('root', 'vitro-parity-generated'):
            text = changes.split_workflow(self.yml)[1][job]
            line = re.search(r'\n        run: [|>]-?\n( {10}.*\n)', text)[1]
            self.assertIn(job, changes.workflow_jobs(self.yml, self.yml.replace(text, text.replace(line, line + '\n', 1))))

    def test_every_job_runs_with_all_that_depend_on_it(self):
        _, jobs = changes.split_workflow(self.yml)
        needs = {job: changes.needs_of(job, text) for job, text in jobs.items()}
        for job in set(jobs) - {'changes'}:
            touched, ran = changes.workflow_jobs(self.yml, self.edited(job)), self.runs(self.edited(job))[0]
            self.assertIn(job, touched)
            for other in jobs:
                self.assertTrue(other in touched or not needs[other] & touched, (job, other))
            for one in touched:
                self.assertLessEqual(set(re.findall(r'needs\.changes\.outputs\.([a-z0-9_]+)', jobs[one])), ran, (job, one))
            if job in self.ALONE:
                self.assertEqual(touched, {job})

    def test_what_every_job_shares_runs_everything(self):
        above = 'what stands above the jobs changed'
        for a, b in (('\nenv:\n', '\nenv:\n  X: 1\n'), ('\n  cancel-in-progress: ', '\n  # x\n  cancel-in-progress: '),
                     ('\npermissions:\n', '\npermissions:\n  issues: read\n'), ('\n  pull_request:\n', '\n  pull_request:\n    branches: [main]\n')):
            self.assertIn(a, self.yml)
            self.everything(self.yml.replace(a, b, 1), above)
        self.everything(self.edited('changes'), 'changes decides what other jobs run')

    def test_a_job_others_need_or_take_text_from_runs_them_too(self):
        touched = lambda *jobs: changes.workflow_jobs(self.yml, self.edited(*jobs))
        # The app check gates the big draw, whose job runs vitro-parity's steps, and the reporter reads both.
        self.assertEqual(touched('app-apk'), {'app-apk', 'app', 'vitro-parity-go', 'vitro-parity-big', 'vitro-parity-kept', 'vitro-parity-issues'})
        self.assertEqual(touched('vitro-parity'), {'vitro-parity', 'vitro-parity-big', 'vitro-parity-kept', 'vitro-parity-issues', 'vitro-parity-web-cache'})
        self.assertLess(touched('vitro-parity'), touched('vitro-parity-select'))
        # An anchor the change adds, or one it takes away, with another job using it.
        shared = self.edited('root', line='    env: &mine').replace('\n  site:\n', '\n  site:\n    env: *mine\n')
        self.assertEqual(changes.workflow_jobs(shared, shared.replace('&mine', '&mine # x')), {'root', 'site'})
        self.assertEqual(changes.workflow_jobs(shared, shared.replace('    env: &mine\n', '')), {'root', 'site'})

    def test_a_new_missing_renamed_or_moved_job_runs_everything(self):
        moved = 'a job was added, removed, renamed or moved'
        self.everything(self.yml.replace('\n  root:\n', '\n  extra:\n    needs: changes\n\n  root:\n'), moved)
        self.everything(self.yml.replace('\n  root:\n', '\n  roots:\n'), moved)
        self.everything(self.yml, moved, before=self.yml.replace('\n  root:\n', '\n  extra:\n    needs: changes\n\n  root:\n'))

    def test_a_layout_it_cannot_read_runs_everything(self):
        for after in (self.yml.replace('\njobs:\n', '\n"jobs":\n'), self.edited('root', line='   odd: 1'), self.yml + '\nname: again\n',
                      self.yml + '\n  # nobody\'s\n', self.yml + '\n  root:\n    needs: changes\n', self.yml + '\n  "quoted": {}\n',
                      self.yml.replace('\n  root:\n    needs: changes\n', '\n  root:\n    needs:\n      - changes\n'), ''):
            self.assertNotEqual(after, self.yml)
            self.everything(after, 'pr.yml')

    def test_pull_request_4080s_change_runs_the_picture_jobs_and_what_its_files_need(self):
        # Its pr.yml edit: the case selection, the picture job and the big draw that shares its steps. Its other files:
        files = ['docs/ci.md', 'tools/vitro-parity/device.mjs', 'tools/vitro-parity/select-ci.sh', 'tools/vitro-parity/test/test_affected.py',
                 'engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/DeviceParityReportTest.kt']
        ran, _ = self.runs(self.edited('vitro-parity-select', 'vitro-parity', 'vitro-parity-big'), *files)
        # The big draw waits for the app check, so the app's switches are on too, `size` with its release
        # build among them; root, lint and the rest aren't.
        self.assertLessEqual({'app', 'app_others', 'app_vitro', 'size', 'vitro_parity', 'web', 'site', 'parity_ffmpeg'}, ran)
        self.assertFalse(ran & {'root', 'size_generic', 'api23', 'libs_api23', 'libs_publish', 'branding', 'intercom', 'perf_webrtc',
                                'immich_contract', 'nspanel_radio', 'refract', 'wake_word', 'perf'})

    def test_only_a_pull_request_is_narrowed(self):
        # What git answers: the changed files, then pr.yml before and after.
        diff = SimpleNamespace(stdout=f'M\0{changes.WORKFLOW}\0')
        texts = [SimpleNamespace(stdout=t) for t in (self.yml, self.edited('root'))]
        with patch.object(subprocess, 'run', side_effect=[diff, *texts]):
            self.assertFalse(changes.from_git('base', 'head', pull_request=True)['web'][0])
        with patch.object(subprocess, 'run', side_effect=[diff]):
            self.assertTrue(all(r for r, _ in changes.from_git('base', 'head').values()))
        failed = subprocess.CalledProcessError(128, 'git')
        with patch.object(subprocess, 'run', side_effect=[diff, failed]):
            self.assertTrue(all(r for r, _ in changes.from_git('base', 'head', pull_request=True).values()))
        pick = changes.split_workflow(self.yml)[1]['changes']
        self.assertEqual(re.findall(r'^ *(\S+)\) set -- .*--pull-request', pick, re.M), ['pull_request'])

    def test_the_unit_tests_that_read_pr_yml_are_the_ones_it_knows(self):
        listed = subprocess.run(['git', 'grep', '-lE', r'workflows/pr\.yml', '--', '*Test.kt', '*.test.ts', '*.test.tsx'], cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(sorted(Path(f).name for f in listed.stdout.split()), ['ApkAbiListsTest.kt', 'branding.test.ts'])
        # The first runs with app_others; the second names it in a comment.
        self.assertNotRegex((ROOT / 'frames/aqara-s1-plus/installer/test/branding.test.ts').read_text(encoding='utf-8'), r'(?m)^(?!\s*//).*pr\.yml')


class FailsClosed(unittest.TestCase):
    def test_no_base_runs_everything(self):
        for base in ('', '0' * 40):
            self.assertTrue(all(r for r, _ in changes.from_git(base, 'HEAD').values()))

    def test_a_base_git_cannot_find_runs_everything(self):
        self.assertTrue(all(r for r, _ in changes.from_git('f' * 40, 'HEAD').values()))


class PrYmlFollowsTheTable(unittest.TestCase):
    yml = (ROOT / '.github/workflows/pr.yml').read_text()
    parts = re.split(r'^  ([a-z0-9-]+):\n', yml.split('\njobs:\n', 1)[1], flags=re.M)
    jobs = dict(zip(parts[1::2], parts[2::2]))

    def test_every_job_needs_changes_and_skips_at_job_level(self):
        for job, body in self.jobs.items():
            if job == 'changes':
                continue
            # `needs: changes`, or a list with it first (vitro-parity-issues also waits for the jobs whose reports it reads).
            self.assertRegex(body, r'(?m)^    needs: (changes|\[changes(, [a-z0-9-]+)+\])$', job)
            self.assertRegex(body, r"    if: \$\{\{ !cancelled\(\)", job)

    def test_every_key_is_an_output_of_changes_and_used(self):
        outputs = re.findall(r'\n      ([a-z0-9_]+): \$\{\{ steps\.pick\.outputs\.\1 \}\}', self.jobs['changes'])
        self.assertEqual(sorted(outputs), sorted(changes.RULES))
        for key in changes.RULES:
            self.assertIn(f"needs.changes.result != 'success' || needs.changes.outputs.{key} != 'false'", self.yml, key)

    def test_every_use_of_an_output_runs_when_changes_did_not_succeed(self):
        uses = re.findall(r"^ *(?:if: )?(.*needs\.changes\.outputs\.[a-z0-9_]+.*)$", self.yml, re.M)
        self.assertGreater(len(uses), len(changes.RULES))
        for line in uses:
            self.assertRegex(line, r"needs\.changes\.result != 'success' \|\| needs\.changes\.outputs\.[a-z0-9_]+ != 'false'", line)

    def test_a_job_with_a_rule_is_gated_on_it_at_job_level(self):
        for job, body in self.jobs.items():
            key = job.replace('-', '_')
            if key in changes.RULES:
                job_if = re.search(r'^    if: (.*)$', body, re.M).group(1)
                if job == 'app-apk':
                    # app-apk also hosts the per-library interop checks (esphome, raop, urlcast, avtransport, script_engine).
                    expected = (
                        "${{ !cancelled() && (needs.changes.result != 'success' "
                        "|| needs.changes.outputs.esphome != 'false' || needs.changes.outputs.raop != 'false' "
                        "|| needs.changes.outputs.urlcast != 'false' || needs.changes.outputs.avtransport != 'false' "
                        "|| needs.changes.outputs.script_engine != 'false') }}"
                    )
                    self.assertEqual(job_if, expected, job)
                    continue
                # The device parity run also skips on draft PRs, pushes to main (PRs and nightly cover it), when selection fails on a PR without device-full, and when its case selection finds nothing drawn changed (affected.py).
                more = " && github.event.pull_request.draft != true && (github.event_name != 'push' || github.ref != 'refs/heads/main') && (needs.vitro-parity-select.result == 'success' || github.event_name != 'pull_request' || contains(github.event.pull_request.labels.*.name, 'device-full')) && needs.vitro-parity-select.outputs.mode != 'skip' && (github.event_name != 'pull_request' || needs.vitro-parity-select.outputs.big == 'false')" if job == 'vitro-parity' else ''
                self.assertEqual(job_if, f"${{{{ !cancelled() && (needs.changes.result != 'success' || needs.changes.outputs.{key} != 'false'){more} }}}}", job)

    def test_every_checkout_has_a_short_timeout_and_retry(self):
        """#4808 (run 52110057385): git fetch hung past GIT_HTTP_LOW_SPEED_TIME in vitro-parity-select (5 m) and
        size-generic (30+ m). Every checkout in pr.yml and size-comment.yml has a 2-minute step limit and one retry,
        and the job limit leaves room for both tries plus the job's own work."""
        for wf in ('pr.yml', 'size-comment.yml', 'vitro-parity-density.yml'):
            text = (ROOT / '.github/workflows' / wf).read_text(encoding='utf-8')
            self.assertIn('  GIT_HTTP_LOW_SPEED_LIMIT: 1000\n  GIT_HTTP_LOW_SPEED_TIME: 30\n', text, wf)
            parts = re.split(r'^  ([a-z0-9-]+):\n', text.split('\njobs:\n', 1)[1], flags=re.M)
            for name, body in zip(parts[1::2], parts[2::2]):
                if 'uses: actions/checkout@' not in body:
                    continue
                job_timeout = int(re.search(r'^    timeout-minutes:\s*(\d+)', body, re.M).group(1))
                self.assertGreaterEqual(job_timeout, 8, (wf, name))
                steps = re.split(r'^      - ', body, flags=re.M)[1:]
                co = [(i, s) for i, s in enumerate(steps) if 'uses: actions/checkout@' in s]
                self.assertEqual(len(co), 2, (wf, name))
                (i1, s1), (i2, s2) = co
                self.assertEqual(i2, i1 + 1, (wf, name))
                self.assertIn('id: checkout\n', s1, (wf, name))
                self.assertIn('timeout-minutes: 2\n', s1, (wf, name))
                self.assertIn('continue-on-error: true\n', s1, (wf, name))
                self.assertIn("if: steps.checkout.outcome != 'success'\n", s2, (wf, name))
                self.assertIn('timeout-minutes: 2\n', s2, (wf, name))
                self.assertNotIn('continue-on-error', s2, (wf, name))
                with_block = lambda s: re.findall(r'^          [^#\s].*$', s.split('with:\n', 1)[1], re.M)
                self.assertEqual(with_block(s1), with_block(s2), (wf, name))

    def test_a_run_on_main_finishes_and_the_nightly_and_manual_runs_wait_for_nobody(self):
        group, cancel = re.search(r'(?m)^concurrency:\n  group: (.*)\n  cancel-in-progress: (.*)$', self.yml).groups()
        self.assertEqual(cancel, "${{ github.event_name != 'push' || github.ref != 'refs/heads/main' }}")
        # A pull request's number, else a push's branch, else the run's own id (the nightly, a manual run); a rerun apart.
        self.assertEqual(group, "pr-${{ github.event.pull_request.number || (github.event_name == 'push' && github.ref) || github.run_id }}"
                                "${{ github.run_attempt != '1' && format('-rerun-{0}', github.run_id) || '' }}")
        # No finished run to compare with: the push before may be the one whose own run never started.
        self.assertIn('if [ "$BRANCH" = main ]; then base=""; else base="$BEFORE"; fi', self.jobs['changes'])
        # What a skipped merge changed is tested in the next run: it compares with the last one that finished.
        self.assertIn('select(.conclusion == "success" or .conclusion == "failure")][0].head_sha', self.jobs['changes'])

    def test_both_halves_of_api23_run_on_the_same_inputs(self):
        one, two = (self.jobs[j] for j in ('api23', 'api23-generic-lint'))
        self.assertEqual(*(re.search(r'^    if: (.*)$', j, re.M).group(1) for j in (one, two)))
        self.assertIn('api23-report.py --check tools/legacy/api23-baseline.txt', one)
        self.assertIn('GITHUB_STEP_SUMMARY', one)
        self.assertIn('run: ./gradlew :generic-android:lintDebug\n', two)
        self.assertEqual(self.yml.count(':generic-android:lintDebug'), 1)

    def test_both_api23_jobs_raise_gradle_and_kotlin_heaps_to_5g(self):
        props = (ROOT / 'gradle.properties').read_text(encoding='utf-8')
        self.assertRegex(props, r'(?m)^org\.gradle\.jvmargs=-Xmx3g\b')
        self.assertRegex(props, r'(?m)^kotlin\.daemon\.jvmargs=-Xmx4g\b')
        for name in ('api23', 'api23-generic-lint'):
            job = self.jobs[name]
            self.assertIn(
                "sed -i '/^org\\.gradle\\.jvmargs=/s/-Xmx3g/-Xmx5g/' gradle.properties && grep -E '^org\\.gradle\\.jvmargs=.*-Xmx5g' gradle.properties",
                job,
                name,
            )
            self.assertIn(
                "sed -i '/^kotlin\\.daemon\\.jvmargs=/s/-Xmx4g/-Xmx5g/' gradle.properties && grep -E '^kotlin\\.daemon\\.jvmargs=.*-Xmx5g' gradle.properties",
                job,
                name,
            )

    def test_push_to_main_skips_device_parity(self):
        for job in ('vitro-parity-select', 'vitro-parity-apk', 'vitro-parity'):
            job_if = re.search(r'^    if: (.*)$', self.jobs[job], re.M).group(1)
            self.assertIn("(github.event_name != 'push' || github.ref != 'refs/heads/main')", job_if, job)
        self.assertIn('Device parity skipped: push to main', self.jobs['changes'])

    def test_a_draft_runs_only_scripts_and_ready_for_review_runs_the_rest(self):
        on = self.yml.split('\non:\n', 1)[1].split('\npermissions:\n', 1)[0]
        self.assertIn('  pull_request:\n    types: [opened, synchronize, reopened, ready_for_review, converted_to_draft]\n', on)
        self.assertIn('set -- "$@" --draft ;;', self.jobs['changes'])
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            changes.main(['--files', 'core/src/main/java/a/B.kt', 'docs/ci.md', '--draft'])
        self.assertEqual(sorted(out.getvalue().split()), sorted(f'{key}={"true" if key == "app" else "false"}' for key in changes.RULES))
        # With those, every job but `app` and `scripts` is skipped: by its own rule, the event, or a job it needs.
        for job in ('vitro-parity-select', 'vitro-parity-apk', 'vitro-parity'):
            job_if = re.search(r'^    if: (.*)$', self.jobs[job], re.M).group(1)
            self.assertIn('github.event.pull_request.draft != true', job_if, job)
        for job, body in self.jobs.items():
            if job not in ('changes', 'app', 'scripts'):
                self.assertRegex(re.search(r'^    if: (.*)$', body, re.M).group(1), r'needs\.changes\.outputs|github\.ref|needs\.vitro-parity-', job)
        for job in ('vitro-parity-apk', 'vitro-parity'):
            job_if = re.search(r'^    if: (.*)$', self.jobs[job], re.M).group(1)
            self.assertIn("needs.vitro-parity-select.outputs.mode != 'skip'", job_if, job)
        # The required checks never wait on the device run.
        for job in ('app', 'web', 'scripts', 'root', 'wake-word', 'app-tests-vitro', 'vitro-parity-generated', 'vitro-parity-coverage'):
            needs = re.findall(r'[a-z0-9-]+', re.search(r'^    needs: (.*)$', self.jobs[job], re.M).group(1))
            for dev_job in ('vitro-parity-select', 'vitro-parity-apk', 'vitro-parity', 'vitro-parity-go', 'vitro-parity-big'):
                self.assertNotIn(dev_job, needs, f'{job} must not depend on {dev_job}')
        # A draft's size comment stays: nobody said that its change no longer touches the APKs.
        self.assertEqual(self.jobs['changes'].count("github.event.pull_request.draft != true && steps.pick.outputs.size == 'false'"), 2)

    def test_the_base_is_built_without_lint_and_the_branch_with_it(self):
        for job, module in (('size', ':kiosk'), ('size-generic', ':generic-android')):
            calls = re.findall(rf'\./gradlew --stacktrace {module}:assembleRelease[^\n;]*', self.jobs[job])
            self.assertEqual([' -x lintVitalRelease ' in c for c in calls], [False, True], job)

    def test_a_pull_requests_big_draw_waits_for_the_app_tests(self):
        def job_if(job):
            return re.search(r'^    if: (.*)$', self.jobs[job], re.M).group(1)
        small, go, big = job_if('vitro-parity'), job_if('vitro-parity-go'), self.jobs['vitro-parity-big']
        # The two draws split every run between them: a big one on a pull request (also one the planner failed on, whose
        # `big` is empty) goes through the gate, anything else starts at once.
        either = " && (github.event_name != 'pull_request' || needs.vitro-parity-select.outputs.big == 'false') }}"
        gated = " && github.event_name == 'pull_request' && needs.vitro-parity-select.outputs.big != 'false' }}"
        self.assertTrue(small.endswith(either) and go.endswith(gated), (small, go))
        self.assertEqual(small.removesuffix(either), go.removesuffix(gated))
        self.assertIn('needs: [changes, vitro-parity-select, app]\n', self.jobs['vitro-parity-go'])
        self.assertIn('needs: [changes, vitro-parity-select, vitro-parity-apk, vitro-parity-go]\n', big)
        self.assertEqual(job_if('vitro-parity-big'), "${{ !cancelled() && needs.vitro-parity-go.result == 'success' }}")
        # A shard re-run alone keeps the gate's yes, so it asks for the head itself, before anything that takes time.
        first = self.jobs['vitro-parity'].split('    steps: &draw-steps\n', 1)[1].split('      - uses: actions/setup-java', 1)[0]
        self.assertIn("if: github.event_name == 'pull_request' && github.run_attempt > 1\n", first)
        self.assertIn('run: bash tools/vitro-parity/draw-go.sh head\n', first)
        # One copy of the draw.
        for key, anchor in (('permissions', 'draw-permissions'), ('strategy', 'draw-shards'), ('env', 'draw-env'), ('steps', 'draw-steps')):
            self.assertIn(f'    {key}: &{anchor}\n', self.jobs['vitro-parity'])
            self.assertRegex(big, rf'(?m)^    {key}: \*{anchor}$')
        self.assertEqual(re.search(r'^    name: .*$', big, re.M).group(), re.search(r'^    name: .*$', self.jobs['vitro-parity'], re.M).group())

    def test_a_big_draw_that_doesnt_start_is_red(self):
        script = os.path.join(ROOT, 'tools/vitro-parity/draw-go.sh')

        def go(app, needed='true', labels='', count='12', gh=0, head='abc', args=()):
            with tempfile.TemporaryDirectory() as tmp:
                stub = os.path.join(tmp, 'stub.bash')
                with open(stub, 'w', encoding='utf-8') as f:
                    f.write(f'gh() {{ case "$2" in */labels) printf "%s\\n" {labels!r} ;; *) echo {head} ;; esac; return {gh}; }}\n')
                p = subprocess.run(['bash', script, *args], capture_output=True, text=True, env={
                    **os.environ, 'BASH_ENV': stub, 'APP': app, 'APP_NEEDED': needed, 'COUNT': count, 'HEAD_SHA': 'abc', 'PR': '1', 'REPO': 'o/r'})
                return p.returncode, p.stdout
        self.assertEqual(go('success')[0], 0)
        self.assertEqual(go('skipped', needed='false')[0], 0)
        for app, needed in (('failure', 'true'), ('cancelled', 'true'), ('skipped', 'true'), ('skipped', ''), ('', 'false'), ('failure', 'false')):
            code, out = go(app, needed)
            self.assertEqual(code, 1, (app, needed))
            self.assertIn(f"::error title=Pictures not drawn::Gate: the app check is '{app}', so 12 shards didn't start", out)
        self.assertEqual(go('failure', gh=1)[0], 1)  # labels it can't read are none
        self.assertEqual(go('failure', labels='device-full')[0], 1)
        code, out = go('failure', labels='device-draw-anyway', count='')
        self.assertEqual(code, 0)
        self.assertIn('drawing all shards anyway', out)
        # A rerun of a head that's gone draws nothing, whatever the app tests and the label say.
        for app in ('success', 'failure'):
            code, out = go(app, labels='device-draw-anyway', head='def')
            self.assertEqual(code, 1)
            self.assertIn('a newer push', out)
        self.assertEqual(go('success', gh=1)[0], 0)  # a head it can't read doesn't stop a green one
        # A shard that is re-run asks only for the head: the app tests had their say in the gate.
        for head, code in (('abc', 0), ('def', 1)):
            self.assertEqual(go('', head=head, args=('head',))[0], code)
        self.assertEqual(go('', gh=1, args=('head',))[0], 0)


@unittest.skipUnless(shutil.which('bash') and os.name == 'posix', "runs the step's own script")
class WhatAPushIsComparedWith(unittest.TestCase):
    step = re.search(r"      - name: Pick the jobs\n(?:        .*\n)*?        run: \|\n((?:          .*\n)+)",
                     (ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8')).group(1)

    def picked(self, event, branch='main', finished='', fetches=()):
        """The arguments changes.py gets. [finished]: the last finished push run's commit, '' for none; [fetches]: what git can fetch."""
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            (tmp / 'gh').write_text('#!/usr/bin/env bash\necho "$FINISHED"\n')
            (tmp / 'git').write_text('#!/usr/bin/env bash\nfor f in $FETCHES; do [ "${@: -1}" = "$f" ] && exit 0; done; exit 1\n')
            (tmp / 'python3').write_text('#!/usr/bin/env bash\nshift; echo "$@"\n')
            for f in ('gh', 'git', 'python3'):
                (tmp / f).chmod(0o755)
            (tmp / 'step.sh').write_text(re.sub('(?m)^ {10}', '', self.step))
            subprocess.run(['bash', '-e', 'step.sh'], cwd=tmp, check=True, timeout=30, env=dict(
                os.environ, PATH=f'{tmp}:{os.environ["PATH"]}', EVENT=event, BRANCH=branch, BEFORE='before', REPO='o/r', DISPATCH_BASE='',
                FINISHED=finished, FETCHES=' '.join(fetches), GITHUB_OUTPUT=str(tmp / 'out'), GITHUB_STEP_SUMMARY=str(tmp / 'md')))
            return (tmp / 'out').read_text().split(' --summary')[0]

    def test_only_a_draft_asks_for_nothing_but_scripts(self):
        for draft, args in (('true', '--base HEAD^1 --pull-request --draft'), ('false', '--base HEAD^1 --pull-request')):
            with patch.dict(os.environ, DRAFT=draft):
                self.assertEqual(self.picked('pull_request'), args)
                self.assertEqual(self.picked('schedule'), '--all')

    def test_main_compares_with_its_last_finished_run_or_runs_everything(self):
        self.assertEqual(self.picked('push', finished='done', fetches=('done', 'before')), '--base done')
        # The push before may be a merge whose own run never started, so it's no base on main.
        self.assertEqual(self.picked('push', finished='', fetches=('before',)), '--all')
        self.assertEqual(self.picked('push', finished='gone', fetches=('before',)), '--all')

    def test_another_branch_falls_back_to_the_push_before(self):
        self.assertEqual(self.picked('push', 'exp/vitro', '', ('before',)), '--base before')
        self.assertEqual(self.picked('push', 'exp/vitro', '', ()), '--all')

    def test_the_nightly_and_a_manual_run_check_everything_and_a_pull_request_its_own_change(self):
        for event in ('schedule', 'workflow_dispatch'):
            self.assertEqual(self.picked(event, finished='done', fetches=('done',)), '--all')
        self.assertEqual(self.picked('pull_request', finished='done', fetches=('done',)), '--base HEAD^1 --pull-request')

    def test_a_size_comment_isnt_called_stale_while_the_generic_size_was_due(self):
        yml = (ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8')
        self.assertIn("GENERIC: ${{ steps.pick.outputs.size_generic != 'false' }}", yml)
        comment = (ROOT / '.github/workflows/size-comment.yml').read_text(encoding='utf-8')
        read = re.search(r"skipped=\$\((python3 -c '.*') \"\$who\"\)", comment)[1]
        for generic, skipped in ((True, 'False'), (False, 'True')):
            with tempfile.TemporaryDirectory() as tmp:
                pr = Path(tmp) / 'pr.json'
                pr.write_text(json.dumps({'pr': 1, 'head_sha': 'x', 'skipped': True, 'generic': generic}))
                (Path(tmp) / 'read.sh').write_text(f'{read} pr.json\n')
                out = subprocess.run(['bash', 'read.sh'], cwd=tmp, check=True, capture_output=True, text=True)
                self.assertEqual(out.stdout.strip(), skipped)


class GeneratedParityShards(unittest.TestCase):
    """vitro-parity-generated draws every generated case in ParityFiles.SHARDS test classes on one runner, and runs what
    app-tests-vitro leaves out. ParityShardTest checks that each shard has its classes."""
    jobs = PrYmlFollowsTheTable.jobs
    KT = ROOT / 'engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity'

    def test_the_job_runs_every_shard(self):
        job = self.jobs['vitro-parity-generated']
        self.assertNotIn('matrix', job)
        self.assertEqual(re.findall(r"--tests '([^']*)'", job), ['*.VitroParityHarnessShard*', '*.VitroA11yCorpusShard*'])
        self.assertIn("'-PvitroParityCases=s-*,x-*,t-*' -PvitroParityShards=true\n", job)
        # Without the option the build leaves the shards' classes out, so the other Vitro jobs don't draw their cases again.
        gradle = (ROOT / 'engines/engine-vitro/build.gradle.kts').read_text(encoding='utf-8')
        self.assertIn('if (findProperty("vitroParityShards") != "true") exclude("**/VitroParityHarnessShard*", "**/VitroA11yCorpusShard*")', gradle)

    def test_each_vitro_unit_test_has_one_runner(self):
        # Gradle assigns each class one index. Every index must run once, with exactly the
        # classes run separately on the parity runner left out of every numbered shard.
        tasks = re.findall(r"^ +tasks: '([^']+)'$", self.jobs['app-tests-vitro'], re.M)
        separate = [pattern for task in tasks for pattern in re.findall(r'--tests (\S+)', task)]
        numbered = [task for task in tasks if '--tests ' not in task]
        self.assertTrue(separate)
        self.assertEqual(len(separate), len(set(separate)))
        self.assertTrue(numbered)
        self.assertCountEqual([re.search(r'-PvitroTestsShard=(\S+)', task)[1] for task in numbered],
                              [f'{i}/{len(numbered)}' for i in range(len(numbered))])
        for task in numbered:
            excluded = re.search(r'-PvitroTestsExclude=(\S+)', task)[1].split(',')
            self.assertCountEqual(excluded, separate)

    def test_coverage_counts_the_shards_there_are(self):
        n = re.search(r'const val SHARDS = (\d+)\n', (self.KT / 'ParityModel.kt').read_text(encoding='utf-8'))[1]
        coverage = self.jobs['vitro-parity-coverage']
        self.assertIn(f'          SHARDS: {n} # ParityFiles.SHARDS\n', coverage)
        self.assertIn('[ "$n" -ne "$SHARDS" ]', coverage)
        self.assertIn('vitro-parity/shard-*/report.json\n', self.jobs['vitro-parity-generated'])
        self.assertEqual(re.findall(r'name: (vitro-generated-results.*)', self.jobs['vitro-parity-generated'] + coverage), ['vitro-generated-results'] * 2)


class GradleJobsForgetMisses(unittest.TestCase):
    def test_every_gradle_job_ends_by_dropping_dependency_metadata_on_failure(self):
        last = ("      - name: Forget Gradle's dependency metadata after a failure\n        if: failure()\n"
                "        run: rm -rf ~/.gradle/caches/modules-2/metadata-*\n")
        for name in ('pr.yml', 'core-emulators.yml', 'vitro-parity-density.yml'):
            jobs = re.split(r'^  [a-z0-9-]+:\n', (ROOT / '.github/workflows' / name).read_text().split('\njobs:\n', 1)[1], flags=re.M)
            gradle = [j for j in jobs if 'gradle/actions/setup-gradle@' in j]
            self.assertTrue(gradle, name)
            for job in gradle:
                # A comment above the next job belongs to it, not to this one.
                body = re.sub(r'(\n *#[^\n]*|\n *)+\Z', '', job)
                self.assertTrue(body.endswith(last.rstrip('\n')), job[:200])

    def test_gradle_waits_out_a_rate_limit_in_every_workflow_that_restores_its_home(self):
        """The burst after a forgotten metadata (about 1,200 requests for libs-api23's lint) draws 429s from Maven
        Central; Gradle's default 3 tries in 3 s then failed the job, and the rerun the same way (docs/ci.md, Caches)."""
        for path in sorted((ROOT / '.github/workflows').glob('*.yml')):
            text = path.read_text()
            if 'gradle/actions/setup-gradle@' not in text:
                continue
            head = text.split('\njobs:\n', 1)[0]
            self.assertIn('\nenv:\n  GRADLE_OPTS: -Dorg.gradle.internal.repository.max.tentatives=7 '
                          '-Dorg.gradle.internal.repository.initial.backoff=2000\n', head, path.name)
            self.assertNotIn('GRADLE_OPTS', text.split('\njobs:\n', 1)[1], f'{path.name}: a job sets its own GRADLE_OPTS')


class MavenCentralMirror(unittest.TestCase):
    """Maven Central's 429s failed CI's downloads: Gradle and Robolectric ask Google's mirror of it first
    (docs/ci.md, Caches)."""
    MIRROR = 'https://maven-central.storage-download.googleapis.com/maven2/'

    def test_every_repositories_block_asks_the_mirror_just_before_maven_central(self):
        files = subprocess.run(['git', 'ls-files', '*.gradle.kts'], cwd=ROOT, capture_output=True, text=True,
                               check=True).stdout.split()
        centrals = 0
        for name in files:
            lines = [l.strip() for l in (ROOT / name).read_text().splitlines()]
            for i, line in enumerate(lines):
                if line == 'mavenCentral()':
                    centrals += 1
                    self.assertEqual(lines[i - 1], f'maven("{self.MIRROR}")', f'{name}:{i + 1}')
                elif 'mavenCentral' in line and not line.startswith('//'):
                    self.fail(f'{name}:{i + 1}: Maven Central declared another way: {line}')
        self.assertGreaterEqual(centrals, 4)  # two in the root settings, two in build-logic's

    def test_build_logic_asks_only_the_plugin_portal_for_kotlin_dsl(self):
        """With Central in its plugin repositories, a 429 from Central for kotlin-dsl's marker lost the plugin on a
        clean runner (#868). tools/ci/gradle-without-central.sh is the check that runs it."""
        settings = (ROOT / 'build-logic/settings.gradle.kts').read_text()
        plugins = settings.split('pluginManagement {', 1)[1].split('\n}\n', 1)[0]
        self.assertIn('exclusiveContent {\n            forRepository { gradlePluginPortal() }\n            filter {\n'
                      '                includeGroup("org.gradle.kotlin")\n'
                      '                includeGroup("org.gradle.kotlin.kotlin-dsl")\n', plugins)

    def test_robolectric_fetches_its_jars_from_the_mirror(self):
        plugin = (ROOT / 'build-logic/src/main/kotlin/glassworks.android.gradle.kts').read_text()
        self.assertIn(f'tasks.withType<Test>().configureEach {{\n    systemProperty("robolectric.dependency.repo.url", '
                      f'"{self.MIRROR}")\n}}\n', plugin)


class PrYmlSpeedUps(unittest.TestCase):
    """#536: what made jobs faster must not drop a check."""
    yml = PrYmlFollowsTheTable.yml
    jobs = PrYmlFollowsTheTable.jobs

    def test_the_webrtc_halves_run_every_webrtc_and_dialog_test(self):
        body = self.jobs['perf-webrtc']
        files = sorted(p.name for p in (ROOT / 'tools/perf/test').iterdir()
                       if p.name == 'test_webrtc.py' or p.name.endswith(('.e2e.test.mjs', '.gecko.test.mjs')))
        self.assertGreaterEqual(len(files), 4)
        for name in files:
            self.assertEqual(body.count(name), 1, name)
        self.assertIn('        part: [relay, dialogs]\n', body)
        for part in ('relay', 'dialogs'):
            self.assertIn(f'            {part})\n', body)

    def test_the_app_shards_run_every_test_task(self):
        """`app-tests-others` runs `test` without the tasks that have jobs of their own, and without nothing else."""
        vitro_shards = dict(re.findall(r"^          - shard: ([a-z0-9-]+)\n            tasks: '([^']+)'\n", self.jobs['app-tests-vitro'], re.M))
        self.assertTrue(vitro_shards)
        kiosk_task = re.search(r'\./gradlew [^\n]+ (:kiosk:test)\b', self.jobs['app-tests-kiosk']).group(1)
        others_cmd = re.search(r'\./gradlew --no-daemon --parallel (test[^\n]+)', self.jobs['app-tests-others']).group(1).split()
        self.assertEqual(others_cmd[0], 'test')
        self.assertEqual(others_cmd[1::2], ['-x'] * (len(others_cmd) // 2))
        self.assertEqual(set(others_cmd[2::2]), {kiosk_task} | {tasks.split()[0] for tasks in vitro_shards.values()})
        self.assertIn('    strategy:\n      fail-fast: false\n', self.jobs['app-tests-vitro'])

    def test_the_s1s_release_is_built_once_and_checked_before_the_base(self):
        size = self.jobs['size']
        own, base = size.split('      - name: Release APKs of the base\n', 1)
        for step in (':kiosk:assembleRelease', 'tools/release/check-update-compat.sh "$RUNNER_TEMP/apk/head-$abi.apk"', '        id: own\n'):
            self.assertIn(step, own)
        self.assertIn('        id: base\n        continue-on-error: true\n', base)
        for name, job in self.jobs.items():
            self.assertTrue(name == 'size' or ':kiosk:assembleRelease' not in job, name)

    def step(self, job, name):
        """The step's script, as it runs."""
        body = self.jobs[job].split(f'      - name: {name}\n', 1)[1].split('\n      - ', 1)[0].split('        run: |\n', 1)[1]
        return ''.join(line[10:] if line.strip() else '\n' for line in body.split('\n\n  ', 1)[0].splitlines(True)) + '\n'

    def test_the_app_check_stops_on_the_sizes_own_verdict_and_not_on_its_report(self):
        script = self.step('app', 'Every shard passed')
        def gate(size, outputs=None, draft='false', **others):
            needs = {'changes': {'result': 'success', 'outputs': {}}, 'app-tests-kiosk': {'result': 'success', 'outputs': {}}, 'app-apk': {'result': 'skipped', 'outputs': {}},
                     'size': {'result': size, 'outputs': outputs or {}}}
            needs |= {k.replace('_', '-'): {'result': v, 'outputs': {}} for k, v in others.items()}
            done = subprocess.run(['bash', '-e', '-c', script], env={**os.environ, 'NEEDS': json.dumps(needs), 'DRAFT': draft}, capture_output=True, text=True)
            return done.returncode == 0, done.stdout
        self.assertTrue(gate('success', {'own': 'ok'})[0])
        self.assertTrue(gate('skipped')[0])
        passed, says = gate('skipped', draft='true')
        self.assertFalse(passed, 'a skipped or green check would let a draft just marked ready be merged')
        self.assertIn('Mark it ready for review', says)
        self.assertTrue(gate('failure', {'own': 'ok', 'over': ''})[0], 'the base or the report failed, not this branch')
        self.assertFalse(gate('failure')[0], "the release build or the update check didn't get through")
        self.assertFalse(gate('cancelled')[0])
        self.assertFalse(gate('failure', {'own': 'ok'}, app_tests_kiosk='failure')[0])
        passed, says = gate('failure', {'over': 'arm64-v8a: the APK is 121.50 MB, 1.50 MB over its budget of 120.00 MB. Only the maintainer raises the budget.'})
        self.assertFalse(passed)
        self.assertIn('::error::Gate: arm64-v8a: the APK is 121.50 MB, 1.50 MB over its budget', says)

    def test_the_size_job_says_what_is_wrong_and_what_stops_a_merge(self):
        script = self.step('size', 'Within the budget, and everything measured')
        def end(over='', bundle='success', base='success'):
            done = subprocess.run(['bash', '-e', '-c', script], env={**os.environ, 'OVER': over, 'BUNDLE': bundle, 'BASE': base}, capture_output=True, text=True)
            return done.returncode, done.stdout
        self.assertEqual(end(), (0, ''))
        code, says = end('1.50 MB over its budget')
        self.assertEqual((code, says), (1, '::error::1.50 MB over its budget\n'))
        for one in ({'bundle': 'failure'}, {'base': 'failure'}):
            code, says = end(**one)
            self.assertEqual(code, 1)
            self.assertIn("This alone doesn't stop a merge.", says)

    def test_a_failed_app_build_says_why(self):
        """#3623: `:kiosk:packageRelease` failed twice with no cause in the log. Every job that packages the app prints
        the stack trace, and the machine's disk and memory after a failure."""
        packages = re.compile(r':(?:kiosk|generic-android|engine-vitro):(?:assemble|bundle)')
        jobs = {name for name, job in self.jobs.items() if packages.search(job)}
        self.assertEqual(jobs, {'size', 'size-generic', 'vitro-parity-apk'})
        for name in jobs:
            for call in re.findall(r'\./gradlew [^\n]*', self.jobs[name]):
                if packages.search(call):
                    self.assertIn(' --stacktrace ', call, name)
            self.assertIn('        if: failure()\n        run: tools/ci/gradle-failure-facts.sh\n', self.jobs[name], name)
            self.assertIn("      JDK_JAVA_OPTIONS: '-Xlog:gc*:file=/tmp/gradle-gc-%p.log:uptime'\n    steps:\n", self.jobs[name], name)

    def test_the_failure_facts_never_fail_a_step_and_keep_the_daemons_environment_out(self):
        with tempfile.TemporaryDirectory() as home:
            daemon = Path(home) / 'daemon/9.8.1'
            daemon.mkdir(parents=True)
            (daemon / 'daemon-1.out.log').write_text(
                'Configuring env variables: [TOKEN=hidden]\nCaused by: java.lang.OutOfMemoryError: Java heap space\n')
            for gradle_home, says in ((home, 'java.lang.OutOfMemoryError: Java heap space'), (f'{home}/none', 'nothing')):
                done = subprocess.run(['bash', str(ROOT / 'tools/ci/gradle-failure-facts.sh')], capture_output=True, text=True,
                                      env={**os.environ, 'GRADLE_USER_HOME': gradle_home}, timeout=60)
                self.assertEqual(done.returncode, 0, done.stderr)
                self.assertIn(says, done.stdout.split("daemons' logs\n", 1)[1])
                self.assertNotIn('hidden', done.stdout + done.stderr)

    def test_every_app_packages_after_a_full_collection(self):
        """#3623: packaging ran out of heap over the garbage lint leaves. The convention plugin collects it first, so every
        module that builds an APK has to apply it."""
        convention = (ROOT / 'build-logic/src/main/kotlin/glassworks.android.gradle.kts').read_text(encoding='utf-8')
        self.assertIn('\ntasks.withType<PackageAndroidArtifact>().configureEach { doFirst { System.gc() } }\n', convention)
        files = subprocess.run(['git', 'ls-files', '*/build.gradle.kts'], cwd=ROOT, capture_output=True, text=True, check=True).stdout.split()
        apps = [f for f in files if '    id("com.android.application")\n' in (ROOT / f).read_text(encoding='utf-8')]
        self.assertGreaterEqual(len(apps), 8)
        for f in apps:
            self.assertIn('    id("glassworks.android")\n', (ROOT / f).read_text(encoding='utf-8'), f)

    def test_the_failure_facts_show_how_the_daemons_collections_ended(self):
        with tempfile.TemporaryDirectory() as logs:
            pauses = [f'[{n}.0s] GC({n}) Pause Young (Normal) (G1 Evacuation Pause) 900M->300M(3072M) 9.1ms' for n in range(30)]
            gave_up = '[31.0s] Gradle worker: Retried waiting for GCLocker too often allocating 900002 words'
            (Path(logs) / 'gradle-gc-1.log').write_text('\n'.join([*pauses, gave_up]) + '\n')
            (Path(logs) / 'gradle-gc-2.log').write_text(pauses[0] + '\n')
            out = subprocess.run(['bash', str(ROOT / 'tools/ci/gradle-failure-facts.sh')], capture_output=True, text=True,
                                 env={**os.environ, 'GC_LOGS': logs}, timeout=60).stdout
        self.assertIn(gave_up, out)
        self.assertIn('gave up waiting for native code: 1 times; full collections: 0', out)
        self.assertNotIn('GC(5)', out)
        self.assertNotIn('gradle-gc-2.log', out)

    def test_app_passes_only_when_every_shard_did(self):
        """`app` is the required check: a failed or cancelled shard must fail it, whatever ran around it."""
        app = self.jobs['app']
        self.assertIn('    needs: [changes, app-tests-kiosk, app-tests-others, app-tests-vitro, vitro-parity-generated, app-apk, size]\n', app)
        self.assertIn('NEEDS: ${{ toJSON(needs) }}', app)
        self.assertNotIn('continue-on-error', app)

    def test_the_generated_parity_cases_run_whenever_vitro_tests_do(self):
        """vitro-parity-generated runs on the exact same condition as app-tests-vitro, and app-tests-vitro leaves
        the generated cases out (-PvitroParitySkip)."""
        def when(job):
            return re.search(r'^    if: (.*)$', self.jobs[job], re.M).group(1)
        self.assertEqual(when('vitro-parity-generated'), when('app-tests-vitro'))
        self.assertEqual(when('vitro-parity-coverage'), when('app-tests-vitro'))
        self.assertIn("needs.changes.result != 'success'", when('app'))
        self.assertIn('-PvitroParitySkip=s-*,x-*,t-*', self.jobs['app-tests-vitro'])

    def test_app_apk_and_the_interop_tests_never_run_without_app(self):
        """Every child job under `app` must imply `app=true` so no child can run without the required gate."""
        samples = [
            'core/src/main/java/a/B.kt', 'frames/aqara-s1-plus/android/src/main/java/a/B.kt',
            'engines/engine-vitro/src/main/java/a/B.kt', 'engines/engine-vitro/src/test/parity/corpus/x.json',
            'libs/esphome-api/src/main/kotlin/a/B.kt', 'libs/esphome-api/src/test/kotlin/a/BTest.kt',
            'libs/raop/src/main/java/a/B.kt', 'libs/urlcast/src/main/java/a/B.kt',
            'libs/avtransport/src/main/java/a/B.kt', 'engines/engine-vitro-scripts/native/src/engine.c', 'THIRD-PARTY-NOTICES.md',
            'tools/release/check-update-compat.sh', 'frames/aqara-s1-plus/tools/radio/hotspot-name/build.sh',
            'tools/vitro-parity/cards.json', 'tools/perf/test/stats-cases.json', 'CHANGELOG.md', 'frames/aqara-s1-plus/budgets.json',
            'frame-agent/x', 'tools/size/parts.json', 'tools/release/frame-abis.sh', 'frames/aqara-s1-plus/tools/radio/firmware/x.gbl',
        ]
        children = ('app_others', 'app_kiosk', 'app_vitro', 'size', 'esphome', 'raop', 'urlcast', 'avtransport', 'script_engine')
        for f in samples:
            r = running(f)
            if r & set(children):
                self.assertIn('app', r, f)
        self.assertIn('aioesphomeapi client)\n', self.jobs['app-apk'])

    def test_every_python_test_under_tools_runs_in_the_scripts_job(self):
        """A tool's tests that no job runs rot unseen: tools/vitro-refactor/test failed for weeks (PR #799's review,
        finding 5). Each directory under tools/ with a test_*.py is discovered (`-s <dir>`) or its files are named."""
        files = subprocess.run(['git', 'ls-files', 'tools/*test_*.py'], cwd=ROOT, capture_output=True, text=True,
                               check=True).stdout.split()
        scripts = self.jobs['scripts']
        discovered = set(re.findall(r'unittest discover -s (\S+)', scripts))
        # tools/perf/test/parallel.py runs every test_*.py beside it, in its two sets.
        discovered |= {p.rsplit('/', 1)[0] for p in re.findall(r'python3 (\S+/parallel\.py) --set', scripts)}
        named = set(re.findall(r'unittest (?:-v )?((?:\S+\.py ?)+)', scripts))
        named = {f for group in named for f in group.split()}
        dirs = {f.rsplit('/', 1)[0] for f in files}
        self.assertGreaterEqual(len(dirs), 9)
        for f in files:
            d = f.rsplit('/', 1)[0]
            self.assertTrue(d in discovered or f in named, f)

    def test_the_scripts_jobs_node_is_there_for_every_node_test(self):
        """Its node tests (the Manage page's script, the parity tools') run whatever changed: so does its setup-node."""
        scripts = self.jobs['scripts']
        node = scripts.split('uses: actions/setup-node@', 1)[1].split('\n      - ', 1)[0]
        self.assertNotIn('if:', node)

    def test_the_device_parity_cache_follows_the_frontend_the_fake_serves(self):
        """The fake HA (fakehome.py) serves the harness's own pin, frontend_pin.py, not Clarity's: a moved pin must
        miss the cache and be fetched before the shards start, not on every run's first page (finding 8)."""
        job = self.jobs['vitro-parity']
        key = re.search(r"(?m)^          key: vitro-parity-fake-\$\{\{ hashFiles\(([^)]*)\) \}\}$", job).group(1)
        for f in ('tools/perf/hafrontend.py', 'tools/vitro-parity/frontend_pin.py', 'tools/vitro-parity/cards.json'):
            self.assertIn(f"'{f}'", key, f)
        fake = job.split('      - name: The fake Home Assistant\n', 1)[1].split('\n      - ', 1)[0]
        self.assertIn('python3 tools/vitro-parity/frontend_pin.py\n', fake)
        # The locale-string check caches the same frontend dir and must also key on both pin files.
        loc_key = re.search(
            r"(?m)^          key: vitro-locale-frontend-\$\{\{ hashFiles\(([^)]*)\) \}\}$",
            self.jobs['scripts'],
        ).group(1)
        for f in ('tools/perf/hafrontend.py', 'tools/vitro-parity/frontend_pin.py'):
            self.assertIn(f"'{f}'", loc_key, f)

    def test_three_jobs_save_gradles_home_and_the_others_name_whose_they_read(self):
        """A home takes 0.6 to 2 GB of the repository's 10. A merge once gave every job its own again, and GitHub then
        refused every new cache (docs/ci.md, Caches)."""
        on_main = "${{ github.event_name == 'pull_request' }}"
        savers = {'app-tests-others': on_main, 'size-generic': on_main,
                  'app-tests-vitro': "${{ matrix.shard != 'engine-vitro-0' || github.event_name == 'pull_request' }}"}
        checked = set()
        for name, job in self.jobs.items():
            for step in re.split(r'^      - ', job, flags=re.M)[1:]:
                if 'uses: gradle/actions/setup-gradle@' not in step:
                    continue
                checked.add(name)
                read_only = re.findall(r'^          cache-read-only: (.*)$', step, re.M)
                self.assertEqual(read_only, [savers.get(name, 'true')], name)
                self.assertNotIn('cache-write-only', step, name)
                reads = re.findall(r'^          GRADLE_BUILD_ACTION_CACHE_KEY_JOB: (.*)$', step, re.M)
                if name in savers:
                    self.assertEqual(reads, [], name)
                else:
                    self.assertEqual(len(reads), 1, name)
                    self.assertIn(reads[0], savers, name)
            self.assertNotIn('cache: gradle', job, name)
        # Every use of the action was read above.
        self.assertEqual(checked, {name for name, job in self.jobs.items() if 'setup-gradle@' in job})
        self.assertTrue(set(savers) < checked)

    def test_ffmpeg_comes_from_the_cached_apt_packages(self):
        self.assertNotIn('apt-get -qq install -y --no-install-recommends ffmpeg', self.yml)
        for job in ('scripts', 'perf-webrtc'):
            self.assertIn('        uses: ./.github/actions/apt-install\n        with:\n          packages: ffmpeg\n',
                          self.jobs[job], job)


class EmulatorsRunOnMainAndNightly(unittest.TestCase):
    """The maintainer's call (2026-11-19, #536): emulator tests run on main, nightly and by hand, in core-emulators.yml.
    One exception, the maintainer's decision 2026-11-29: CI minutes are free; device parity on PRs (pr.yml's
    vitro-parity, behind the changes job like every PR job). The device parity run at another density
    (vitro-parity-density.yml) starts only by hand. Nothing else starts an emulator."""
    workflows = ROOT / '.github/workflows'
    yml = (workflows / 'core-emulators.yml').read_text()
    on = yml.split('\non:\n', 1)[1].split('\npermissions:\n', 1)[0]
    parts = re.split(r'^  ([a-z0-9-]+):\n', yml.split('\njobs:\n', 1)[1], flags=re.M)
    jobs = dict(zip(parts[1::2], parts[2::2]))

    def test_its_triggers_are_main_the_nightly_and_a_manual_run(self):
        self.assertEqual(re.findall(r'^  ([a-z_]+):', self.on, re.M), ['push', 'schedule', 'workflow_dispatch'])
        self.assertIn('  push:\n    branches: [main]\n', self.on)
        nightly = re.findall(r"cron: '([^']+)'", (self.workflows / 'pr.yml').read_text())
        self.assertEqual(re.findall(r"cron: '([^']+)'", self.on), nightly)

    launchers = ('android-emulator-runner', 'tools/vitro-parity/draw-ci.sh')

    def test_no_other_workflow_runs_an_emulator(self):
        for f in sorted(self.workflows.glob('*.yml')):
            if f.name not in ('core-emulators.yml', 'pr.yml', 'vitro-parity-density.yml'):
                for launcher in self.launchers:
                    self.assertNotIn(launcher, f.read_text(), f.name)

    density = (workflows / 'vitro-parity-density.yml').read_text()

    def test_the_draw_at_another_density_starts_by_hand_and_keeps_to_itself(self):
        on = self.density.split('\non:\n', 1)[1].split('\npermissions:\n', 1)[0]
        self.assertEqual(re.findall(r'^  ([a-z_]+):', on, re.M), ['workflow_dispatch'])
        self.assertNotIn(': write', self.density)
        # No stored pictures read or written, no cache entry saved, no artifact pr.yml's jobs would take for theirs.
        self.assertNotRegex(self.density, r'WEB_CACHE|web-pictures|webset|actions/cache(/save)?@')
        self.assertEqual(self.density.count('actions/cache/restore@'), 2)
        self.assertEqual(self.density.count('gradle/actions/setup-gradle@'), self.density.count('cache-read-only: true'))
        self.assertLess(self.density.index('tools/ci/draw-turn.sh'), self.density.index('tools/vitro-parity/select-ci.sh'))

    def test_the_draw_at_another_density_has_pr_ymls_steps(self):
        """Its shards set the machine up as pr.yml's do: a step changed there changes here too."""
        def steps(body):
            return re.split(r'(?m)^(?=      - )', re.sub(r'(?m)^ *#.*\n', '', body))[1:]
        own = dict(zip(*[iter(re.split(r'^  ([a-z0-9-]+):\n', self.density.split('\njobs:\n', 1)[1], flags=re.M)[1:])] * 2))
        for name, theirs, differ in (('apk', 'vitro-parity-apk', 0), ('draw', 'vitro-parity', 3)):
            known = [s.strip() for s in steps(PrYmlFollowsTheTable.jobs[theirs])]
            new = [s for s in steps(own[name]) if s.strip() not in known]
            self.assertEqual(len(new), differ, new)  # the draw, Compare and the upload

    @unittest.skipUnless(shutil.which('bash') and os.name == 'posix', 'runs the script')
    def test_the_draw_at_another_density_waits_its_turn(self):
        def turn(runs=(), full='', jobs='', gh=0):
            with tempfile.TemporaryDirectory() as tmp:
                stub = os.path.join(tmp, 'stub.bash')
                listed = '\n'.join(runs)
                with open(stub, 'w', encoding='utf-8') as f:
                    f.write(f'gh() {{ case "$*" in *status=in_progress*) echo {listed!r} ;; *status=*) ;; "pr list"*) echo {full!r} ;; *)'
                            f' echo {jobs!r} ;; esac; return {gh}; }}\n'.replace('\\n', "'$'\\n''"))
                p = subprocess.run(['bash', os.path.join(ROOT, 'tools/ci/draw-turn.sh')], capture_output=True, text=True,
                                   env={**os.environ, 'BASH_ENV': stub, 'REPO': 'o/r'})
                return p.returncode, p.stdout
        self.assertEqual(turn()[0], 0)
        self.assertEqual(turn(['1 push abc'], jobs='app')[0], 0)
        self.assertEqual(turn(['1 pull_request abc'], full='def', jobs='vitro-parity (3 of 9)')[0], 0)
        for runs, full, jobs, why in ((['7 schedule abc'], '', '', 'the nightly (run 7)'), (['7 workflow_dispatch abc'], '', '', 'a manual run (run 7)'),
                                      (['1 push x', '7 pull_request abc'], 'abc', 'app', 'a full draw (device-full) (run 7)'),
                                      (['7 pull_request abc'], '', 'vitro-parity (3 of 16)', 'a big draw (run 7)')):
            code, out = turn(runs, full, jobs)
            self.assertEqual(code, 1, why)
            self.assertIn(f'Still running: {why}.', out)
        self.assertNotEqual(turn(gh=1)[0], 0)  # it can't tell

    def test_on_pull_requests_only_device_parity_runs_an_emulator(self):
        users = [job for job, body in PrYmlFollowsTheTable.jobs.items()
                 if any(launcher in body for launcher in self.launchers)]
        self.assertEqual(users, ['vitro-parity'])
        self.assertIn('vitro_parity', changes.RULES)

    def test_a_red_main_opens_an_issue_after_every_job(self):
        report = self.jobs['report']
        needs = re.search(r'^    needs: \[(.*)\]$', report, re.M).group(1).split(', ')
        self.assertEqual(sorted(needs), sorted(j for j in self.jobs if j != 'report'))
        self.assertIn("    if: ${{ !cancelled() && github.ref == 'refs/heads/main' }}\n", report)
        self.assertIn('      issues: write\n', report)
        # A concurrency group keeps one waiting job and drops the rest, which could lose a failure (CodeRabbit, #581).
        self.assertNotIn('concurrency:', report)
        for call in ('gh issue create', "--label 'area: ci'", 'gh issue comment', 'gh issue close'):
            self.assertIn(call, report)


class DocsCarryTheTable(unittest.TestCase):
    def test_docs_ci_md_has_the_current_table(self):
        doc = (ROOT / 'docs/ci.md').read_text()
        self.assertIn(changes.table(), doc, 'run tools/ci/changes.py --table and paste it into docs/ci.md')


class Cli(unittest.TestCase):
    def test_all_prints_every_key_true(self):
        out = subprocess.run(['python3', str(ROOT / 'tools/ci/changes.py'), '--all'], check=True, capture_output=True, text=True).stdout
        self.assertEqual(out.split(), [f'{k}=true' for k in changes.RULES])


APT_INSTALL = ROOT / '.github/actions/apt-install'
spec = importlib.util.spec_from_file_location('rerun_flakes', ROOT / 'tools/ci/rerun_flakes.py')
rf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rf)

# Each fake writes its call to $LOG. FAKE_<command><n> says what the nth call does: "hang", an exit code, or nothing (it works).
APT_FAKES = {
    # Runs `timeout` for real; leaves the machine's own files alone.
    'sudo': 'case "$1" in rm | chown) exit 0 ;; esac\nexec "$@"\n',
    'apt-get': '''
case " $* " in
  *" update "*) what=update ;;
  *" --download-only "*) what=download ;;
  *" --no-download "*) what=install ;;
  *) what=unexpected ;;
esac
echo "$what $*" >> "$LOG"
n=$(grep -c "^$what " "$LOG")
do="FAKE_$what$n"
case "${!do:-}" in
  hang) sleep 30 ;;
  '') [ "$what" != download ] || touch "$HOME/.cache/apt-archives/ffmpeg_7_amd64.deb" ;;
  *) exit "${!do}" ;;
esac
''',
    'dpkg': 'echo "dpkg $*" >> "$LOG"\n',
    'dpkg-deb': 'case "$3" in Package) echo ffmpeg ;; Version) echo 7 ;; esac\n',
    'dpkg-query': 'printf 7\n',
}


@unittest.skipUnless(shutil.which('bash') and os.name == 'posix', 'runs the step\'s own script')
class ImmichPull(unittest.TestCase):
    """pr.yml's pull of Immich's images: many short tries at the registry's rate limit, one more at anything else."""
    step = re.search(r"      - name: Pull the server, Postgres and Redis\n(?:        .*\n)*?        run: \|\n((?:          .*\n)+)",
                     (ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8')).group(1)
    REFUSED = 'Error response from daemon: toomanyrequests: retry-after: 493.168µs, allowed: 44000/minute'
    GONE = 'Error response from daemon: manifest unknown'

    def pull(self, *answers):
        """Runs the step; docker fails with each of [answers] in turn, the last one again and again, or works on None."""
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            for i, a in enumerate(answers):
                (tmp / f'answer{i + 1}').write_text(f'{a}\n' if a else '')
            (tmp / 'docker').write_text('#!/usr/bin/env bash\ncd "$ANSWERS"; echo x >> calls; n=$(wc -l < calls); [ -e "answer$n" ] || n=$(ls answer* | wc -l)\n'
                                        'if [ -s "answer$n" ]; then cat "answer$n" >&2; exit 1; fi; echo Pulled\n')
            (tmp / 'sleep').write_text('#!/usr/bin/env bash\necho "$1" >> "$ANSWERS/slept"\n')
            for f in ('docker', 'sleep'):
                (tmp / f).chmod(0o755)
            p = subprocess.run(['bash', '-e', '-c', re.sub('(?m)^ {10}', '', self.step)], cwd=tmp, capture_output=True, text=True, timeout=30,
                               env=dict(os.environ, PATH=f'{tmp}:{os.environ["PATH"]}', ANSWERS=str(tmp)))
            slept = [int(x) for x in (tmp / 'slept').read_text().split()] if (tmp / 'slept').exists() else []
            return p.returncode, len((tmp / 'calls').read_text().split()), slept, p.stdout

    def test_a_pull_that_works_is_one_try(self):
        self.assertEqual(self.pull(None)[:3], (0, 1, []))

    def test_a_refused_pull_is_tried_often_with_short_uneven_waits(self):
        code, tries, slept, _ = self.pull(*[self.REFUSED] * 6, None)
        self.assertEqual((code, tries, len(slept)), (0, 7, 6))
        waits = [s for _ in range(4) for s in self.pull(self.REFUSED)[2]]
        self.assertEqual(set(waits), {5, 6, 7})

    def test_it_gives_up_after_twelve_and_the_rerun_knows_why(self):
        code, tries, _, out = self.pull(self.REFUSED)
        self.assertEqual((code, tries), (1, 12))
        self.assertIn("::error::couldn't pull Immich's images after 12 tries", out)
        spec = importlib.util.spec_from_file_location('rerun_flakes', ROOT / 'tools/ci/rerun_flakes.py')
        flakes = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(flakes)
        # As GitHub's log shows it.
        log = '##[group]Run pull\n##[endgroup]\n' + out.replace('::error::', '##[error]').replace('::warning::', '##[warning]') + '##[error]Process completed with exit code 1.\n'
        self.assertRegex(flakes.download_failure(log) or '', '^Docker: the registry refused')
        _, _, _, gone = self.pull(self.GONE)
        self.assertIsNone(flakes.download_failure(log.replace(out.replace('::error::', '##[error]').replace('::warning::', '##[warning]'), gone.replace('::error::', '##[error]'))))

    def test_anything_else_shows_after_a_second_try(self):
        code, tries, _, out = self.pull(self.GONE)
        self.assertEqual((code, tries), (1, 2))
        self.assertIn('manifest unknown', out)
        self.assertIn('after 2 tries', out)
        self.assertEqual(self.pull(self.GONE, None)[:2], (0, 2))
        self.assertEqual(self.pull(self.GONE, self.REFUSED, self.REFUSED, self.GONE)[:2], (1, 4))


class AptInstall(unittest.TestCase):
    """.github/actions/apt-install/install.sh with a fake apt-get: its order, its time limits and what it says (#3673)."""

    MIRRORS = ('http://azure.archive.ubuntu.com/ubuntu/\tpriority:1\n'
               'https://archive.ubuntu.com/ubuntu/\tpriority:2\nhttps://security.ubuntu.com/ubuntu/\tpriority:3\n')

    def install(self, cached=False, mirrors=MIRRORS, **fakes):
        """Runs install.sh. Returns (exit code, output, the commands that ran in order, how long it took)."""
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            (tmp / 'bin').mkdir()
            for name, body in APT_FAKES.items():
                (tmp / 'bin' / name).write_text('#!/usr/bin/env bash\n' + body)
                (tmp / 'bin' / name).chmod(0o755)
            archives = tmp / '.cache/apt-archives'
            archives.mkdir(parents=True)
            if cached:
                (archives / 'ffmpeg_7_amd64.deb').touch()
            log = tmp / 'log'
            log.touch()
            if mirrors is not None:
                (tmp / 'mirrors').write_text(mirrors)
            env = {**os.environ, 'PATH': f"{tmp / 'bin'}:{os.environ['PATH']}", 'HOME': str(tmp), 'LOG': str(log),
                   'PACKAGES': 'ffmpeg ninja-build', 'APT_DOWNLOAD_LIMIT': '1', 'APT_UPDATE_LIMIT': '1',
                   'APT_SECOND_DOWNLOAD_LIMIT': '1', 'APT_INSTALL_LIMIT': '1', 'APT_MIRRORS': str(tmp / 'mirrors'),
                   **{f'FAKE_{k}': v for k, v in fakes.items()}}
            start = time.monotonic()
            done = subprocess.run(['bash', str(APT_INSTALL / 'install.sh')], env=env, stdout=subprocess.PIPE,
                                  stderr=subprocess.STDOUT, text=True, timeout=25)
            self.calls = log.read_text().splitlines()
            self.mirrors = (tmp / 'mirrors').read_text() if mirrors is not None else None
            return done.returncode, done.stdout, [c.split()[0] for c in self.calls], time.monotonic() - start

    def rerun_reason(self, output):
        """What rerun_flakes.py says of the job, whose log shows `::error::` as `##[error]`."""
        return rf.download_failure('##[group]Run bash install.sh\n##[endgroup]\n' + output.replace('::error::', '##[error]')
                                   + '##[error]Process completed with exit code 1.\n')

    def test_a_complete_cache_needs_no_network(self):
        code, out, calls, _ = self.install(cached=True)
        self.assertEqual((code, calls), (0, ['install']), out)
        self.assertIn('ffmpeg_7_amd64.deb', self.calls[0])
        self.assertIn('installed from the cached files; 1 .deb files restored, 1 kept', out)

    def test_an_incomplete_cache_falls_back_to_a_download(self):
        code, out, calls, _ = self.install(cached=True, install1='100')
        self.assertEqual((code, calls), (0, ['install', 'download', 'install']), out)

    def test_without_a_cache_it_downloads_then_installs_offline(self):
        code, out, calls, _ = self.install()
        self.assertEqual((code, calls), (0, ['download', 'install']), out)
        self.assertTrue(self.calls[0].endswith(' --download-only ffmpeg ninja-build'), self.calls[0])
        self.assertNotIn('updating them', out)

    def test_a_hung_download_is_stopped_and_tried_once_more_with_new_lists(self):
        code, out, calls, took = self.install(download1='hang')
        self.assertEqual((code, calls), (0, ['download', 'update', 'download', 'install']), out)
        self.assertIn('apt-install: downloading ffmpeg ninja-build timed out after 1 s', out)
        self.assertIn('installed from updated package lists', out)
        self.assertLess(took, 15)

    def test_the_second_try_after_a_slow_one_asks_the_next_mirror(self):
        code, out, _, _ = self.install(download1='hang')
        self.assertEqual(code, 0, out)
        self.assertEqual(self.mirrors, self.MIRRORS.replace('priority:1', 'priority:4'))
        self.assertIn('the first mirror was too slow', out)
        # A mirror that answers, if only with an error, stays: apt leaves it by itself, and a version that's gone is gone on all.
        code, out, _, _ = self.install(download1='100')
        self.assertEqual((code, self.mirrors), (0, self.MIRRORS), out)
        # No list of mirrors, or one with nothing to move on to: as before.
        for mirrors in (None, 'http://archive.ubuntu.com/ubuntu/\n', 'http://archive.ubuntu.com/ubuntu/\tpriority:1\n'):
            code, out, calls, _ = self.install(download1='hang', mirrors=mirrors)
            self.assertEqual((code, calls, self.mirrors), (0, ['download', 'update', 'download', 'install'], mirrors), out)

    def test_a_hung_update_still_leaves_the_second_download(self):
        code, out, calls, _ = self.install(download1='100', update1='hang')
        self.assertEqual((code, calls), (0, ['download', 'update', 'download', 'install']), out)

    def test_a_mirror_that_hangs_every_time_fails_soon_as_a_download(self):
        code, out, calls, took = self.install(download1='hang', update1='hang', download2='hang')
        self.assertEqual((code, calls), (1, ['download', 'update', 'download']), out)
        self.assertIn('::error::apt-install: the download timed out after 1 s', out)
        self.assertLess(took, 20)
        self.assertTrue(self.rerun_reason(out).startswith('apt: a download timed out: '))

    def test_a_failed_install_fails_and_is_no_download(self):
        code, out, _, _ = self.install(install1='100', install2='100')
        self.assertEqual(code, 1, out)
        self.assertIn('::error::apt-install: the install failed with exit code 100', out)
        self.assertIsNone(self.rerun_reason(out))

    def test_dpkg_finishes_a_stopped_install_before_the_next(self):
        code, out, calls, _ = self.install(install1='hang')
        self.assertEqual((code, calls), (0, ['download', 'install', 'dpkg', 'update', 'download', 'install']), out)

    def test_each_command_says_it_starts_before_it_runs(self):
        _, out, _, _ = self.install(download1='100')
        self.assertEqual(re.findall(r'^apt-install: (.*) \(at most \d+ s\)$', out, re.M), [
            'downloading ffmpeg ninja-build', 'updating the package lists', 'downloading ffmpeg ninja-build',
            'installing ffmpeg ninja-build from updated package lists'])

    def test_a_slow_mirror_holds_a_job_for_less_than_five_minutes(self):
        script = (APT_INSTALL / 'install.sh').read_text()
        limits = [int(re.search(rf'\$\{{APT_{name}_LIMIT:-(\d+)\}}', script).group(1))
                  for name in ('DOWNLOAD', 'UPDATE', 'SECOND_DOWNLOAD')]
        self.assertLess(sum(limits) + 10 * len(limits), 301)

    def test_the_action_runs_this_script(self):
        self.assertIn('run: bash "$GITHUB_ACTION_PATH/install.sh"\n', (APT_INSTALL / 'action.yml').read_text())


if __name__ == '__main__':
    unittest.main()
