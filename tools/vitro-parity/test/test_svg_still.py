"""The animated weather icons the fake serves standing still (svg_still.py)."""
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import svg_still  # noqa: E402

SVG = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128"><g id="cloud"><path d="M0 0h9"/><animateTransform
 attributeName="transform" begin="0s" calcMode="spline" dur="3s" keySplines=".42 0 .58 1; .42 0 .58 1" repeatCount="indefinite"
 type="translate" values="0 0;0 -3;0 0"/></g><path id="drop" transform="translate(0 8)" d="M52 83v12"><animateTransform
 attributeName="transform" begin="-0.6s" calcMode="spline" dur="1s" keySplines=".42 0 1 1" repeatCount="indefinite"
 type="translate" values="0 0;0 20"/><animate attributeName="opacity" begin="-0.6s" dur="1s" keyTimes="0;0.15;0.85;1"
 repeatCount="indefinite" values="0;1;1;0"/></path></svg>"""


class SvgStillTest(unittest.TestCase):
    def test_each_animation_leaves_the_value_it_has_at_the_moment(self):
        root = ET.fromstring(svg_still.still(SVG.encode()))
        self.assertEqual([], [e.tag for e in root.iter() if "animate" in e.tag])
        cloud, drop = root[0], root[1]
        self.assertEqual("translate(0.0000 -0.2450)", cloud.get("transform"))
        # An animated transform replaces the element's own, as SMIL's does.
        self.assertEqual("translate(0.0000 16.7886)", drop.get("transform"))
        self.assertEqual("0.6667", drop.get("opacity"))

    def test_a_picture_without_animations_is_served_as_it_is(self):
        body = b'<svg xmlns="http://www.w3.org/2000/svg"><path d="M0 0h9"/></svg>'
        self.assertIs(body, svg_still.still(body))

    def test_an_animation_it_cannot_show_is_an_error_not_a_wrong_picture(self):
        for was, change in (('calcMode="spline"', 'calcMode="paced"'), ('repeatCount="indefinite"', 'repeatCount="3"'), ('type="translate"', 'type="scale"')):
            with self.subTest(change=change), self.assertRaises(ValueError):
                svg_still.still(SVG.replace(was, change).encode())


if __name__ == "__main__":
    unittest.main()
