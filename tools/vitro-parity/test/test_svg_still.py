"""The animated weather icons the fake serves standing still (svg_still.py)."""
import sys
import unittest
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
        self.assertEqual(
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
            '<g id="cloud" transform="translate(0.0000 -0.2450)"><path d="M0 0h9"/></g>'
            # An animated transform replaces the element's own, as SMIL's does.
            '<path id="drop" transform="translate(0.0000 16.7886)" d="M52 83v12" opacity="0.6667"></path></svg>',
            svg_still.still(SVG.encode(), 300).decode())

    def test_a_picture_without_animations_is_served_as_it_is(self):
        body = b'<svg xmlns="http://www.w3.org/2000/svg"><path d="M0 0h9"/></svg>'
        self.assertIs(body, svg_still.still(body))

    def test_an_animation_it_cannot_show_is_an_error_not_a_wrong_picture(self):
        for was, change in (('calcMode="spline"', 'calcMode="paced"'), ('repeatCount="indefinite"', 'repeatCount="3"'), ('type="translate"', 'type="scale"')):
            with self.subTest(change=change), self.assertRaises(ValueError):
                svg_still.still(SVG.replace(was, change).encode())

    def test_what_it_cannot_read_is_an_error(self):
        for was, change in (("</g>", ""), ("</g>", "</svg>"), ('d="M0 0h9"/>', "d=M0/>"), ("</svg>", "</svg"), ('<path d="M0 0h9"/>', "<![CDATA[x]]>")):
            with self.subTest(change=change), self.assertRaises(ValueError):
                svg_still.still(SVG.replace(was, change).encode())

    def test_an_animation_with_a_tag_of_its_own_to_close_goes_whole(self):
        svg = '<svg><g><animate attributeName="opacity" dur="1s" repeatCount="indefinite" values="1;0"></animate></g></svg>'
        self.assertEqual('<svg><g opacity="0.7000"></g></svg>', svg_still.still(svg.encode(), 300).decode())


if __name__ == "__main__":
    unittest.main()
