/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// A made-up icon set for the corpus (#3350), laid out as the community ones are: a name's box and path in one list, read when
// Home Assistant asks for an icon. Its shapes are our own.
const SHAPES = {
  "house": [0, 0, 24, 24, "M12 3 L2 12 H5 V21 H19 V12 H22 Z"],
  "ring": [0, 0, 48, 48, "M24 4a20 20 0 1 0 0 40a20 20 0 1 0 0-40zM24 14a10 10 0 1 1 0 20a10 10 0 1 1 0-20z"],
  "bar-wide": [0, 0, 48, 24, "M2 6h44v12h-44z"],
  "drop": [0, 0, 24, 24, "M12 2c4 6 7 9 7 13a7 7 0 0 1-14 0c0-4 3-7 7-13z"],
};
window.customIcons = window.customIcons || {};
window.customIcons["shapes"] = {
  getIcon: async (name) => {
    const [x, y, w, h, path] = SHAPES[name] || [0, 0, 24, 24, ""];
    return { path, viewBox: `${x} ${y} ${w} ${h}` };
  },
  getIconList: async () => Object.keys(SHAPES).map((name) => ({ name })),
};
