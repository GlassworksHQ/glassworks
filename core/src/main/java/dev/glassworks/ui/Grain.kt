/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

/**
 * Blue noise against stripes in a dark gradient: neighbors differ as much as they can, so fewer dots clump together than with
 * [Dither], whose dots fall anywhere. A light is baked small and stretched, which evens much of it out: half a step of it is
 * enough at 1:1, but left stripes there. Pure.
 */
internal object Grain {
    private const val SIZE = 64
    private const val LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /** From tools/blue-noise/generate.py: every value of 64 equally often, and it goes on over its edges. */
    private const val TILE =
        "6Qae1pbylVekTDJ4GRCnTeYFrIRXzHVMdJh8CsS4gY1JbAgsG6VExXsU9NkQI3rEnUwKO5I8CuF90nvZMtWw_2Qzcwm-bPq5vXyqF2eN8GtO7WzMZmJheLkBdZq6AYdx-GkAumVf0ZQIOfV-l0iaKkChO1ALhoCgES4MaUuAkpyfjnE-dv8S1-PzJwT0gtOJWgz8XhFNp5i2qB6QEe6OGs6o9ZU4u7Y2lsHj6nI0WaLUHxQ3jBOrGap6i3FLm92j" +
        "C4pSc2-sTKcWxkbuKqAnyUXLElseGTKyOV-fQxi9R5D-3rbJUoYxlCuSDXseVDSbvPHLrDQxlEv_MG3hV1R8c4gvS1JPxka8AdvYCLcErgvlYMhuz5Lc4VMfn_O7oHyr8Zey6jWIe8nCaSoH9wYIiDqHb8oX_Drho3Fzp3tYO1JdBS9FfD_Ih08bxJkZv5MkJ1VmBva41OUht7yXNkdtM0P6xiBg0M5QITlN8Sk_GmTq06oWPskTqQHsEU2BQgdU" +
        "oEi9TJqgCYr4JPfrCF2o_TmeVN4RqcWwZ6shbHVex4XPvIjyb2YwB6iX4epzGX_Ar5PtdN_mQzHkdA1lb7QWBauEJtaFvHm1EeKWC1qKAi8DgaLA7NGneLulR9Miun2wfLaH3xVF6uM9wV_LTyhsKyj-1p7j3TgB8py-vn7QubLs1-VpugS-yaO1AIbV7KOSY-zokDfscToZRpGt4In6f3OYDPeWK-OtjMRGiOZzV5oSFmPd5Jl2VE9pgw4rCalE" +
        "iuBRX05LjB2gDzXgdOZDSHqhTlzBryY4bU2c4BfGlIexY3rCzXEshIdtSYkP0ex4UmKe8IZQ-xJ8Ok6qBw9kub8w4I9NbmFJoDrYmT_s3C9NjHhT_bMoQ4W6DK_FTo9HPz6rOvmqEWlcrGQK1ToM0WALcotVi6Sg0x9It0MbhRqU7yKuQfw8CzjNmyqhJuNc2DgaEhU3etR50va-jXFe6JmzZEQ2wCs_PeLiQEoWJ0vdAao2Fm3UevZG2dW61ZAs" +
        "pYTx2-BMyHYLAVfmI5yrQitSg8kHeMZUlAW6we5x8ZEm5PX8jBYLHlRr9PCbmR7jG_MIoWkb6p_ioO3DtNhaE_2Oq5KY3qzIv4paGlSBjPfLs0IdNt7p0-AfUvjMFwfWy5ludR0JPfDub7xRZ8BUvcHWCxuTmEi7cFS1-NcrIn2_ThDqVycPiX5KnHzs-3OKhcQA8FsvmVS1JEhqd0n4kLzndFb_N5QWnNjsKX3v7VxFYkw93GSDxNtc18TXoCbr" +
        "DwVq3gY7C9yrlX-LGWJPsS5i9RhpAesJ-xfBynDgQaBqN6RaKkn4eqFlZBhdIlU9G1ZNiHTLjZHNdQ3mui-1eAZtN1IyV1vaD3VQ7iT0Jl4ezInAfvW_JU7RvNrQ61uR5kJ-wnz4eq2g6AzTDxaEp8IVDr7ZlGgMkpHdtaFq-OuiUcs26MrBa2iDy-3EwLfpNdsSDcOAuREVntagN6RXMh2wmdTL4P9T6Yw9O4LxcXG7D_PXFShxPmtWKfkaVjHY" +
        "nB40Yr6Wl_Lw8HKq4dntzlbP4GgvDnqzBRKlCWojA3SrLmwjzd80GM9coSGp7Ay_vWhFf9JhGyYicR1WkBJ9GSC_Xoz-cXIeti2rb07Pfwoa1VfJCoVZpg3Az5MtR2bTL8QmMpS1drP2Clv_FxU3evqKjNASsj3Ma8FfSItGU9IhB5R8t4LDuRVIZh-XmIgqzGax3Cwa5DTp5NYhPsZiNY1U6xaJ5OwEUoPy_hY5lM0PvcGqaOk-d6xqOvDewP5C" +
        "e6jtIVkNnK9eItE7cL5pA9mEdrh0VC_l05XAMmvCcrWj-mM1iTwInCj2lTK1E8YlpSNX-d7EugxVjySo2lHyRgJuQH8nfpbRfJuqd2RKy7FDsTYyGf2XQbMFd8pbisMUwD0gApTzYR3Aa-fJBTuW7b0k3YMTFvLtGja4UF9foTZ4eK6B-oE5tz_YsA5WRzF3J8nLxsiJ_GlsLP1Yx-hKEoNU_Cyk51Y7zO-DxkX0NiwQ1phuRcNrgKS3hPyIm_ch" +
        "Pb4ZGO3aoNc8vDpkbOrd4xDZpesbPEUmBSohLtHqA_JmGaOWlJ7VBdpHlMufDOuXlrTk-ReEw2WSh3UI7C2YPjs6HR2Ko-ier1WeQ7bU3dtV9xE51vizm8wW0a4Y7p1AzHvD0n7UjrCnF6etRoGm9SfLwi9AXvIM6FuI5znOjEY0MjreAUHZQFO6CoFRjKT9ifNWcKtA5KfzOXKxi0VvJA1WnFUc0qRyZc_lBZFw8RpgCS8ZoM_r2jteSi-sxdZF" +
        "R58pwhOZyQ9arl_AZL5gby8dO5ylLf3jCPxVirLfsH16cvIPy5gKbBX9LvVIC6ot1JZC3H9WmGTuI1Qp8eOEqUoDuYrP7DV8nJqN2S-W4bKOnV2iDWtSo4xHmczPg2WOermTPj0qe2j5DchFTszk-LQk2JgHoaGs0d5gEydlBTykuG-qlcF8iOUq2A6ZmMwBiGy-bsDLvBXoNV3vJ4BXuGh7aB-T2vOgSXH9atHOpi_XAfZKN3vI0DgaNkRq8Hb_" +
        "SXuKfV6Sb_Kg7xnYjcoRd4xVN0tiXl_LxAuQoV7z3EtQ60Sx7UkQZ-s5GyeDuUk07O4Bo2FniPzrRFL-PG7M0ZCsmdQKyBcq5i1lKChMZfIcLphCsbAqyeKTv_WK4fpLEhakwNZyt4GZktAf1qvgIpP_EXo7F3RHZUNex4RvnT7wl4HX_fL6mWBoiOna1QBvms0IR7gJWCe9U5byWTCl8Ujfw5GrfWju7oF_rXc9Br1DUauPn2TuHO81cEzsG7Yd" +
        "UM_WcDr-QpwIN1ioH9a2XF4MJ1bP9xnKP2bTD0kGLjYO-Fj0JEjY3grXI6TgMjx3QGf5vl1Mkb2mgEQKtOfLszcuSlUiMaC0gBwiJOp6V3ugqd6Src8QxEkRwlB9oWJ9qzAoOHUe6EXSs_wZ4jxpAQnZ-BzsE5S-Ysl84afQxcJRAyMXvBzKod_M3eZ1RtChbuXi3axBqzL8AdVlC7SI-h6Eqf6JlvpdHQMWtzBs_Fn84lHh-mVZ6AUtGpLwEd4O" +
        "kI8RKt9YhPuj0M3qFcX1dVOIxWQc2VNj7xeESHmXMiwZVsaQ3NftIzha8WPi_mY0CV1peFnSI7bGoYIgzPumDr1j3Ln9GgD3Ko1-qc72UCeOK17CpGj2SnNkCz6HUrL6gwND5jM03rUfQ5tT8Ji9MwaSduATZzsSbAYkOhKuk4qzEjudUw9EX7v2RsngbxFSsm_byWvcBlE_ykCewnBY5Gm_Ei5pwI_m6uHUv0BbRH8bSnIX0LaPqcKGeZKA2O8d" +
        "JYGTqCQ-gXNvZL9WNb3UQgJqPX0MjcOWgM4Q9GX7otWg2-Orh6lygB-mU49vkXoz3Pj2f7aKpz2IpEh1Gqyjs0W6yIf8RCrFjypdmrgxNCKwFZB4RDHtM5WsxENdRHhBc7uLIm3FtRdj7UtmR_IEc9AkbtDUn307TCa2DLT4dm_Qqkvboe_YSj0bPjqz5t-UxFnXzTwkV9CYPyc4YfuOpLwSN3oZwHeYt-JVk8ZI0iY5fMU9KzVp3GLCf7FVaDMq" +
        "fRC-hOAcLnH4sMFAK6lW4ZnFi9Jg-NlKnPzewPupERsAyH2tEOwAcnw-rXnKhm1Zl3pdsZ84g1xlf-oiwT1CR8f2VzQAtSb5BhrG5Bh9V3Jc7WmgZk8gQ6ZTI2Q_v6PI9WNJ0GpuWPaBSW0QrcHhyJtCYrd4kF2Vv7YNmTcLnwNpjPD5R0HtJ1iNudyEcTAyiEu5UkRJD_rKv6IZ8Nm-qdN6mHLxXpyfHRc1_syGeZ9T0uJrcnMYrVDl4BkMpYtd" +
        "SxagD7dymU5idFlfzBuYVFkTw_hU8CP9LqkDJXQ26lGCgb-xUE3_eF9pbSs5h18Lq7Po2MsZgGzoR2tEU5KPx3b0PBauJnbit4UwfpiBPrzM4XOC7iuSkzwLX8JVOCHmWBIjXvB93NYAM-XOpkah7AmKfp3Ne1SFYA0N5H9avUdjvHoleKaANcQhD0fynva4f0s_FTiQKqw6brhyd91HqNu9V5jDs7kx_nQblWxKnD_Rq6T2Qyq4n7H3nuFb_TjM"

    private val noise = FloatArray(SIZE * SIZE) { (LETTERS.indexOf(TILE[it]) + .5f) / 32 - 1f }

    /** What to add before rounding, less than a step either way. Each [layer] (a color or alpha) has its own place in the tile. */
    fun at(x: Int, y: Int, layer: Int): Float = noise[(y + layer * 23 and SIZE - 1) * SIZE + (x + layer * 37 and SIZE - 1)]
}
