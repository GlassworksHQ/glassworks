package dev.glassworks.s1.manage

import dev.glassworks.manage.AgentAdbComputers
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.NetworkAdb
import dev.glassworks.manage.UsbComputers
import java.io.File

/**
 * The computers the S1 lets in over USB or Network ADB, kept by its frame agent in `adb_keys`
 * (glassworks_agent.sh / frame-agent/glassworks_agent_lib.sh), plus opt-in Network ADB (port 5556).
 * Delegates directly to the shared [AgentAdbComputers].
 */
class S1AdbComputers private constructor(
    private val delegate: AgentAdbComputers,
) : UsbComputers by delegate, NetworkAdb by delegate {
    constructor(
        pub: File,
        request: File,
        notes: File,
        event: (String) -> Unit,
        clock: () -> Long = System::currentTimeMillis,
        /** How long a question shows on the page: the agent's own limit (ADB_TTL). */
        askingMs: Long = 10 * 60_000L,
        /** How long Allow, Remove, or Network ADB waits for the agent: a loop, Android's answer (2 s) and some room. */
        answerMs: Long = 15_000L,
        pollMs: Long = 200L,
        /** The agent's adbd key check ([AUTH]): "on" when adbd checks keys, so the list decides who gets in. */
        authStatus: () -> String = { AppManage.prop(AUTH) },
        /** The agent's own status ([STATUS]): empty when this panel's agent doesn't keep the computers, or hasn't started. */
        agentStatus: () -> String = { AppManage.prop(STATUS) },
        /** The agent's Network ADB status ([NETWORK]): empty when the agent predates Network ADB. */
        netStatus: () -> String = { AppManage.prop(NETWORK) },
        /** Monotonic uptime in seconds for timed Network ADB lease countdowns. */
        uptimeSec: () -> Long = { runCatching { android.os.SystemClock.elapsedRealtime() / 1000L }.getOrElse { System.nanoTime() / 1_000_000_000L } },
    ) : this(
        AgentAdbComputers(
            pub = pub,
            request = request,
            notes = notes,
            event = event,
            clock = clock,
            askingMs = askingMs,
            answerMs = answerMs,
            pollMs = pollMs,
            authStatus = authStatus,
            agentStatus = agentStatus,
            netStatus = netStatus,
            uptimeSec = uptimeSec,
        ),
    )

    companion object {
        /** The frame agent's files for the app (glassworks_agent.sh, `PUB_DIR`). */
        const val PUB = AgentAdbComputers.PUB

        /** The request, relative to the app's files dir: the agent's APP_ADB_REQ. */
        const val REQUEST = AgentAdbComputers.REQUEST

        /** The agent's status: set once it keeps the computers (S1Names: the loader's agent only). */
        const val STATUS = AgentAdbComputers.STATUS

        /** The agent's adbd key check (glassworks_agent.sh, "adbd checks keys"). */
        const val AUTH = AgentAdbComputers.AUTH

        /** The agent's Network ADB status (frame-agent/glassworks_agent_lib.sh). */
        const val NETWORK = AgentAdbComputers.NETWORK

        /** The same notes as a generic panel's ([AgentAdbComputers]), in the panel's language. */
        val AUTH_AFTER_RESTART: String get() = AgentAdbComputers.AUTH_AFTER_RESTART
        val AGENT_MISSING: String get() = AgentAdbComputers.AGENT_MISSING
        val AUTH_OFF: String get() = AgentAdbComputers.AUTH_OFF
    }
}
