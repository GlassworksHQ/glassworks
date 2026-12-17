"""tools/vitro-parity/u2e31_fallback.py's download (#2907): https only, GitHub's release redirect followed by hand, at
most five hops, each https. A fake connection stands in for the network."""
import os
import sys
import unittest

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


if __name__ == '__main__':
    unittest.main()
