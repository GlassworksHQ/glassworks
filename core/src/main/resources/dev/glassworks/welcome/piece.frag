/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// a: body, color over the dark, light, alpha. b: corner, edge, softness, the edge's alpha; a corner below 0 is a speck.
// d: which part of a plate it is (u, v, size), glint; below 0 an outline in the light ink, below -.5 a dashed one.
in vec2 u; flat in vec4 a, b, d; out vec4 o;
void main() {
  if (b.x < 0.) { float g = exp(-dot(u, u) * 4.5) * a.w; vec3 c = mix(grad(a.x), vec3(1.), a.y); o = vec4(c * g * a.z, 0.); return; }
  vec2 q = abs(u) - 1. + b.x;
  float s = length(max(q, 0.)) + min(max(q.x, q.y), 0.) - b.x;
  float w = fwidth(s) * .75 + b.z, inside = smoothstep(w, -w, s);
  float line = smoothstep(b.y + w, b.y - w, abs(s));
  if (d.w < -.5) { float k = abs(u.x) > abs(u.y) ? u.y : u.x; line *= smoothstep(-.12, .12, sin(k * 13.)); }
  vec2 m = d.xy + u * d.z, x = (m + 1.) * 30.;
  float t = clamp(((x.x + 11.) * 82. - (x.y - 41.) * 22.) / 7208., 0., 1.);
  float sx = (m.x - m.y) * .25 + .5, sy = (m.x + m.y) * .25 + .5;
  vec3 c = mix(vec3(.071, .075, .102), grad(t), a.y);
  c += .34 * max(0., 1. - length(vec2(sx - .3, sy - .15)) / .6) * a.y;
  c *= a.z;
  vec4 r = vec4(c, 1.) * inside * a.x;
  float g = max(0., d.w);
  r.rgb += inside * g * mix(grad(t), vec3(1.), .72) * (.55 + .45 * sin(m.x * 3. - m.y * 2. + 1.));
  vec4 e = sy < .5 ? mix(vec4(1.), vec4(.88, .95, 1., .35), sy * 2.) : mix(vec4(.88, .95, 1., .35), vec4(1., 1., 1., .45), sy * 2. - 1.);
  if (d.w < 0.) e = vec4(.957, .957, .96, 1.);
  float k = line * e.a * b.w;
  r = r * (1. - k) + vec4(e.rgb * k * min(1.6, max(1., a.z * .8)), k);
  o = r * a.w;
}
