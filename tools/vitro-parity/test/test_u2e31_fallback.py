"""tools/vitro-parity/u2e31_fallback.py's download (#2907): https only, GitHub's release redirect followed by hand, at
most five hops, each https. A fake connection stands in for the network. And its Noto faces (#3086, #3144): pinned to
an AOSP tag, base64 as Gitiles serves it, refused unless its sha256 is the pinned one."""
import base64
import hashlib
import http.client
import os
import sys
import tempfile
import time
import unittest
from unittest.mock import call, patch

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import u2e31_fallback as F  # noqa: E402


class FakeResponse:
    def __init__(self, status, location=None, body=b''):
        self.status, self._location, self._body = status, location, body

    def getheader(self, name):
        return self._location if name == 'Location' else None

    def read(self):
        if isinstance(self._body, Exception):
            raise self._body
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
                reply = net.routes.get(self.key, FakeResponse(404))
                if isinstance(reply, list):
                    reply = reply.pop(0)
                if isinstance(reply, Exception):
                    raise reply
                return reply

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

    @patch.object(F, 'time', spec=time)
    def test_gitiles_recovers_after_two_unavailable_responses(self, clock):
        for script in ('Hebrew', 'Thai'):
            with self.subTest(script=script), tempfile.TemporaryDirectory() as out:
                os.mkdir(os.path.join(out, 'fonts'))
                clock.sleep.reset_mock()
                url = F.NOTO_URL.format(script=script, style='Bold')
                data = script.encode()
                net = FakeNet({url: [FakeResponse(503), FakeResponse(503),
                                     FakeResponse(200, body=base64.b64encode(data))]})
                with patch.dict(F.NOTO_SHA256[script], {'Bold': hashlib.sha256(data).hexdigest()}):
                    F.install_noto(script, 'Bold', out, get=lambda target: F.fetch(target, connect=net.connect))
                    F.install_noto(script, 'Bold', out, get=self.fail)
                self.assertEqual(len(net.requests), 3)
                # A fake HA logger can sleep while the download is in progress.
                time.sleep(0)
                self.assertEqual(clock.sleep.call_args_list, [call(2), call(4)])

    @patch.object(F, 'time', spec=time)
    def test_timeout_and_reset_share_the_retry_budget_with_server_errors(self, clock):
        url = 'https://h/font'
        net = FakeNet({
            url: [TimeoutError(), FakeResponse(302, '/asset')],
            'https://h/asset': [ConnectionResetError(), FakeResponse(502), FakeResponse(503)],
        })
        with self.assertRaisesRegex(F.DownloadError, 'HTTP 503'):
            F.fetch(url, connect=net.connect)
        self.assertEqual(len(net.requests), 5)
        self.assertEqual(clock.sleep.call_args_list, [call(2), call(4), call(8)])

    @patch.object(F, 'time', spec=time)
    def test_connection_errors_retry_on_a_fresh_connection(self, clock):
        url = 'https://h/font'
        net = FakeNet({url: [ConnectionRefusedError(), BrokenPipeError(),
                             FakeResponse(200, body=ConnectionAbortedError()), FakeResponse(200, body=b'complete')]})
        self.assertEqual(F.fetch(url, connect=net.connect), b'complete')
        self.assertEqual(len(net.requests), 4)
        self.assertEqual(clock.sleep.call_args_list, [call(2), call(4), call(8)])

    @patch.object(F, 'time', spec=time)
    def test_a_truncated_body_is_discarded_before_retrying(self, clock):
        url = 'https://h/font'
        truncated = FakeResponse(200, body=http.client.IncompleteRead(b'partial'))
        net = FakeNet({url: [FakeResponse(503), truncated, FakeResponse(200, body=b'complete')]})
        self.assertEqual(F.fetch(url, connect=net.connect), b'complete')
        self.assertEqual(clock.sleep.call_args_list, [call(2), call(4)])

    @patch.object(F, 'time', spec=time)
    def test_a_missing_font_fails_at_once(self, clock):
        net = FakeNet({})
        with self.assertRaisesRegex(F.DownloadError, 'HTTP 404'):
            F.fetch('https://h/missing', connect=net.connect)
        self.assertEqual(len(net.requests), 1)
        clock.sleep.assert_not_called()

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
