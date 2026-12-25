/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// Everything over the night: the corners' light, the glass, its halo. BURST adds the rings, which bend what's behind them,
// the flare and the flash; S is the light that runs over the glass; RAYS that many steps along each ray; SPLIT parts the colors behind a ring.
in vec2 v; out vec4 o; uniform sampler2D T, G, H; uniform vec2 Z, C; uniform float I, Y, F, X, M, W; uniform vec4 N[4], L; uniform vec3 J, S;
float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
vec2 uv(vec2 p) { return vec2(p.x, Z.y - p.y) / Z; }
void main() {
  vec2 p = vec2(v.x, 1. - v.y) * Z, q = p - C, w = p; float m = length(Z) * .5;
#ifdef BURST
  float l = length(q), rim = 0.; vec2 n = q / max(l, 1.), D = vec2(0.);
  for (int i = 0; i < 4; i++) { float k = (l - N[i].x) / N[i].y, g = exp(-k * k); D += n * g * k * N[i].z; rim += g * N[i].w; }
  w -= D;
#endif
  vec2 x0 = (w - L.xy) / m, x1 = (w - L.zw) / m, x2 = (w - C) / m;
  vec3 b = vec3(.0392, .0431, .0588) + vec3(.220, .741, .973) * J.x * exp(-dot(x0, x0) * 2.916) + vec3(.655, .545, .980) * J.y * exp(-dot(x1, x1) * 2.5) + vec3(.506, .549, .973) * J.z * exp(-dot(x2, x2) * 7.29);
  vec2 g = uv(w); vec4 s = texture(T, g);
#ifdef SPLIT
  s.r = texture(T, uv(w - D * .35)).r; s.b = texture(T, uv(w + D * .35)).b;
#endif
  vec3 c = b * (1. - s.a) + s.rgb + texture(G, g).rgb * .42 + texture(H, g).rgb * W;
  float y = (dot(q, vec2(.8, .6)) - S.x) / S.y; c += s.a * exp(-y * y) * S.z * vec3(.86, .93, 1.);
#ifdef RAYS
  if (Y > .003) {
    vec3 y = vec3(0.); vec2 st = (uv(C) - g) / (float(RAYS) + 2.), a = g + st * hash(p); float e = 1., f = pow(.92, 16. / float(RAYS));
    for (int i = 0; i < RAYS; i++) { y += texture(H, a).rgb * e; a += st; e *= f; }
    c += y * Y * .16 * 16. / float(RAYS);
  }
#endif
#ifdef BURST
  float f0 = I * (exp(-l / (m * .035)) * 1.4 + exp(-l / (m * .16)) * .55) + I * .5 * exp(-abs(q.y) / (m * .008)) * exp(-abs(q.x) / (m * .5));
  c += mix(grad(clamp(.5 + q.x / m * .8 + q.y / m * .25, 0., 1.)), vec3(1.), clamp(f0 * .34 - .16, 0., .85)) * f0 * 1.05;
  c += rim * mix(grad(clamp(.5 + q.x / m * .7, 0., 1.)), vec3(1.), .18);
  c += F * mix(vec3(.24, .52, 1.), vec3(.62, .44, 1.), clamp(.5 + q.x / m, 0., 1.));
#endif
  c += (hash(p + M) - .5) * .012;
  c *= X; float t = max(c.r, max(c.g, c.b));
  if (t > .8) { float k = .8 + .2 * (1. - exp(-(t - .8) / .5)); c = mix(c * k / t, vec3(k), clamp((t - 1.15) * .55, 0., .8)); }
  o = vec4(c, 1.);
}
