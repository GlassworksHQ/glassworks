"""tools/vitro-parity/u2e31_fallback.py's download (#2907): https only, GitHub's release redirect followed by hand, at
most five hops, each https. A fake connection stands in for the network. And its Noto faces (#3086, #3144): pinned to
an AOSP tag, base64 as Gitiles serves it, refused unless its sha256 is the pinned one."""
import base64
import hashlib
import os
import tempfile
import sys
import unittest
from unittest.mock import patch

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import u2e31_fallback as F  # noqa: E402


class FakeResponse:
    def __init__(self, status, location=None, body=b''):
        self.status, self._location, self._body = status, location, body

    def getheader(self, name):
        return self._location if name == 'Location' else None

    def read(self):
        return self._body


class FakeNet:
    """Answers https://host/path from a table and records each request; anything else is a 404."""

    def __init__(self, routes):
        self.routes, self.requests = routes, []

    def connect(self, host, port, timeout):
        net = self

        class Connection:
            def request(self, method, path, headers):
                net.requests.append((host, port, method, path))
                self.key = f'https://{host}{path}'

            def getresponse(self):
                return net.routes.get(self.key, FakeResponse(404))

            def close(self):
                pass

        return Connection()


class FetchTest(unittest.TestCase):
    def test_follows_github_redirect_to_storage(self):
        net = FakeNet({
            'https://github.com/a.zip': FakeResponse(302, 'https://objects.example/a.zip?sig=1'),
            'https://objects.example/a.zip?sig=1': FakeResponse(200, body=b'zip'),
        })
        self.assertEqual(F.fetch('https://github.com/a.zip', connect=net.connect), b'zip')
        self.assertEqual([r[0] for r in net.requests], ['github.com', 'objects.example'])
        self.assertTrue(all(r[1] == 443 and r[2] == 'GET' for r in net.requests))

    def test_relative_location_stays_on_https(self):
        net = FakeNet({
            'https://github.com/a.zip': FakeResponse(301, '/b.zip'),
            'https://github.com/b.zip': FakeResponse(200, body=b'b'),
        })
        self.assertEqual(F.fetch('https://github.com/a.zip', connect=net.connect), b'b')

    def test_refuses_an_http_location(self):
        net = FakeNet({'https://github.com/a.zip': FakeResponse(302, 'http://objects.example/a.zip')})
        with self.assertRaisesRegex(F.DownloadError, 'only https'):
            F.fetch('https://github.com/a.zip', connect=net.connect)
        self.assertEqual(len(net.requests), 1, 'the http hop is never requested')

    def test_refuses_an_http_url(self):
        net = FakeNet({})
        with self.assertRaisesRegex(F.DownloadError, 'only https'):
            F.fetch('http://github.com/a.zip', connect=net.connect)
        self.assertEqual(net.requests, [])

    def test_five_redirects_are_followed(self):
        routes = {f'https://h/{i}': FakeResponse(302, f'https://h/{i + 1}') for i in range(F.MAX_REDIRECTS)}
        routes[f'https://h/{F.MAX_REDIRECTS}'] = FakeResponse(200, body=b'ok')
        self.assertEqual(F.fetch('https://h/0', connect=FakeNet(routes).connect), b'ok')

    def test_refuses_more_than_five_redirects(self):
        routes = {f'https://h/{i}': FakeResponse(302, f'https://h/{i + 1}') for i in range(F.MAX_REDIRECTS + 1)}
        net = FakeNet(routes)
        with self.assertRaisesRegex(F.DownloadError, f'more than {F.MAX_REDIRECTS} redirects'):
            F.fetch('https://h/0', connect=net.connect)
        self.assertEqual(len(net.requests), F.MAX_REDIRECTS + 1)

    def test_refuses_a_redirect_without_location_and_a_failed_status(self):
        with self.assertRaisesRegex(F.DownloadError, 'without a Location'):
            F.fetch('https://h/a', connect=FakeNet({'https://h/a': FakeResponse(302)}).connect)
        with self.assertRaisesRegex(F.DownloadError, 'HTTP 404'):
            F.fetch('https://h/missing', connect=FakeNet({}).connect)

    def test_the_pinned_url_is_https(self):
        self.assertTrue(F.ROBOTO_URL.startswith('https://'))
        self.assertRegex(F.ROBOTO_SHA256, r'^[0-9a-f]{64}$')


class NotoTest(unittest.TestCase):
    def test_the_pinned_faces_are_https_at_an_android_10_tag(self):
        for script in ('Hebrew', 'Thai'):
            self.assertEqual(sorted(F.NOTO_SHA256[script]), ['Bold', 'Regular'])
            for style, digest in F.NOTO_SHA256[script].items():
                url = F.NOTO_URL.format(script=script, style=style)
                self.assertTrue(url.startswith('https://android.googlesource.com/'), url)
                self.assertIn('/refs/tags/android-10.0.0_', url)
                self.assertTrue(url.endswith(f'NotoSans{script}-{style}.ttf?format=TEXT'), url)
                self.assertRegex(digest, r'^[0-9a-f]{64}$')

    def test_installs_both_thai_faces_and_reuses_verified_copies(self):
        with tempfile.TemporaryDirectory() as out:
            os.makedirs(os.path.join(out, 'fonts'))
            pins = {style: hashlib.sha256(style.encode()).hexdigest() for style in ('Regular', 'Bold')}
            with patch.dict(F.NOTO_SHA256, {'Thai': pins}):
                for style in pins:
                    F.install_noto('Thai', style, out, get=lambda url, data=style.encode(): base64.b64encode(data))
                    F.install_noto('Thai', style, out, get=self.fail)
                    with open(os.path.join(out, 'fonts', f'NotoSansThai-{style}.ttf'), 'rb') as f:
                        self.assertEqual(f.read(), style.encode())

    def test_two_installers_can_publish_the_same_font_concurrently(self):
        with tempfile.TemporaryDirectory() as out:
            fonts = os.path.join(out, 'fonts')
            os.mkdir(fonts)
            data = b'complete Thai font'
            pins = {'Regular': hashlib.sha256(data).hexdigest()}
            sources = []
            replace = os.replace

            def install():
                F.install_noto('Thai', 'Regular', out, get=lambda url: base64.b64encode(data))

            def publish(src, dest):
                # Pause the first installer just before its rename. The second sees the same cache miss.
                sources.append(src)
                if len(sources) == 1:
                    install()
                replace(src, dest)

            with patch.dict(F.NOTO_SHA256, {'Thai': pins}), patch.object(F.os, 'replace', publish):
                install()
            self.assertEqual(len(set(sources)), 2)
            self.assertEqual(os.listdir(fonts), ['NotoSansThai-Regular.ttf'])
            with open(os.path.join(fonts, 'NotoSansThai-Regular.ttf'), 'rb') as font:
                self.assertEqual(font.read(), data)

    def test_failed_font_sync_or_rename_leaves_only_the_previous_copy(self):
        with tempfile.TemporaryDirectory() as out:
            fonts = os.path.join(out, 'fonts')
            os.mkdir(fonts)
            name = 'NotoSansThai-Bold.ttf'
            pins = {'Bold': hashlib.sha256(b'new').hexdigest()}
            for operation in ('fsync', 'replace'):
                with self.subTest(operation=operation), patch.dict(F.NOTO_SHA256, {'Thai': pins}):
                    with open(os.path.join(fonts, name), 'wb') as font:
                        font.write(b'previous')
                    with patch.object(F.os, operation, side_effect=OSError('disk error')):
                        with self.assertRaisesRegex(OSError, 'disk error'):
                            F.install_noto('Thai', 'Bold', out, get=lambda url: base64.b64encode(b'new'))
                    self.assertEqual(os.listdir(fonts), [name])
                    with open(os.path.join(fonts, name), 'rb') as font:
                        self.assertEqual(font.read(), b'previous')

    def test_a_download_whose_sha256_differs_stops_the_build(self):
        with tempfile.TemporaryDirectory() as out:
            os.makedirs(os.path.join(out, 'fonts'))
            with self.assertRaises(SystemExit) as stop:
                F.install_noto('Hebrew', 'Regular', out, get=lambda url: base64.b64encode(b'not the font'))
            self.assertIn('sha256', str(stop.exception))
            self.assertIn(F.NOTO_SHA256['Hebrew']['Regular'], str(stop.exception))

    def test_an_answer_that_is_not_base64_stops_the_build(self):
        with tempfile.TemporaryDirectory() as out:
            os.makedirs(os.path.join(out, 'fonts'))
            with self.assertRaisesRegex(SystemExit, 'downloading Noto Sans Hebrew Bold'):
                F.install_noto('Hebrew', 'Bold', out, get=lambda url: b'<html>not base64!</html>')

    def test_a_cached_copy_that_differs_is_downloaded_again(self):
        with tempfile.TemporaryDirectory() as out:
            os.makedirs(os.path.join(out, 'fonts'))
            with open(os.path.join(out, 'fonts', 'NotoSansHebrew-Regular.ttf'), 'wb') as f:
                f.write(b'stale')
            asked = []

            def get(url):
                asked.append(url)
                return base64.b64encode(b'still wrong')
            with self.assertRaises(SystemExit):
                F.install_noto('Hebrew', 'Regular', out, get=get)
            self.assertEqual(asked, [F.NOTO_URL.format(script='Hebrew', style='Regular')])


if __name__ == '__main__':
    unittest.main()
