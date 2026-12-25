/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// All that's soft, at a quarter of its brightness: the near and the wide halo, W, and the rays out of the stack at C, Y, in
// RAYS steps. Small, because nothing in it is sharp; the last pass reads it once.
#define RAYS 24
in vec2 v; out vec4 o; uniform sampler2D G, H; uniform vec2 C; uniform float W, Y;
void main() {
  vec3 c = texture(G, v).rgb * .42 + texture(H, v).rgb * W;
  if (Y > .003) {
    vec3 y = vec3(0.); vec2 s = (C - v) / (float(RAYS) + 2.), a = v + s * .5; float e = 1., f = pow(.92, 16. / float(RAYS));
    for (int i = 0; i < RAYS; i++) { y += texture(H, a).rgb * e; a += s; e *= f; }
    c += y * Y * .16 * 16. / float(RAYS);
  }
  o = vec4(c * .25, 1.);
}
