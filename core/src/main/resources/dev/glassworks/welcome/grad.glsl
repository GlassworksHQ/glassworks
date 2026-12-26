/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// The brand's light, sky to violet.
vec3 grad(float t){return t<.55?mix(vec3(.220,.741,.973),vec3(.506,.549,.973),t/.55):mix(vec3(.506,.549,.973),vec3(.655,.545,.980),(t-.55)/.45);}
