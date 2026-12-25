/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// a: body, color over the dark, light, alpha. b: corner, edge, softness, the edge's alpha; a corner below 0 is a speck.
// d: which part of a plate it is (u, v, size), and the light it throws back. That one also says: below 0 an outline in the
// light ink; -1 to -2 one that comes with the light running out of a plate, and 2 to 3 that plate. V is where the light that
// runs over the whole plates is. As the tiles come home, W, 0 to 1, makes a plate of them: they get its round corners and its
// outline, and lose their own.
in vec2 u; flat in vec4 a, b, d; out vec4 o; uniform float V, W;
void main() {
  if (b.x < 0.) { float g = exp(-dot(u, u) * 4.5) * a.w; vec3 c = mix(grad(a.x), vec3(1.), a.y); o = vec4(c * g * a.z, 0.); return; }
  vec2 q = abs(u) - 1. + b.x;
  float s = length(max(q, 0.)) + min(max(q.x, q.y), 0.) - b.x;
  float w = fwidth(s) * .75 + b.z, inside = 1. - smoothstep(-w, w, s);
  float line = 1. - smoothstep(b.y - w, b.y + w, abs(s));
  float down = (u.x + u.y) * .5, run = d.w > 1.5 ? d.w - 2. : d.w < -.5 ? -1. - d.w : 0., level = -1.1 + 2.2 * run, fine = fwidth(down);
  if (d.w < -.5) line *= 1. - smoothstep(level - .02, level + .10, down);
  vec2 m = d.xy + u * d.z, x = (m + 1.) * 30.;
  float t = clamp(((x.x + 11.) * 82. - (x.y - 41.) * 22.) / 7208., 0., 1.);
  float sx = (m.x - m.y) * .25 + .5, sy = (m.x + m.y) * .25 + .5;
  float tile = abs(d.z - .25) < .01 ? W : 0.;
  vec3 c = mix(vec3(.071, .075, .102), grad(t), a.y);
  c += .34 * max(0., 1. - length(vec2(sx - .3, sy - .15)) / .6) * a.y;
  c *= a.z;
  vec4 r = vec4(c, 1.) * inside * a.x;
  float g = d.w > 1.5 ? 0. : max(0., d.w);
  r.rgb += inside * g * mix(grad(t), vec3(1.), .72) * (.55 + .45 * sin(m.x * 3. - m.y * 2. + 1.));
  vec4 e = sy < .5 ? mix(vec4(1.), vec4(.88, .95, 1., .35), sy * 2.) : mix(vec4(.88, .95, 1., .35), vec4(1., 1., 1., .45), sy * 2. - 1.);
  if (d.w < 0.) e = vec4(.957, .957, .96, 1.);
  float k = line * e.a * b.w * (1. - tile);
  r = r * (1. - k) + vec4(e.rgb * k * min(1.6, max(1., a.z * .8)), k);
  if (tile > 0.) {
    float round = .3 * tile; vec2 h = abs(m) - 1. + round;
    float z = length(max(h, 0.)) + min(max(h.x, h.y), 0.) - round, f = fwidth(z) * .75;
    float j = (1. - smoothstep(.037 - f, .037 + f, abs(z))) * tile * .75;
    r = r * (1. - j) + vec4(vec3(.93, .97, 1.) * j, j) * inside;
    r *= 1. - smoothstep(-f, f, z);
  }
  if (d.z > .99 && d.w > -.5) {
    float y = m.x * .92 + m.y * .28 - V, f = fwidth(y);
    float h = (1. - smoothstep(.18 - f, .18 + f, abs(y))) * (.62 + .38 * smoothstep(-.18, .18, y)) + .5 * (1. - smoothstep(.022 - f, .022 + f, abs(y + .29)));
    r.rgb += inside * h * .30 * mix(.5, 1., a.y) * mix(grad(t), vec3(1.), .62);
  }
  if (d.w > 1.5) {
    r *= smoothstep(level - fine, level + fine, down);
    float y = (down - level) / .035;
    r += vec4(mix(grad(t), vec3(1.), .65), .6) * inside * exp(-y * y) * .95;
  }
  o = r * a.w;
}
