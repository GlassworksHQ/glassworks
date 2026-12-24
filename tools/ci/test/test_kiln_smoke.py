"""tools/ci/kiln_smoke.py: post-deploy live check for Kiln manifest assets and release APKs."""
import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('kiln_smoke', ROOT / 'tools/ci/kiln_smoke.py')
ks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ks)

SHA = 'a' * 64


def write_frame(root, fid, status, installer):
    d = root / fid / 'design'
    d.mkdir(parents=True)
    (d / 'frame.json').write_text(json.dumps({'id': fid, 'status': status}))
    (d / 'installer.json').write_text(json.dumps(installer))


class CollectExpectations(unittest.TestCase):
    def test_real_repo_collects_shipped_wizard_and_device_frames(self):
        manifest_assets, releases = ks.collect_expectations()
        self.assertIn('xl-rc', manifest_assets)
        self.assertIn('uboot', manifest_assets)
        self.assertIn('mirror-bootanimation', manifest_assets)
        for mirror_in_place in (
            'mirror-stock-probe-apk',
            'mirror-stock-probe-fiemap',
            'mirror-stock-probe-cert',
            'mirror-bootanimation-compact',
        ):
            self.assertIn(mirror_in_place, manifest_assets)
        for s1_root in ('rc', 'frame-sh', 'agent-sh', 'netwatch-sh', 'bundle-pub', 'verify', 'otbr-agent', 'ot-ctl'):
            self.assertIn(s1_root, manifest_assets)
        for xl_rro in ('xl-rro-hotspot-name', 'xl-rro-boot-strings'):
            self.assertIn(xl_rro, manifest_assets)
        self.assertIn('mirror11-rro-hotspot-name', manifest_assets)
        self.assertTrue(all(' ' not in name for name in manifest_assets), sorted(manifest_assets))
        # Dynamic APKs are checked via release routes, never required in manifest.json
        self.assertNotIn('xl-apk', manifest_assets)
        self.assertNotIn('kiosk-apk', manifest_assets)
        self.assertNotIn('mirror11-apk', manifest_assets)
        # Image-worker downloads (e.g. glass-panes-system) live on Refract's allowlist, not manifest.json
        self.assertNotIn('glass-panes-system', manifest_assets)
        lines = {(fid, line, abi) for fid, line, abi in releases}
        self.assertIn(('shelly-wall-display-xl', 'shelly-wall-display-xl', None), lines)
        self.assertIn(('aqara-s1-plus', 'aqara-s1-plus', None), lines)
        self.assertIn(('lululemon-mirror-1.1', 'generic-android', 'arm64-v8a'), lines)
        self.assertIn(('lululemon-mirror', 'generic-android-legacy', 'arm64-v8a'), lines)
        self.assertIn(('generic-android', 'generic-android', 'arm64-v8a'), lines)

    def test_unshipped_frames_are_skipped(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            write_frame(p, 'planned-one', 'planned', {
                'apk': {'line': 'planned-one', 'asset': 'planned-apk'},
                'flows': {'install': {'steps': [{'id': 'a', 'downloads': ['planned-blob', 'planned-apk']}]}},
            })
            manifest_assets, releases = ks.collect_expectations(p)
            self.assertEqual(manifest_assets, {})
            self.assertEqual(releases, [])


class CheckOnce(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.frames = Path(self.tmp.name)
        write_frame(self.frames, 'demo-xl', 'beta', {
            'apk': {'line': 'demo-xl', 'asset': 'demo-apk'},
            'flows': {'install': {'steps': [{'id': 'a', 'downloads': ['magisk', 'demo-apk']}]}},
        })
        write_frame(self.frames, 'demo-dev', 'stable', {
            'device': {
                'assets': {'boot': 'dev-boot'},
                'apk': {'line': 'demo-generic', 'abi': 'arm64-v8a'},
            },
        })

    def tearDown(self):
        self.tmp.cleanup()

    def _ok_fetch(self, url):
        if url.endswith('/assets/manifest.json'):
            return {'assets': [
                {'name': 'magisk', 'sha256': SHA, 'size': 10},
                {'name': 'dev-boot', 'sha256': SHA, 'size': 20},
            ]}
        if url.endswith('/api/release/demo-xl/latest'):
            return {'release': {
                'tag': 'demo-xl-v1.0.0', 'version': '1.0.0',
                'assets': ['glassworks-demo-xl-arm64-v8a-1.0.0.apk'],
                'digests': {'glassworks-demo-xl-arm64-v8a-1.0.0.apk': SHA},
            }}
        if url.endswith('/api/release/demo-generic/latest'):
            return {'release': {
                'tag': 'demo-generic-v2.0.0', 'version': '2.0.0',
                'assets': ['glassworks-demo-generic-arm64-v8a-2.0.0.apk', 'glassworks-demo-generic-armeabi-v7a-2.0.0.apk'],
                'digests': {'glassworks-demo-generic-arm64-v8a-2.0.0.apk': SHA},
            }}
        raise AssertionError(f'unexpected url {url}')

    def test_passes_when_manifest_releases_and_refract_are_live(self):
        seen_heads = []
        problems = ks.check_once(
            'https://kiln.example', 'https://refract.example',
            frames_dir=self.frames,
            fetch_json=self._ok_fetch,
            head_status=lambda u: (seen_heads.append(u), 200)[1],
        )
        self.assertEqual(problems, [])
        self.assertEqual(seen_heads, [
            'https://refract.example/glassworks/demo-generic-v2.0.0/glassworks-demo-generic-arm64-v8a-2.0.0.apk',
            'https://refract.example/glassworks/demo-xl-v1.0.0/glassworks-demo-xl-arm64-v8a-1.0.0.apk',
        ])

    def test_reports_missing_manifest_asset(self):
        def fetch(url):
            d = self._ok_fetch(url)
            if url.endswith('/assets/manifest.json'):
                d['assets'] = [a for a in d['assets'] if a['name'] != 'magisk']
            return d
        problems = ks.check_once('https://kiln.example', 'https://refract.example',
                                 frames_dir=self.frames, fetch_json=fetch, head_status=lambda _: 200)
        self.assertTrue(any('missing magisk' in p for p in problems), problems)

    def test_reports_missing_staged_asset_from_stage_assets_mjs(self):
        stage_file = self.frames / 'stage-assets.mjs'
        stage_file.write_text(
            "const assets = [\n"
            "  { name: 'magisk', file: 'm' },\n"
            "  { name: 'dev-boot', file: 'b' },\n"
            "  { name: 'mirror-stock-probe-apk', file: 'p' },\n"
            "  { name: 'demo-apk', file: 'a' },\n"
            "];\n"
        )
        problems = ks.check_once(
            'https://kiln.example', 'https://refract.example',
            frames_dir=self.frames, stage_assets_path=stage_file,
            fetch_json=self._ok_fetch, head_status=lambda _: 200,
        )
        self.assertEqual(problems, ['manifest.json is missing mirror-stock-probe-apk (needed by stage-assets.mjs)'])

    def test_reports_missing_digest_and_refract_404(self):
        def fetch(url):
            d = self._ok_fetch(url)
            if url.endswith('/api/release/demo-xl/latest'):
                d['release']['digests'] = {}
            return d
        problems = ks.check_once(
            'https://kiln.example', 'https://refract.example',
            frames_dir=self.frames, fetch_json=fetch,
            head_status=lambda u: 404 if 'demo-generic' in u else 200,
        )
        self.assertTrue(any('no valid SHA-256 digest' in p for p in problems), problems)
        self.assertTrue(any('HTTP 404' in p for p in problems), problems)

    def test_wizard_frame_with_abi_picks_matching_apk_from_multi_abi_release(self):
        write_frame(self.frames, 'demo-mirror11', 'alpha', {
            'apk': {'line': 'demo-generic', 'abi': 'arm64-v8a', 'asset': 'demo-m11-apk'},
            'flows': {'install': {'steps': [{'id': 'a', 'downloads': ['magisk', 'demo-m11-apk']}]}},
        })
        problems = ks.check_once(
            'https://kiln.example', 'https://refract.example',
            frames_dir=self.frames, fetch_json=self._ok_fetch, head_status=lambda _: 200,
        )
        self.assertEqual(problems, [])


if __name__ == '__main__':
    unittest.main()
