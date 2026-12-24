// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

import java.util.Arrays;

/** QuickJS spike (#3213): what the calls between Java and QuickJS cost. Prints and ends; opens nothing. */
public class Bench {
    static native void open(); static native void nothing(); static native void changed(int i);
    static native String one(int card, int j); static native String[] card(int card); static native int fetched();
    static final String[] on = new String[400];

    /** An entity as the app would hand it over. */
    static String state(int i) {
        return "{\"entity_id\":\"light.lamp_" + i + "\",\"state\":\"" + on[i] + "\",\"attributes\":{\"friendly_name\":\"Lamp " + i + "\",\"brightness\":" + (i % 255)
            + ",\"color_mode\":\"brightness\",\"supported_color_modes\":[\"brightness\"],\"supported_features\":40,\"icon\":\"mdi:lamp\"},\"last_changed\":\"2026-12-23T17:00:00+00:00\",\"last_updated\":\"2026-12-23T17:00:00+00:00\"}";
    }

    static void line(String what, double[] ms) {
        Arrays.sort(ms); int n = ms.length;
        System.out.printf(java.util.Locale.ROOT, "%-52s half %.3f ms, 90%% %.3f, slowest %.3f%n", what, ms[n / 2], ms[n * 9 / 10], ms[n - 1]);
    }

    public static void main(String[] a) {
        System.load(a[0]); Arrays.fill(on, "on");
        long t = System.nanoTime(); open(); System.out.printf(java.util.Locale.ROOT, "open and compile 500 templates %.1f ms%n", (System.nanoTime() - t) / 1e6);
        for (int warm = 0; warm < 60; warm++) for (int k = 0; k < 100; k++) { card(k); one(k, warm % 5); }
        int M = 200000; t = System.nanoTime(); for (int i = 0; i < M; i++) nothing(); System.out.printf(java.util.Locale.ROOT, "an empty call %.4f ms%n", (System.nanoTime() - t) / 1e6 / M);
        long len = 0; int R = 20000; t = System.nanoTime(); for (int i = 0; i < R; i++) len += one(i % 100, 0).length(); System.out.printf(java.util.Locale.ROOT, "one template, its text back %.4f ms (%d)%n", (System.nanoTime() - t) / 1e6 / R, len);
        t = System.nanoTime(); for (int i = 0; i < 4000; i++) { changed(i % 100); one(i % 100, 0); } System.out.printf(java.util.Locale.ROOT, "the same, its entity handed over anew %.4f ms%n", (System.nanoTime() - t) / 1e6 / 4000);
        fetched();
        for (int cards : new int[] {20, 100}) for (int way = 0; way < 2; way++) {
            double[] ms = new double[300];
            for (int r = 0; r < 300; r++) {
                int ch = r % cards; on[ch] = (r & 1) == 0 ? "on" : "off"; t = System.nanoTime(); changed(ch);
                for (int k = 0; k < cards; k++) if (way == 0) for (int j = 0; j < 5; j++) len += one(k, j).length(); else len += card(k).length;
                ms[r] = (System.nanoTime() - t) / 1e6;
            }
            line(cards + " cards, 5 templates, " + (way == 0 ? "a call for each" : "a call for each card") + ", 1 change:", ms);
            System.out.println("  entities asked for: " + fetched());
        }
        double[] first = new double[50];
        for (int r = 0; r < 50; r++) { for (int i = 0; i < 100; i++) changed(i); t = System.nanoTime(); for (int k = 0; k < 20; k++) len += card(k).length; first[r] = (System.nanoTime() - t) / 1e6; }
        line("20 cards, every entity handed over anew:", first);
        System.out.println("done " + (len > 0));
    }
}
