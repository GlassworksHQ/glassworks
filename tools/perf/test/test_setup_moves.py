# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at https://mozilla.org/MPL/2.0/.
"""setup_moves.py's reading of a window's frames, and its limits."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import setup_moves as moves  # noqa: E402

HEAD = 'Flags,IntendedVsync,Vsync,FrameCompleted,'


def stats(rows):
    return 'Window: a\n---PROFILEDATA---\n' + '\n'.join([HEAD, *[','.join(map(str, r)) + ',' for r in rows]]) + '\n---PROFILEDATA---\n'


def every(ms, n, start=0):
    return [start + round(i * ms * 1e6) for i in range(n)]


class SetupMovesTest(unittest.TestCase):
    def test_only_shown_frames_in_between_count(self):
        rows = [(0, 100, 100, 190), (0, 200, 200, 290), (1, 210, 210, 295), (0, 300, 300, 390), (0, 400, 400, 490)]
        self.assertEqual([290, 390], moves.frames(stats(rows), 200, 300))

    def test_a_window_said_twice_counts_once(self):
        s = stats([(0, 100, 100, 190), (0, 200, 200, 290)])
        self.assertEqual([190, 290], moves.frames(s + s, 0, 1000))

    def test_sixty_a_second_is_fine(self):
        at, over = moves.judge(every(16.67, 102))
        self.assertEqual([], over)
        self.assertEqual((102, 16.7, 0), (at['frames'], at['middle'], at['far']))

    def test_each_limit_is_seen(self):
        done = every(16.67, 60)
        self.assertEqual([], moves.judge(done + [done[-1] + 90_000_000])[1])
        self.assertEqual(['one of 110.0 ms'], moves.judge(done + [done[-1] + 110_000_000])[1])
        self.assertEqual(['4 frames over 34 ms'], moves.judge(done + [done[-1] + (i + 1) * 40_000_000 for i in range(4)] + every(16.67, 40, done[-1] + 180_000_000))[1])
        self.assertEqual(['33.3 ms in the middle'], moves.judge(every(33.34, 50))[1])

    def test_the_end_of_a_spread_is_counted_on_its_own(self):
        done = every(10, 101)  # a second, a frame every 10 ms
        done[90] += 5_000_000
        self.assertEqual({'frames': 11, 'worst': 15.0}, moves.late(done, 0, 1_000_000_000))
        self.assertEqual({'frames': 0, 'worst': 0.0}, moves.late([], 0, 1_000_000_000))

    def test_a_run_is_allowed_what_comes_before_it(self):
        names = [n for part in moves.RUNS.values() for n, *_ in part]
        self.assertEqual(len(names), len(set(names)))
        for part in moves.RUNS.values():
            for _, _, upto, _, _ in part:
                self.assertIn(upto, range(1, len(moves.UP_TO) + 1))

    def test_too_few_frames_are_no_result(self):
        self.assertTrue(moves.judge(every(16.67, 5))[1])
        self.assertTrue(moves.judge([])[1])


if __name__ == '__main__':
    unittest.main()
