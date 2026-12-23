package com.ankita.companion.ui

import android.content.Context
import com.ankita.companion.AnkitaApiClient
import com.ankita.companion.AutomationControlSnapshot
import com.ankita.companion.ServerHealthStatus

/**
 * Primary top-level destinations for the unified ANKITA AI Jetpack Compose shell.
 * Zero external navigation dependency required.
 */
enum class AnkitaDestination(
    val route: String,
    val label: String,
    val subtitle: String,
    val isPrimary: Boolean = true
) {
    HOME(
        route = "home",
        label = "Home",
        subtitle = "Dashboard, Device Health & Safety"
    ),
    CHAT(
        route = "chat",
        label = "Chat",
        subtitle = "AI Chat & Encrypted History"
    ),
    VOICE(
        route = "voice",
        label = "Voice",
        subtitle = "Live Voice Assistant & Wake Word"
    ),
    RESEARCH(
        route = "research",
        label = "Research",
        subtitle = "Web Search & Deep Research"
    ),
    CONTROL(
        route = "control",
        label = "Control",
        subtitle = "Providers, Companion & Settings"
    );

    companion object {
        val primaryDestinations: List<AnkitaDestination> = entries.filter { it.isPrimary }

        fun fromRoute(route: String?): AnkitaDestination =
            entries.firstOrNull { it.route.equals(route?.trim(), ignoreCase = true) } ?: HOME
    }
}

/**
 * Secondary sub-destinations inside [AnkitaDestination.CONTROL].
 */
enum class ControlSection(
    val route: String,
    val label: String,
    val parent: AnkitaDestination = AnkitaDestination.CONTROL
) {
    PROVIDERS("control/providers", "AI Providers"),
    API_SETTINGS("control/api", "API Settings"),
    COMPANION("control/companion", "Companion"),
    SETTINGS("control/settings", "Safety & Settings");

    companion object {
        fun fromRoute(route: String?): ControlSection =
            entries.firstOrNull { it.route.equals(route?.trim(), ignoreCase = true) } ?: COMPANION
    }
}

/**
 * Pure-JVM layout breakpoint & navigation helpers (directly unit-testable).
 */
object AnkitaLayoutPolicy {
    const val TABLET_BREAKPOINT_DP = 720

    fun isTabletWide(widthDp: Int): Boolean = widthDp >= TABLET_BREAKPOINT_DP

    fun isTabletWide(widthDp: Float): Boolean = widthDp >= TABLET_BREAKPOINT_DP.toFloat()

    fun parentOf(section: ControlSection): AnkitaDestination = section.parent

    fun safetyBadgeLabel(controlState: AutomationControlSnapshot): String = when {
        controlState.emergencyStopped -> "EMERGENCY STOP"
        controlState.paused -> "PAUSED"
        else -> "ACTIVE"
    }

    fun canUseAiChat(controlState: AutomationControlSnapshot): Boolean =
        !controlState.emergencyStopped

    fun canRunDeviceAutomation(controlState: AutomationControlSnapshot): Boolean =
        !controlState.isExecutionBlocked
}

/**
 * Immutable navigation state for the unified ANKITA AI shell.
 */
data class AnkitaNavigationState(
    val selectedDestination: AnkitaDestination = AnkitaDestination.HOME,
    val selectedControlSection: ControlSection = ControlSection.COMPANION
) {
    fun navigateTo(destination: AnkitaDestination): AnkitaNavigationState =
        copy(selectedDestination = destination)

    fun navigateToControl(section: ControlSection): AnkitaNavigationState =
        copy(selectedDestination = AnkitaDestination.CONTROL, selectedControlSection = section)
}

/**
 * Live backend connectivity state derived from an off-main-thread [AnkitaApiClient.fetchHealth] probe.
 */
enum class BackendHealthUiState(val label: String) {
    NOT_CONFIGURED("Not configured"),
    CHECKING("Checking..."),
    ONLINE("Online"),
    OFFLINE("Offline")
}

/**
 * Pure-JVM state transition helper for [AnkitaShellStatus] health probes.
 */
object AnkitaHealthStatePolicy {
    fun resolve(
        configuredBaseUrl: String?,
        checking: Boolean,
        health: ServerHealthStatus?
    ): BackendHealthUiState = when {
        configuredBaseUrl.isNullOrBlank() -> BackendHealthUiState.NOT_CONFIGURED
        checking && health == null -> BackendHealthUiState.CHECKING
        health?.ok == true -> BackendHealthUiState.ONLINE
        else -> BackendHealthUiState.OFFLINE
    }

    fun applyHealthToShell(
        current: AnkitaShellStatus,
        configuredBaseUrl: String?,
        checking: Boolean,
        health: ServerHealthStatus?
    ): AnkitaShellStatus {
        val nextState = resolve(configuredBaseUrl, checking, health)
        return current.copy(
            backendOnline = nextState == BackendHealthUiState.ONLINE,
            healthState = nextState,
            activeProviderName = if (nextState == BackendHealthUiState.ONLINE) {
                health?.activeProviderName?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        )
    }
}

/**
 * Lightweight UI summary shown in the global shell header.
 */
data class AnkitaShellStatus(
    val activeProviderName: String? = null,
    val backendOnline: Boolean = false,
    val remoteBridgeEnabled: Boolean = false,
    val savedSessionCount: Int = 0,
    val healthState: BackendHealthUiState = BackendHealthUiState.NOT_CONFIGURED
)

/**
 * Process-scoped holder for [AnkitaApiClient] so Activity rotation / split-screen resizing
 * on tablets never recreates the HTTP client or leaks its cancel executor.
 *
 * Holds zero Activity Context references (always uses `context.applicationContext`).
 */
object AnkitaApiClientHolder {
    private val lock = Any()

    @Volatile
    private var instance: AnkitaApiClient? = null

    fun get(context: Context): AnkitaApiClient {
        instance?.let { return it }
        return synchronized(lock) {
            instance ?: AnkitaApiClient(context.applicationContext).also { created ->
                instance = created
            }
        }
    }

    fun peek(): AnkitaApiClient? = instance

    fun cancelActive() {
        instance?.cancelActive()
    }

    fun clearAdminSession() {
        instance?.clearAdminSession()
    }

    /**
     * Shuts down the shared client only when the owning application lifecycle ends.
     */
    fun shutdown() {
        val toClose = synchronized(lock) {
            val prev = instance
            instance = null
            prev
        }
        toClose?.shutdown()
    }
}
