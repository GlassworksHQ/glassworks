/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// One triangle over all of the picture.
layout(location=0) in vec2 Q;
out vec2 v;
void main() { v = Q * .5 + .5; gl_Position = vec4(Q, 0., 1.); }
