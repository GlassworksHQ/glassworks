/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// One way of a blur; with K only what's bright goes on.
in vec2 v; out vec4 o; uniform sampler2D T; uniform vec2 S; uniform float K;
void main() {
  vec4 c = texture(T, v) * .227; vec2 a = S * 1.385, b = S * 3.231;
  c += (texture(T, v + a) + texture(T, v - a)) * .316;
  c += (texture(T, v + b) + texture(T, v - b)) * .0703;
  if (K > 0.) { float l = max(c.r, max(c.g, c.b)); c *= smoothstep(.55, 1.05, l) + .05; }
  o = c;
}
