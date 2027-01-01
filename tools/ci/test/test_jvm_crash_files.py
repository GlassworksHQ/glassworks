"""tools/ci/jvm_crash_files.py and .github/actions/jvm-crash-files: sanitize, log, and upload JVM crash files (#5708)."""
import contextlib
import importlib.util
import io
import os
import re
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('jvm_crash_files', ROOT / 'tools/ci/jvm_crash_files.py')
jcf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(jcf)


SAMPLE_HS_ERR = """\
#
# A fatal error has been detected by the Java Runtime Environment:
#
#  SIGSEGV (0xb) at pc=0x00007432316f8dec, pid=889547, tid=889548
#
# JRE version: OpenJDK Runtime Environment (21.0.6+7) (build 21.0.6+7-LTS)
# Java VM: OpenJDK 64-Bit Server VM (21.0.6+7-LTS, mixed mode, sharing, tiered, g1 gc, linux-amd64)
# Problematic frame:
# V  [libjvm.so+0xef8dec]  Unsafe_PutLong+0x12c
#
# If you would like to submit a bug report, please visit:
#   https://github.com/adoptium/adoptium-support/issues
#

---------------  S U M M A R Y ------------

Command Line: -Xmx2g -Dfile.encoding=UTF-8 worker.org.gradle.process.internal.worker.GradleWorkerMain 'Gradle Test Executor 3'

Host: AMD EPYC 7763, 4 cores, 15G, Ubuntu 24.04.2 LTS
Time: Thu Dec 31 06:01:10 2026 UTC elapsed time: 142.3 seconds

---------------  T H R E A D  ---------------

Current thread (0x000074322c018e30):  JavaThread "Test worker" [_thread_in_vm, id=889548]

Stack: [0x0000743230300000,0x0000743230400000],  sp=0x00007432303fc970
Native frames: (J=compiled Java code, j=interpreted, Vv=VM code, C=native code)
V  [libjvm.so+0xef8dec]  Unsafe_PutLong+0x12c
j  dev.glassworks.update.UpdateRouteTest.example()V+12
v  ~StubRoutines::call_stub
V  [libjvm.so+0x83ab82]  JavaCalls::call_helper+0x302
V  [libjvm.so+0xcd8fbc]  invoke+0x74c
V  [libjvm.so+0x915a64]  JVM_InvokeMethod+0x144
j  org.junit.runners.model.FrameworkMethod.invokeExplosively()Ljava/lang/Object;+15
j  org.junit.internal.runners.statements.InvokeMethod.evaluate()V+12
j  org.junit.runners.ParentRunner.runLeaf()V+17
j  org.junit.runners.BlockJUnit4ClassRunner.runChild()V+31
j  org.junit.runners.ParentRunner.runChildren()V+24
j  org.junit.runners.ParentRunner.run()V+19
j  org.gradle.api.internal.tasks.testing.junit.JUnitTestClassExecutor.runTestClass()V+45
j  org.gradle.api.internal.tasks.testing.junit.JUnitTestClassExecutor.execute()V+12

---------------  P R O C E S S  ---------------

VM Arguments:
jvm_args: -Xmx2g -Dfile.encoding=UTF-8
java_command: worker.org.gradle.process.internal.worker.GradleWorkerMain 'Gradle Test Executor 3'

Logging:
Log output configuration:
 #0: stdout all=warning uptime,level,tags

Environment Variables:
PATH=/usr/local/sbin:/usr/local/bin:/usr/bin
GITHUB_TOKEN=ghs_SAMPLE_SECRET_TOKEN_DO_NOT_LEAK_11111
GH_TOKEN=ghp_SECOND_SECRET_TOKEN_22222
ACTIONS_RUNTIME_TOKEN=eyJhbGciOiJSUzI1NiJ9.SAMPLE_SECRET_JWT_33333
MULTILINE_PRIVATE_KEY=-----BEGIN PRIVATE KEY-----
MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC

SECRET_AFTER_BLANK_LINE_44444
-----END PRIVATE KEY-----
STRIPS_TOKEN=ghs_FIFTH_SECRET_55555

Active Locale:
LC_ALL=C.UTF-8

Signal Handlers:
   SIGSEGV: crash_handler in libjvm.so

---------------  S Y S T E M  ---------------

OS:
DISTRIB_ID=Ubuntu
DISTRIB_RELEASE=24.04
"""

SECRETS = (
    'ghs_SAMPLE_SECRET_TOKEN_DO_NOT_LEAK_11111',
    'ghp_SECOND_SECRET_TOKEN_22222',
    'SAMPLE_SECRET_JWT_33333',
    'MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC',
    'SECRET_AFTER_BLANK_LINE_44444',
    'ghs_FIFTH_SECRET_55555',
    'GITHUB_TOKEN',
    'ACTIONS_RUNTIME_TOKEN',
    'MULTILINE_PRIVATE_KEY',
    'STRIPS_TOKEN',
)


class StripEnvironmentVariables(unittest.TestCase):
    def test_strips_all_tokens_including_after_blank_lines_and_keeps_surrounding_sections(self):
        stripped = jcf.strip_environment_variables(SAMPLE_HS_ERR)
        for secret in SECRETS:
            self.assertNotIn(secret, stripped, secret)
        self.assertIn('Environment Variables:\n[stripped]\n\nActive Locale:\nLC_ALL=C.UTF-8', stripped)
        self.assertIn('Problematic frame:', stripped)
        self.assertIn('Gradle Test Executor 3', stripped)
        self.assertIn('Signal Handlers:', stripped)
        self.assertIn('DISTRIB_ID=Ubuntu', stripped)

    def test_fails_closed_when_truncated_inside_environment_variables(self):
        truncated = (
            '# A fatal error\n'
            'Environment Variables:\n'
            'GITHUB_TOKEN=ghs_TRUNCATED_SECRET_99999\n'
            'MORE_SECRET=abc123\n'
        )
        stripped = jcf.strip_environment_variables(truncated)
        self.assertNotIn('ghs_TRUNCATED_SECRET_99999', stripped)
        self.assertNotIn('MORE_SECRET', stripped)
        self.assertIn('[stripped]', stripped)

    def test_strips_multiple_environment_variable_sections(self):
        repeated = (
            'Environment Variables:\n'
            'TOKEN_A=secret_aaa\n\n'
            'Signal Handlers:\n'
            '   SIGSEGV: handler\n'
            'Environment Variables:\n'
            'TOKEN_B=secret_bbb\n\n'
            '---------------  S Y S T E M  ---------------\n'
            'OS:\nLinux\n'
        )
        stripped = jcf.strip_environment_variables(repeated)
        self.assertNotIn('secret_aaa', stripped)
        self.assertNotIn('secret_bbb', stripped)
        self.assertIn('Signal Handlers:', stripped)
        self.assertIn('Linux', stripped)

    def test_short_crash_file_strips_before_log_and_upload(self):
        """Even if Environment Variables starts within the first 40 lines, neither stdout nor the staged file leaks it."""
        short = (
            '# A fatal error\n'
            '#  SIGABRT (0x6) pid=42\n'
            'Environment Variables:\n'
            'GITHUB_TOKEN=ghs_EARLY_LINE_SECRET_77777\n\n'
            'Active Locale:\n'
            'LC_ALL=C.UTF-8\n'
        )
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ws = root / 'ws'
            out = root / 'out'
            (ws / 'frames/aqara-s1-plus/android').mkdir(parents=True)
            (ws / 'frames/aqara-s1-plus/android/hs_err_pid42.log').write_text(short, encoding='utf-8')
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = jcf.main(['--workspace', str(ws), '--tmp', '', '--out', str(out), '--head-lines', '40'])
            self.assertEqual(rc, 0)
            log_out = buf.getvalue()
            uploaded = (out / 'frames/aqara-s1-plus/android/hs_err_pid42.log').read_text(encoding='utf-8')
            for text in (log_out, uploaded):
                self.assertNotIn('ghs_EARLY_LINE_SECRET_77777', text)
                self.assertNotIn('GITHUB_TOKEN', text)
                self.assertIn('[stripped]', text)
                self.assertIn('Active Locale:', text)


class CollectAndSummarize(unittest.TestCase):
    def test_collects_module_crash_replay_tmp_and_last_class_without_leaking_secrets(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ws = root / 'ws'
            tmp = root / 'tmp'
            out = root / 'out'
            gh_out = root / 'github_output.txt'
            (ws / 'frames/aqara-s1-plus/android').mkdir(parents=True)
            (ws / 'engines/engine-vitro/build/test-hang-watch').mkdir(parents=True)
            tmp.mkdir()

            (ws / 'frames/aqara-s1-plus/android/hs_err_pid101.log').write_text(SAMPLE_HS_ERR, encoding='utf-8')
            (ws / 'frames/aqara-s1-plus/android/replay_pid101.log').write_text('version 1\ncompile Foo bar ()V\n', encoding='utf-8')
            (tmp / 'hs_err_pid202.log').write_text(SAMPLE_HS_ERR, encoding='utf-8')
            (ws / 'engines/engine-vitro/build/test-hang-watch/testDebugUnitTest-last-class.txt').write_text(
                ':engine-vitro:testDebugUnitTest: last test class started: dev.glassworks.engine.vitro.TileCardTest\n',
                encoding='utf-8',
            )

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = jcf.main([
                    '--workspace', str(ws),
                    '--tmp', str(tmp),
                    '--out', str(out),
                    '--head-lines', '40',
                    '--github-output', str(gh_out),
                ])

            self.assertEqual(rc, 0)
            stdout = buf.getvalue()
            self.assertEqual(gh_out.read_text(encoding='utf-8').strip(), 'has_files=true')
            self.assertIn('=== Last test class started ===', stdout)
            self.assertIn(':engine-vitro:testDebugUnitTest: last test class started: dev.glassworks.engine.vitro.TileCardTest', stdout)
            self.assertIn('=== frames/aqara-s1-plus/android/hs_err_pid101.log (first 40 of', stdout)
            self.assertIn('=== tmp/hs_err_pid202.log (first 40 of', stdout)
            self.assertIn('=== frames/aqara-s1-plus/android/replay_pid101.log (JIT replay file staged for upload) ===', stdout)
            # Line 41+ must not be printed to stdout.
            self.assertNotIn('JUnitTestClassExecutor.execute', stdout)

            # Verify staged files exist and hold no secrets.
            staged_files = sorted(p.relative_to(out).as_posix() for p in out.rglob('*') if p.is_file())
            self.assertEqual(staged_files, [
                'frames/aqara-s1-plus/android/hs_err_pid101.log',
                'frames/aqara-s1-plus/android/replay_pid101.log',
                'tmp/hs_err_pid202.log',
            ])
            for rel in staged_files:
                content = (out / rel).read_text(encoding='utf-8')
                for secret in SECRETS:
                    self.assertNotIn(secret, content, (rel, secret))
            for secret in SECRETS:
                self.assertNotIn(secret, stdout, secret)

    def test_no_crash_files_writes_has_files_false_and_exits_zero(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ws = root / 'ws'
            out = root / 'out'
            gh_out = root / 'github_output.txt'
            ws.mkdir()

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = jcf.main([
                    '--workspace', str(ws),
                    '--tmp', '',
                    '--out', str(out),
                    '--github-output', str(gh_out),
                ])

            self.assertEqual(rc, 0)
            self.assertEqual(gh_out.read_text(encoding='utf-8').strip(), 'has_files=false')
            self.assertFalse(out.exists())
            self.assertIn('No JVM crash files', buf.getvalue())

    @unittest.skipUnless(os.name == 'posix', 'symlink test')
    def test_ignores_symlinks_named_as_crash_files(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ws = root / 'ws'
            out = root / 'out'
            ws.mkdir()
            secret_file = root / 'secret.txt'
            secret_file.write_text('TOP_SECRET_SYMLINK_TARGET\n', encoding='utf-8')
            (ws / 'hs_err_pid999.log').symlink_to(secret_file)

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = jcf.main(['--workspace', str(ws), '--tmp', '', '--out', str(out)])

            self.assertEqual(rc, 0)
            self.assertNotIn('TOP_SECRET_SYMLINK_TARGET', buf.getvalue())
            self.assertFalse(out.exists())


class WorkflowWiring(unittest.TestCase):
    pr_yml = (ROOT / '.github/workflows/pr.yml').read_text(encoding='utf-8')
    action_yml = (ROOT / '.github/actions/jvm-crash-files/action.yml').read_text(encoding='utf-8')
    parts = re.split(r'^  ([a-z0-9-]+):\n', pr_yml.split('\njobs:\n', 1)[1], flags=re.M)
    jobs = dict(zip(parts[1::2], parts[2::2]))

    def test_every_gradle_unit_test_job_collects_crash_files_on_failure_with_unique_names(self):
        unit_test_re = re.compile(r'\./gradlew\b(?:[^\n]|\\\n)*(?:\btest\b|testDebugUnitTest|testPlayUnitTest|\$\{tasks\[@\]\})')
        test_jobs = [name for name, body in self.jobs.items() if unit_test_re.search(body)]
        self.assertGreaterEqual(len(test_jobs), 11, test_jobs)
        for must_have in ('app-tests-kiosk', 'app-tests-others', 'app-tests-vitro', 'vitro-parity-generated', 'app-apk', 'wake-word'):
            self.assertIn(must_have, test_jobs)

        artifact_names = []
        for name in test_jobs:
            body = self.jobs[name]
            step = re.search(
                r'      - name: JVM crash files\n'
                r'        if: failure\(\)\n'
                r'        uses: \./\.github/actions/jvm-crash-files\n'
                r'        with:\n'
                r'          name: ([^\n]+)\n',
                body,
            )
            self.assertIsNotNone(step, f'{name} is missing the JVM crash files failure step')
            artifact = step.group(1)
            self.assertFalse(artifact.startswith('vitro-parity-'), f'{name}: artifact {artifact} would match vitro-parity-* downloads')
            if '    strategy:\n' in body and '      matrix:\n' in body:
                self.assertIn('${{ matrix.', artifact, f'{name}: matrix job artifact name must include matrix key')
            artifact_names.append(artifact)
            # Must never wrap the test step with continue-on-error.
            self.assertLess(body.index('uses: ./.github/actions/jvm-crash-files'),
                            body.index("Forget Gradle's dependency metadata after a failure"), name)

        self.assertEqual(len(artifact_names), len(set(artifact_names)), f'duplicate artifact names: {artifact_names}')

    def test_composite_action_runs_inner_steps_on_failure_and_uploads_only_sanitized_dir(self):
        self.assertIn('if: failure()\n', self.action_yml)
        self.assertIn("if: failure() && steps.collect.outcome == 'success' && steps.collect.outputs.has_files == 'true'\n",
                      self.action_yml)
        self.assertIn('path: ${{ runner.temp }}/jvm-crash\n', self.action_yml)
        self.assertRegex(self.action_yml, r'uses: actions/upload-artifact@[0-9a-f]{40}\b')
        self.assertIn("default: '7'\n", self.action_yml)
        self.assertIn('retention-days: ${{ inputs.retention-days }}\n', self.action_yml)

    def test_build_gradle_reuses_test_hang_watch_without_a_second_listener(self):
        gradle = (ROOT / 'build.gradle.kts').read_text(encoding='utf-8')
        # Only TestProcessGuard and TestHangWatch are registered as TestListeners.
        listeners = re.findall(r'addTestListener\(([^)]+)\)', gradle)
        self.assertEqual(listeners, ['guard', 'watch'])
        self.assertIn('test-hang-watch/$name-last-class.txt', gradle)
        self.assertIn('last test class started:', gradle)


if __name__ == '__main__':
    unittest.main()
