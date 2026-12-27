/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// Everything over the night: the corners' light, the glass, T, and what's soft, G (glow.frag). BURST adds the rings, which
// bend what's behind them, the flare and the flash; SPLIT parts the colors behind a ring. B lets what's behind the picture through.
in vec2 v; out vec4 o; uniform sampler2D T, G; uniform vec2 Z, C; uniform float I, F, X, M, B; uniform vec4 N[4], L; uniform vec3 J;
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
  vec3 c = b * (1. - s.a) + s.rgb + texture(G, g).rgb * 4.;
#ifdef BURST
  float f0 = I * (exp(-l / (m * .035)) * 1.4 + exp(-l / (m * .16)) * .55) + I * .5 * exp(-abs(q.y) / (m * .008)) * exp(-abs(q.x) / (m * .5));
  c += mix(grad(clamp(.5 + q.x / m * .8 + q.y / m * .25, 0., 1.)), vec3(1.), clamp(f0 * .34 - .16, 0., .85)) * f0 * 1.05;
  c += rim * mix(grad(clamp(.5 + q.x / m * .7, 0., 1.)), vec3(1.), .18);
  c += F * mix(vec3(.24, .52, 1.), vec3(.62, .44, 1.), clamp(.5 + q.x / m, 0., 1.));
#endif
  c += (hash(p + M) - .5) * .012;
  c *= X; float t = max(c.r, max(c.g, c.b));
  if (t > .8) { float k = .8 + .2 * (1. - exp(-(t - .8) / .5)); c = mix(c * k / t, vec3(k), clamp((t - 1.15) * .55, 0., .8)); }
  // B: over what's behind, which has the same night. It shows as far as there's no light here, so the two never add up to more.
  // Premultiplied glass over night must give c, with every channel at most alpha.
  vec3 night = vec3(.0392, .0431, .0588), over = (c - night) / (1. - night);
  float a = mix(1., clamp(max(over.r, max(over.g, over.b)), 0., 1.), B);
  o = vec4(clamp(c - night * (1. - a), 0., a), a);
}
