"""tools/vitro-parity/u2e31_fallback.py's download (#2907): https only, GitHub's release redirect followed by hand, at
most five hops, each https. A fake connection stands in for the network. And its Noto Sans Hebrew (#3086): pinned to
an AOSP tag, base64 as Gitiles serves it, refused unless its sha256 is the pinned one."""
import base64
import http.client
import os
import tempfile
import sys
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

    @patch('time.sleep')
    def test_gitiles_recovers_after_two_unavailable_responses(self, sleep):
        url = F.HEBREW_URL.format(style='Bold')
        net = FakeNet({url: [FakeResponse(503), FakeResponse(503), FakeResponse(200, body=b'ok')]})
        self.assertEqual(F.fetch(url, connect=net.connect), b'ok')
        self.assertEqual(len(net.requests), 3)
        self.assertEqual(sleep.call_args_list, [call(2), call(4)])

    @patch('time.sleep')
    def test_timeout_and_reset_share_the_retry_budget_with_server_errors(self, sleep):
        url = 'https://h/font'
        net = FakeNet({
            url: [TimeoutError(), FakeResponse(302, '/asset')],
            'https://h/asset': [ConnectionResetError(), FakeResponse(502), FakeResponse(503)],
        })
        with self.assertRaisesRegex(F.DownloadError, 'HTTP 503'):
            F.fetch(url, connect=net.connect)
        self.assertEqual(len(net.requests), 5)
        self.assertEqual(sleep.call_args_list, [call(2), call(4), call(8)])

    @patch('time.sleep')
    def test_connection_errors_retry_on_a_fresh_connection(self, sleep):
        url = 'https://h/font'
        net = FakeNet({url: [ConnectionRefusedError(), BrokenPipeError(),
                             FakeResponse(200, body=ConnectionAbortedError()), FakeResponse(200, body=b'complete')]})
        self.assertEqual(F.fetch(url, connect=net.connect), b'complete')
        self.assertEqual(len(net.requests), 4)
        self.assertEqual(sleep.call_args_list, [call(2), call(4), call(8)])

    @patch('time.sleep')
    def test_a_truncated_body_is_discarded_before_retrying(self, sleep):
        url = 'https://h/font'
        truncated = FakeResponse(200, body=http.client.IncompleteRead(b'partial'))
        net = FakeNet({url: [FakeResponse(503), truncated, FakeResponse(200, body=b'complete')]})
        self.assertEqual(F.fetch(url, connect=net.connect), b'complete')
        self.assertEqual(sleep.call_args_list, [call(2), call(4)])

    @patch('time.sleep')
    def test_a_missing_font_fails_at_once(self, sleep):
        net = FakeNet({})
        with self.assertRaisesRegex(F.DownloadError, 'HTTP 404'):
            F.fetch('https://h/missing', connect=net.connect)
        self.assertEqual(len(net.requests), 1)
        sleep.assert_not_called()

    def test_the_pinned_url_is_https(self):
        self.assertTrue(F.ROBOTO_URL.startswith('https://'))
        self.assertRegex(F.ROBOTO_SHA256, r'^[0-9a-f]{64}$')


class HebrewTest(unittest.TestCase):
    def test_the_pinned_faces_are_https_at_an_android_10_tag(self):
        self.assertEqual(sorted(F.HEBREW_SHA256), ['Bold', 'Regular'])
        for style, digest in F.HEBREW_SHA256.items():
            url = F.HEBREW_URL.format(style=style)
            self.assertTrue(url.startswith('https://android.googlesource.com/'), url)
            self.assertIn('/refs/tags/android-10.0.0_', url)
            self.assertTrue(url.endswith(f'NotoSansHebrew-{style}.ttf?format=TEXT'), url)
            self.assertRegex(digest, r'^[0-9a-f]{64}$')

    def test_a_download_whose_sha256_differs_stops_the_build(self):
        with tempfile.TemporaryDirectory() as out:
            os.makedirs(os.path.join(out, 'fonts'))
            with self.assertRaises(SystemExit) as stop:
                F.hebrew_face('Regular', out, get=lambda url: base64.b64encode(b'not the font'))
            self.assertIn('sha256', str(stop.exception))
            self.assertIn(F.HEBREW_SHA256['Regular'], str(stop.exception))

    def test_an_answer_that_is_not_base64_stops_the_build(self):
        with tempfile.TemporaryDirectory() as out:
            os.makedirs(os.path.join(out, 'fonts'))
            with self.assertRaisesRegex(SystemExit, 'downloading Noto Sans Hebrew Bold'):
                F.hebrew_face('Bold', out, get=lambda url: b'<html>not base64!</html>')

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
                F.hebrew_face('Regular', out, get=get)
            self.assertEqual(asked, [F.HEBREW_URL.format(style='Regular')])


if __name__ == '__main__':
    unittest.main()
