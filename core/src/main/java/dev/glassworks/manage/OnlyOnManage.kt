/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

/**
 * One thing the Manage page can do that the panel's own settings can't. The panel lists it, grayed out, on the page where
 * someone would look for it, so nobody has to know it exists. [section]: the settings page it belongs on. [path]: its
 * page on the Manage page.
 */
data class OnlyOnManage(val section: String, val title: String, val path: String)

/**
 * What only this panel's Manage page has, by what the panel can do: nothing is listed that isn't there either.
 * [adb]: the Security page lets computers in; [networkAdb]: it turns Network ADB on too; [installs]: the Shards page
 * takes packages; [reboot]: the app can reboot the device.
 */
fun onlyOnManage(adb: Boolean, networkAdb: Boolean, installs: Boolean, reboot: Boolean): List<OnlyOnManage> {
    val security = "/${ManagePages.SECURITY}"
    return listOfNotNull(
        OnlyOnManage(SettingsNav.OVERVIEW, manageText("manage.nav.panels"), ManagePages.PANELS),
        OnlyOnManage(SettingsNav.OVERVIEW, manageText("manage.backup.row"), "/${ManagePages.BACKUP}"),
        if (reboot) OnlyOnManage(SettingsNav.OVERVIEW, manageText("manage.overview.reboot"), "/") else null,
        if (installs) OnlyOnManage(SHARDS_PAGE, manageText("manage.shards.install"), "/$SHARDS_PAGE") else null,
        OnlyOnManage(LOG_PAGE, manageText("manage.log.searchLabel"), "/$LOG_PAGE"),
        OnlyOnManage(LOG_PAGE, manageText("manage.log.download"), "/$LOG_PAGE"),
        if (networkAdb) OnlyOnManage(ManagePages.SECURITY, manageText("manage.net.title"), security) else null,
        if (adb) OnlyOnManage(ManagePages.SECURITY, manageText("manage.usb.new"), security) else null,
        if (adb) OnlyOnManage(ManagePages.SECURITY, manageText("manage.usb.allowed"), security) else null,
        OnlyOnManage(ManagePages.SECURITY, manageText("manage.security.browsers"), security),
    )
}

/** The Log page's id, on the panel and on the Manage page. */
internal const val LOG_PAGE = "log"
