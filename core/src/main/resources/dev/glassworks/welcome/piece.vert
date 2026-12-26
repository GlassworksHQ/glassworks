/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// A piece: where its middle is, its two edges, and what it's made of (WelcomeShow.pieces), for each corner.
layout(location=0) in vec2 Q;
layout(location=1) in vec3 M;
layout(location=2) in vec3 E;
layout(location=3) in vec3 G;
layout(location=4) in vec4 A;
layout(location=5) in vec4 B;
layout(location=6) in vec4 D;
out vec2 u; flat out vec4 a, b, d;
uniform vec2 Z, O; uniform float P;
void main() {
  float x = B.x < 0. ? 1. : 1.06 + abs(B.y) * 1.4 + B.z * 1.6;
  u = Q * x; a = A; b = B; d = D;
  vec3 p = M + E * u.x + G * u.y;
  float w = max(.06, 1. - p.z * P / 900.);
  vec2 s = O + p.xy / w;
  gl_Position = vec4((s.x / Z.x * 2. - 1.) * w, (1. - s.y / Z.y * 2.) * w, 0., w);
}
