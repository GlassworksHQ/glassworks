/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.annotation.TargetApi
import android.content.pm.PackageInfo
import android.os.Build

/** What Android 9 says about a package in another place than Android 8.1 and older. */
internal object PackageFacts {
    private object Api28 {
        @TargetApi(28)
        fun signers(p: PackageInfo): List<ByteArray>? = p.signingInfo?.apkContentsSigners?.map { it.toByteArray() }

        @TargetApi(28)
        fun versionCode(p: PackageInfo): Long = p.longVersionCode
    }

    /** Who signed [p], from `signingInfo`. Null below Android 9, and when Android left it empty: `signatures` has them then. */
    fun signers(p: PackageInfo): List<ByteArray>? = if (Build.VERSION.SDK_INT >= 28) Api28.signers(p) else null

    @Suppress("DEPRECATION")
    fun versionCode(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) Api28.versionCode(p) else p.versionCode.toLong()
}
