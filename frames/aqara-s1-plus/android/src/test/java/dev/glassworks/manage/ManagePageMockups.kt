package dev.glassworks.manage

import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.text
import dev.glassworks.manage.LogEntry
import dev.glassworks.manage.PaneRow
import dev.glassworks.pane.NOT_RUNNING
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.CoreSettings
import dev.glassworks.update.Optimization
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.PageShell.Look
import org.junit.Assume.assumeTrue
import org.junit.Test
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.UrlConnectionPoster
import java.io.File

/**
 * The Manage page (#33) as the real server answers it, with a signed-in fake browser, plus the QR pages
 * it links with: HTML files to render at desktop and phone width, dark and light
 * (tools in the #33 trail). Illustrative values only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*ManagePageMockups*' -Ps1MockupDir=<dir>
 */
class ManagePageMockups {
    private fun save(name: String, r: HttpResponse) {
        val out = File(System.getProperty("s1.mockupDir")!!, "manage").apply { mkdirs() }
        File(out, "$name.html").writeBytes(r.body)
    }

    @Test fun aboutOptimization() {
        assumeTrue(System.getProperty("s1.mockupDir") != null)
        val f = ManageFixture()
        val about = SettingsSection("about", "About", listOf(
            SettingsItem.Info({ "Glassworks 1.3.0-beta.2" }, { "" }),
            SettingsItem.Info({ CoreSettings.LICENCES_TITLE }, { "" }),
            SettingsItem.Info({ CoreSettings.STAR_TITLE }, { "${CoreSettings.STAR_DETAIL}\n${CoreSettings.STAR_ADDRESS}" }),
        ))
        f.statusFn = { f.status.copy(gitCommit = "460e9b30e6e1faed8b0e8a10d45084bc848b6bd2",
            sections = f.status.sections + about, about = f.status.about.drop(1) + listOf(
            "Engine" to "Vitro", "License" to "MPL-2.0 and MIT", "Source" to "github.com/GlassworksHQ/glassworks",
        )) }
        val b = f.Browser().also { it.signInWithHa() }
        save("optimized-before", b.get("/about"))
        f.optimization = Optimization.NO
        save("optimized-previous", b.get("/about"))
        f.canOptimize = true
        for (state in Optimization.entries) {
            f.optimization = state
            save("optimized-${state.name.lowercase()}", b.get("/about"))
        }
        f.optimization = Optimization.NO
        f.attempted = true
        save("optimized-after", b.get("/about"))
        f.optimization = Optimization.INCONCLUSIVE
        f.optimizationFailed = true
        save("optimized-failed", b.get("/about"))
        f.optimizationFailed = false
        f.attempted = false
        try {
            for (language in listOf("de", "pl")) {
                dev.glassworks.i18n.Language.setProfile(language)
                for (state in listOf(Optimization.NO, Optimization.INCONCLUSIVE)) {
                    f.optimization = state
                    save("optimized-${state.name.lowercase()}-$language", b.get("/about"))
                }
            }
        } finally {
            dev.glassworks.i18n.Language.reset()
        }
    }

    /** What an action says afterward, an update under way, a saved password's sheet, a panel nobody added yet, and the phone's menu in German. */
    @Test
    fun noticesAndSheets() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", System.getProperty("s1.mockupDir") != null)
        val f = ManageFixture()
        val b = f.Browser().also { it.signInWithHa() }
        save("30-failed", b.get("/?done=failed"))
        save("31-reboot", b.get("/?done=reboot"))
        f.update = PanelUpdate("1.3.0", installing = true)
        save("32-installing", b.get("/"))
        f.update = null
        val camera = SettingsSection("camera", "Camera", listOf(SettingsItem.SignIn("Stream sign-in", { true }, { "viewer" }) { _, d -> d(null) }))
        f.statusFn = { f.status.copy(sections = f.status.sections + camera) }
        save("33-password", b.get("/camera?edit=Stream+sign-in"))
        f.statusFn = null
        val notAdded = AppManage.haTile("http://homeassistant.local:8123", connected = false, seen = false, signInMissing = false)
        f.statusFn = { f.status.copy(tiles = listOf(notAdded) + f.status.tiles.drop(1)) }
        save("35-not-added", b.get("/"))
        f.statusFn = null
        for (language in listOf("de", "fr", "es")) {
            dev.glassworks.i18n.Language.setProfile(language)
            try {
                if (language == "de") save("34-menu-de", b.get("/"))
                save("30-failed-$language", b.get("/?done=failed"))
                save("31-reboot-$language", b.get("/?done=reboot"))
                f.statusFn = { f.status.copy(sections = f.status.sections + camera) }
                save("33-password-$language", b.get("/camera?edit=Stream+sign-in"))
                f.statusFn = null
            } finally {
                dev.glassworks.i18n.Language.reset()
            }
        }
    }

    /** An MCP client's sign-in ([ManageOAuth]), and the MCP Server's page with Add to Home Assistant and Create a token. */
    @Test
    fun mcpSignIn() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", System.getProperty("s1.mockupDir") != null)
        val f = ManageFixture()
        f.shardDiagnosticsList = listOf(ShardDiagnostic("mcp", "MCP Server", "1.1.0", enabled = true, running = true,
            snapshot = ShardDiagnostic.Snapshot(1, "ok", "listening", mapOf("listening" to "true", "port" to "8100", "sign_in" to "oauth"))))
        val s = f.status
        f.status = PanelStatus(name = s.name, frame = s.frame, version = s.version, uptimeMs = s.uptimeMs, haBase = s.haBase, tiles = s.tiles, panes = s.panes, about = s.about,
            sections = s.sections + SettingsSection("shard_mcp", "MCP Server", listOf(
                SettingsItem.Note { "Endpoint: http://192.0.2.40:8100/mcp" },
                SettingsItem.Note { "Apps sign in through your browser. See and revoke them in Manage → Security." },
            )))
        val b = f.Browser().also { it.signInWithHa() }
        val csrf = b.csrf()
        save("20-mcp-page", b.get("/shard_mcp"))
        val form = mapOf("csrf" to csrf, "from" to "mcp", "service" to "mcp", "name" to "Backup script", "scope.diagnostics" to "1")
        save("21b-mcp-token-refused", b.post("/security/clients/create", form - "scope.diagnostics"))
        save("21-mcp-token", b.follow(b.post("/security/clients/create", form)))
        val app = org.json.JSONObject(b.postJson(ManageOAuth.REGISTER, """{"client_name":"T3 Code","redirect_uris":["http://127.0.0.1:41000/callback"]}""").text())
        fun ask() = b.get(ManageOAuth.AUTHORIZE + "?response_type=code&code_challenge_method=S256&code_challenge=" + HaSignIn.challenge("v".repeat(50)) +
            "&scope=diagnostics%20settings%20actions%20screen&redirect_uri=http%3A%2F%2F127.0.0.1%3A41000%2Fcallback&client_id=" + app.getString("client_id")).headers["Location"]!!
        val page = ask()
        save("22-mcp-connect", b.get(page))
        save("23-mcp-connected", b.post(ManageOAuth.APPROVE, mapOf("csrf" to csrf, "request" to page.substringAfter("request="), "answer" to "connect", "scope.diagnostics" to "1")))
        save("24-mcp-security", b.get("/security"))
        // An action after Home Assistant ended the sign-in: Continue, in place (no sign-out first).
        b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf))
        f.monoMs += ManageServer.CONFIRM_MS + 1
        save("25-continue", b.post("/action/reboot", mapOf("csrf" to csrf)))
    }

    /** Pending API client approval cards on Manage → Security: one request, two at once (with MCP), code sign-in, German, Polish, and long/RTL names. */
    @Test
    fun clientApproval() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", System.getProperty("s1.mockupDir") != null)
        val f = ManageFixture()
        val b = f.Browser(ua = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
            .also { it.signInWithHa(remember = false) }
        f.Browser(ua = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1")
            .signInWithHa(remember = true)
        f.clients.create("Home CLI", setOf(ManageScope.DIAGNOSTICS, ManageScope.SETTINGS), "Alex", f.haBase)
        val enroll1 = b.postJson(
            ManageApi.CLIENTS_ENROLL,
            """{"name":"Claude Code","scopes":["screen","diagnostics","actions"]}""",
        )
        org.junit.Assert.assertEquals(202, enroll1.status)
        f.now += PendingEnrollments.ENROLL_TTL_MS - 4 * 60_000L
        save("26-security-client-pending", b.get("/security"))

        dev.glassworks.i18n.Language.setProfile("de")
        try {
            save("26d-security-client-de", b.get("/security"))
            dev.glassworks.i18n.Language.setProfile("pl")
            save("26e-security-client-pl", b.get("/security"))
        } finally {
            dev.glassworks.i18n.Language.reset()
        }

        val codeBrowser = f.Browser(remote = "192.0.2.78").apply {
            get("/")
            post("/manage/code", mapOf("next" to "/"))
            post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        }
        save("26c-security-client-code-signin", codeBrowser.get("/security"))

        val enroll2 = b.postJson(
            ManageApi.CLIENTS_ENROLL,
            """{"name":"T3 Code","scopes":["diagnostics","settings"],"service":"mcp"}""",
        )
        org.junit.Assert.assertEquals(202, enroll2.status)
        save("26b-security-client-two", b.get("/security"))

        val edge = ManageFixture()
        val eb = edge.Browser().also { it.signInWithHa(remember = false) }
        org.junit.Assert.assertEquals(
            202,
            eb.postJson(
                ManageApi.CLIENTS_ENROLL,
                """{"name":"${"VeryLongUnbrokenClientNameWithoutSpaces".repeat(2).take(64)}","scopes":["diagnostics","software"]}""",
            ).status,
        )
        org.junit.Assert.assertEquals(
            202,
            eb.postJson(
                ManageApi.CLIENTS_ENROLL,
                """{"name":"وكيل المنزل الذكي","scopes":["diagnostics","actions"]}""",
            ).status,
        )
        edge.now += PendingEnrollments.ENROLL_TTL_MS - 4 * 60_000L
        save("26f-security-client-edge", eb.get("/security"))

        val foreign = ManageFixture()
        val fb = foreign.Browser().also { it.signInWithHa(remember = false) }
        org.junit.Assert.assertEquals(
            202,
            fb.postJson(
                ManageApi.CLIENTS_ENROLL,
                """{"name":"Home Bridge","scopes":["diagnostics","settings"],"service":"ha-helper","expires_in":7776000}""",
            ).status,
        )
        foreign.now += PendingEnrollments.ENROLL_TTL_MS - 4 * 60_000L
        save("26g-security-client-foreign", fb.get("/security"))
    }

    @Test
    fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", System.getProperty("s1.mockupDir") != null)
        val ha = "http://homeassistant.local:8123"
        val signIn = SignInServer(0, { ha }, HaTokenClient(UrlConnectionPoster()), { _, _ -> })
        val f = ManageFixture(qrPages = { req ->
            // The QR flow's done page, as /callback draws it after a sign-in.
            val r = if (req.path == "/callback") SignInServer.page(200, "Panel signed in", "It's loading your dashboard now. You can close this page.",
                Look.DONE, tile = SignInServer.haTile(ha, dot = true), footHtml = SignInServer.MANAGE_FOOT)
            else signIn.handle(SignInServer.Request(req.method, req.path, req.query, req.headers))
            HttpResponse(r.status, r.headers, r.body)
        })
        val t = f.now
        listOf(
            Triple(9 * 3600_000L + 41 * 60_000 + 7_000, LogEntry.Level.INFO, "Voice" to "Wake word heard (0.82)"),
            Triple(9 * 3600_000L + 41 * 60_000 + 6_000, LogEntry.Level.INFO, "App" to "Reloaded the dashboard"),
            Triple(9 * 3600_000L + 38 * 60_000 + 52_000, LogEntry.Level.WARNING, "Radio" to "ZHA reconnected after 4 s"),
            Triple(9 * 3600_000L + 38 * 60_000 + 48_000, LogEntry.Level.WARNING, "Radio" to "ZHA disconnected"),
            Triple(9 * 3600_000L + 12 * 60_000 + 30_000, LogEntry.Level.INFO, "Music" to "Sendspin stream started, FLAC 48 kHz"),
            Triple(8 * 3600_000L + 2 * 60_000 + 11_000, LogEntry.Level.INFO, "Screen" to "Woke: someone near (0.9 m)"),
            Triple(3 * 3600_000L + 14 * 60_000 + 55_000, LogEntry.Level.ERROR, "Wi-Fi" to "Lost the network for 12 s"),
            Triple(3 * 3600_000L + 14 * 60_000 + 43_000, LogEntry.Level.INFO, "Wi-Fi" to "Reconnected to Example Wi-Fi"),
        ).reversed().forEach { (ago, level, st) -> f.log.append(LogEntry(t - (10 * 3600_000L - ago), level, st.first, st.second)) }

        val anon = f.Browser()
        save("01-sign-in", anon.get("/"))
        f.haBase = null
        save("01b-sign-in-no-ha", f.Browser().get("/"))
        f.haBase = "http://192.0.2.10:8123"
        anon.post("/manage/code", mapOf("next" to "/"))
        save("01c-code-sign-in", anon.get("/manage/code?next=%2F&remember=1"))

        val b = f.Browser()
        b.signInWithHa()
        f.Browser(ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36").signInWithHa(remember = false)
        save("02-overview", b.get("/"))
        save("02b-overview-notice", b.get("/?done=restart"))
        save("03-pane-voice", b.get("/assist"))
        save("04-pane-radio", b.get("/radio"))
        save("05-dashboard", b.get("/dashboard"))
        save("06-log", b.get("/log"))
        save("06b-log-warnings", b.get("/log?level=warning"))
        save("07-security", b.get("/security"))
        save("07b-reboot-confirm", b.post("/action/reboot", mapOf("csrf" to b.csrf())))
        val codeBrowser = f.Browser(remote = "192.0.2.78").apply {
            get("/")
            f.now += 31_000
            post("/manage/code", mapOf("next" to "/"))
            post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
            f.now += 31_000
        }
        codeBrowser.post("/action/reboot", mapOf("csrf" to codeBrowser.csrf()))
        save("07b-reboot-code", codeBrowser.get("/confirm/reboot"))
        // #33: the Security section's rows (the app's CoreSettings has the same), then the reset's question and its code (for an offline code session).
        val security = SettingsSection(ManagePages.SECURITY, "Security", listOf(
            SettingsItem.Action(dev.glassworks.settings.CoreSettings.SETUP_OVER_NETWORK, { "Open until 10:12. Open http://192.0.2.40:8099/setup on a computer on this network." }, "Allow", needsCode = true) { d -> d(null) },
            SettingsItem.Action(dev.glassworks.settings.CoreSettings.CLOSE_SETUP, { "Open until 10:12. Closing it ends setup on any computer that paired." }, "Close", needsCode = true) { d -> d(null) },
            SettingsItem.Action(dev.glassworks.settings.FactoryReset.TITLE, { dev.glassworks.settings.FactoryReset.DETAIL }, dev.glassworks.settings.FactoryReset.LABEL,
                SettingsItem.Confirm("${dev.glassworks.settings.FactoryReset.TITLE}?", dev.glassworks.settings.FactoryReset.CONFIRM_DETAIL, dev.glassworks.settings.FactoryReset.CONFIRM_ACTION),
                needsCode = true) { d -> d(null) },
        ))
        f.statusFn = { f.status.copy(sections = f.status.sections + security) }
        save("07c-security-actions", b.get("/security"))
        f.now += 31_000
        fun reset(browser: ManageFixture.Browser, extra: Map<String, String> = emptyMap()) = browser.post("/settings", mapOf("csrf" to browser.csrf(), "section" to security.id,
            "key" to dev.glassworks.pane.SettingsChange.changeable(security).first { it.second === security.items[2] }.first, "value" to SettingsItem.Action.RUN) + extra)
        val question = reset(codeBrowser)
        save("07d-reset-question", question)
        save("07e-reset-code", reset(codeBrowser, mapOf("answer" to question.answer()!!)))
        f.statusFn = null
        save("08-about", b.get("/about"))
        save("09-wall-base", b.get("/wall-base"))
        // #466: All panels as the server draws it; panels-shots.mjs runs its script against fakes.
        val panels = b.get("/panels")
        save("13-all-panels", panels)
        File(System.getProperty("s1.mockupDir")!!, "manage/13-all-panels.csp").writeText(panels.headers.getValue("Content-Security-Policy"))
        // This panel's screen, off until Security allows it; remote-shots.mjs runs its script against a fake panel.
        save("14-remote-off", b.get(ManageRemote.PATH))
        f.remoteAllowed = true
        val remote = b.get(ManageRemote.PATH)
        save("14-remote", remote)
        File(System.getProperty("s1.mockupDir")!!, "manage/14-remote.csp").writeText(remote.headers.getValue("Content-Security-Policy"))
        // The Overview for someone who may watch; overview-shots.mjs runs its script against a fake panel.
        val live = b.get("/")
        save("17-overview-live", live)
        File(System.getProperty("s1.mockupDir")!!, "manage/17-overview-live.csp").writeText(live.headers.getValue("Content-Security-Policy"))
        // The QR flow and back: the done page offers Manage; signed in, every QR page's header leads back.
        save("10-qr-done", anon.get("/callback"))
        save("10b-qr-done-signed-in", b.get("/callback"))
        save("10c-qr-sign-in-signed-in", b.get("/signin"))
        save("10d-qr-sign-in", anon.get("/signin"))

        // #243: a long HA user name in the nav's foot (made up). The phone's menu, open, shows the same foot.
        f.user = dev.glassworks.manage.HaUser("Alexandra Montgomery-Fitzgerald", isAdmin = true)
        val long = f.Browser()
        long.signInWithHa()
        val page = long.get("/")
        save("12-long-name", page)
        val open = page.text().replace("<details class=\"menu\">", "<details class=\"menu\" open>")
        org.junit.Assert.assertNotEquals("the phone's menu opened in the mock-up", page.text(), open)
        save("12b-long-name-menu", HttpResponse(page.status, page.headers, open.toByteArray()))
        f.user = dev.glassworks.manage.HaUser("Alex", isAdmin = true)

        // #67: every pane has its on/off. Music off; Time zone and Diagnostics have only their switch.
        val on = SettingsItem.Switch("Time zone", "Keeps the zone Aqara resets at boot", { true }) { _, d -> d(null) }
        f.status = f.status.copy(
            panes = f.status.panes.map { if (it.id == "sendspin") it.copy(state = PaneState(PaneState.Kind.OFF, "Turned off")) else it } + listOf(
                PaneRow("time-zone", "Time zone", PaneState(PaneState.Kind.RUNNING, "Keeps the zone Aqara resets at boot", "On"), "time-zone"),
                PaneRow("diagnostics", "Diagnostics", PaneState(PaneState.Kind.RUNNING, "CPU, temperature, memory and Wi-Fi in Home Assistant", "On"), "diagnostics"),
            ),
            sections = f.status.sections + SettingsSection("time-zone", "Time zone", listOf(SettingsItem.Note { NOT_RUNNING }), master = on),
        )
        // Each pane with its switch, as on a real panel.
        val plain = f.status
        val panes = f.status.panes.map { it.copy(sectionId = it.sectionId ?: it.id) }
        f.status = f.status.copy(panes = panes, sections = panes.map { p ->
            val old = f.status.sections.firstOrNull { it.id == p.sectionId }
            SettingsSection(p.sectionId!!, p.title, old?.items.orEmpty(), master = SettingsItem.Switch(p.title, p.state.detail, { p.state.kind != PaneState.Kind.OFF && p.id != "wall-base" }) { _, d -> d(null) },
                unavailable = { p.state.detail.takeIf { p.id == "wall-base" } })
        } + f.status.sections.filter { s -> panes.none { it.sectionId == s.id } })
        save("11-overview-panes-on-off", b.get("/"))
        // #4449: something's wrong, and in German with the texts the catalogs have.
        val fine = f.status
        f.status = fine.copy(panes = fine.panes.map { if (it.id == "radio") it.copy(state = PaneState(PaneState.Kind.PROBLEM, "Zigbee coordinator (TCP) · ZHA disconnected")) else it })
        save("15-overview-problem", b.get("/"))
        // The radio's switch asks first: the question over the page, with the sidebar beside it.
        f.status = fine.copy(sections = fine.sections.map { if (it.id == "radio") SettingsSection("radio", it.title, it.items, master = SettingsItem.Switch(it.title, "", { true },
            confirm = { SettingsItem.Confirm("Turn the radio off?", "Zigbee devices stop responding until it's on again.", "Turn off") }) { _, d -> d(null) }) else it })
        save("16-ask-from-overview", b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "radio", "key" to dev.glassworks.pane.SettingsChange.MASTER, "value" to "off", "from" to "overview")))
        f.status = fine.copy(panes = fine.panes.map { if (it.id == "radio") it.copy(state = PaneState(PaneState.Kind.PROBLEM, "Zigbee coordinator (TCP) · ZHA disconnected")) else it })
        dev.glassworks.i18n.Language.setProfile("de")
        try {
            save("15b-overview-problem-de", b.get("/"))
            f.status = fine
            save("15c-overview-de", b.get("/"))
        } finally {
            dev.glassworks.i18n.Language.reset()
        }
        f.status = plain
        save("11b-pane-off", b.get("/sendspin"))
        save("11c-pane-switch-only", b.get("/time-zone"))

        // #435: "Allow a new computer", on a panel whose app may answer adb (the Mirror's). Made-up keys.
        fun key(seed: Int, name: String): dev.glassworks.manage.AdbKey {
            val bytes = kotlin.random.Random(seed).nextBytes(524).also { it[0] = 64; it[1] = 0; it[2] = 0; it[3] = 0 }
            return dev.glassworks.manage.AdbKey.parse(java.util.Base64.getEncoder().encodeToString(bytes) + " " + name)!!
        }
        val computers = dev.glassworks.manage.AdbComputers(File(f.dir, "adb-computers.json"), allow = { null }, event = {}, clock = { t })
        val u = ManageFixture(usb = dev.glassworks.manage.ManageUsbDebugging(computers, dev.glassworks.manage.ManagePages(clock = { t })::time, {}))
        u.now = t
        val listed = key(7, "sam@desktop")
        computers.asked(listed)
        computers.allowAsking(listed.fingerprint, remember = true, who = "Alex")
        computers.asked(key(8, "alex@laptop"))
        val ub = u.Browser().apply { signInWithHa() }
        save("13-security-allow-computer", ub.get("/security"))
        save("13b-security-changed", ub.get("/security?usb=changed"))
        val uc = u.Browser().apply {
            get("/")
            post("/manage/code", mapOf("next" to "/"))
            post("/manage/code", mapOf("next" to "/", "code" to u.shown.last()!!.code))
        }
        save("13c-security-code-sign-in", uc.get("/security"))
        ub.post(dev.glassworks.manage.ManageUsbDebugging.ALLOW, mapOf("csrf" to ub.csrf(), "fingerprint" to key(8, "alex@laptop").fingerprint, "remember" to "1"))
        save("13d-security-allowed", ub.get("/security?usb=allowed"))
        // Android refused: the computer still asks. Another computer waits, or none does.
        computers.asked(key(9, "jo@laptop"))
        save("13e-security-refused", ub.get("/security?usb=refused"))
        save("13f-security-not-waiting", ub.get("/security?usb=notwaiting"))

        // The S1: its frame agent keeps adb_keys, so Kiln's key is listed. A fake
        // agent's files, made-up keys.
        val pub = File(f.dir, "s1-adb-pub").apply { mkdirs() }
        fun line(kind: String, k: dev.glassworks.manage.AdbKey) = "$kind ${k.fingerprint} ${k.base64} ${k.name}\n"
        val asking = key(10, "alex@laptop")
        File(pub, "adb-asking").writeText("${t / 1000} ${asking.fingerprint} ${asking.base64} ${asking.name}\n")
        File(pub, "adb-keys").writeText(line("installer", key(11, "kiln@glassworks")) + line("added", key(12, "sam@desktop")))
        File(pub, "adb-net").writeText("off 0 none 0 0\n")
        // The agent's adbd key check: on (the list decides), then still off (until the next restart, or not loaded).
        var auth = "on"
        var agent = "ok"
        var net = "off"
        var upSec = 1000L
        val s1 = dev.glassworks.s1.manage.S1AdbComputers(pub, File(f.dir, "s1-adb/request"), File(f.dir, "s1-adb/notes.json"), {}, clock = { t },
            authStatus = { auth }, agentStatus = { agent }, netStatus = { net }, uptimeSec = { upSec })
        val s = ManageFixture(usb = dev.glassworks.manage.ManageUsbDebugging(s1, dev.glassworks.manage.ManagePages(clock = { t })::time, {}, panelAddress = { "192.0.2.40" }))
        s.now = t
        val sb = s.Browser().apply { signInWithHa() }
        save("13g-security-s1-allow-computer", sb.get("/security"))
        // Network ADB active (timed: 30 mins remaining)
        File(pub, "adb-net").writeText("on 5556 timed ${upSec + 1800} ${t / 1000 + 1800}\n")
        net = "on 5556 until ${t / 1000 + 1800}"
        save("13k-security-network-adb-active-timed", sb.get("/security?net=enabled"))
        // Network ADB active (Until disabled)
        File(pub, "adb-net").writeText("on 5556 forever 0 0\n")
        net = "on 5556 forever"
        save("13l-security-network-adb-active-forever", sb.get("/security"))
        // Network ADB blocked (auth off / after restart)
        File(pub, "adb-net").writeText("blocked 0 none 0 0 adb key check is not active yet\n")
        net = "blocked: adb key check is not active yet"
        auth = "on after a restart"
        save("13h-security-s1-check-after-restart", sb.get("/security"))
        auth = "off: Magisk loads no modules here"
        save("13i-security-s1-check-off", sb.get("/security"))
        // A frame bundle whose agent doesn't keep the computers (older), or an agent not started yet.
        agent = ""
        net = ""
        save("13j-security-s1-no-agent", sb.get("/security"))
    }
}
