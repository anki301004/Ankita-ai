package com.ankita.companion

import android.content.Context

/**
 * Classification result for deciding whether a user command should execute directly
 * in-process on Android or be routed to the ANKITA AI backend (`/api/chat` / `/api/research/deep`).
 */
enum class CommandRouteKind {
    LOCAL_DEVICE_ACTION,
    AI_CHAT,
    BLOCKED_SAFETY
}

data class CommandRouteDecision(
    val kind: CommandRouteKind,
    val normalizedInput: String,
    val reason: String
)

sealed class DeviceRouteExecutionResult {
    data class HandledLocally(val ok: Boolean, val message: String) : DeviceRouteExecutionResult()
    data class DelegateToAi(val prompt: String) : DeviceRouteExecutionResult()
    data class BlockedBySafety(val message: String) : DeviceRouteExecutionResult()
}

/**
 * Pure-JVM command classifier for the unified ANKITA AI app.
 * Replaces cross-app localhost bridge routing (`127.0.0.1:8765`) for on-device actions.
 */
object DeviceCommandRouterLogic {

    private val LOCAL_EXACT = setOf(
        "back", "home", "recents", "mute", "silent", "screenshot",
        "battery", "device status", "torch", "flashlight",
        "torch on", "torch off", "flashlight on", "flashlight off",
        "light on", "light off", "scroll down", "scroll up",
        "volume up", "volume down", "lock screen", "lock phone",
        "wifi", "wi-fi", "bluetooth", "notifications", "quick settings"
    )

    private val LOCAL_PREFIXES = listOf(
        "open ", "kholo ", "navigate to ", "scroll down", "scroll up",
        "go back", "peeche jao", "go home", "recent apps",
        "volume up", "volume down", "awaaz badhao", "awaaz kam",
        "take screenshot", "show notification", "open notification",
        "open quick settings", "toggle torch", "turn on torch", "turn off torch",
        "turn on flashlight", "turn off flashlight", "turn on wifi", "turn off wifi",
        "open wifi", "open bluetooth"
    )

    private val NON_DEVICE_OPEN_PHRASES = listOf(
        "open source", "open-source", "open ended", "open-ended",
        "open mind", "open minded", "open-minded", "open question",
        "open book", "open door", "open letter", "open secret",
        "open market", "open world", "open ai", "open api",
        "open standard", "open data", "open access", "open education",
        "open loop", "open system", "open circuit", "open channel",
        "open house", "open mic", "open air", "open road",
        "open sky", "open space", "open water", "open sea",
        "open field", "open forum", "open ticket", "open issue",
        "open pr", "open pull request", "open position", "open account",
        "open enrollment", "open university", "open exam", "open discussion",
        "open debate", "open problem", "open research", "open notebook",
        "open science", "open weight", "open weights", "open model",
        "open models", "open llm", "open chat", "open conversation",
        "open text", "open string", "open interval", "open set",
        "open a ", "open an "
    )

    private val NON_DEVICE_OPEN_MARKERS = listOf(
        " about ", " how ", " why ", " what ", " vs ", " versus ",
        " explain", " meaning", " definition", " difference",
        " example", " examples", " tutorial", " guide", " of ", " for ", " in "
    )

    private val TURN_ON_TORCH_REGEX = Regex("^(?:turn|switch)\\s+on\\s+(?:the\\s+)?torch(?:\\s+please)?$")
    private val TURN_OFF_TORCH_REGEX = Regex("^(?:turn|switch)\\s+off\\s+(?:the\\s+)?torch(?:\\s+please)?$")
    private val TURN_ON_FLASHLIGHT_REGEX = Regex("^(?:turn|switch)\\s+on\\s+(?:the\\s+)?flashlight(?:\\s+please)?$")
    private val TURN_OFF_FLASHLIGHT_REGEX = Regex("^(?:turn|switch)\\s+off\\s+(?:the\\s+)?flashlight(?:\\s+please)?$")

    private fun isLikelyAppOpenCommand(clean: String, rawInput: String): Boolean {
        if (rawInput.contains('?')) return false
        if (clean.startsWith("open wifi") || clean.startsWith("open bluetooth") ||
            clean.startsWith("open notification") || clean.startsWith("open quick settings")
        ) {
            return true
        }
        val prefix = when {
            clean.startsWith("open ") -> "open "
            clean.startsWith("kholo ") -> "kholo "
            else -> return false
        }
        if (prefix == "open " && NON_DEVICE_OPEN_PHRASES.any { clean.startsWith(it) }) {
            return false
        }
        val target = clean.removePrefix(prefix).removePrefix("the ").trim()
        if (target.isEmpty()) return false
        if (NON_DEVICE_OPEN_MARKERS.any { clean.contains(it) } && !target.endsWith(" app")) {
            return false
        }
        val words = target.split(' ').filter { it.isNotEmpty() }
        return words.size in 1..3
    }

    /**
     * Normalizes explicit torch/flashlight phrasing to the exact ON/OFF strings expected by
     * `AndroidActionManager.executeSafeDeviceCommand`, preventing accidental `toggle` fallback.
     */
    fun normalizeForExecution(rawInput: String): String {
        val clean = normalize(rawInput)
        return when {
            TURN_ON_TORCH_REGEX.matches(clean) -> "torch on"
            TURN_OFF_TORCH_REGEX.matches(clean) -> "torch off"
            TURN_ON_FLASHLIGHT_REGEX.matches(clean) -> "flashlight on"
            TURN_OFF_FLASHLIGHT_REGEX.matches(clean) -> "flashlight off"
            else -> rawInput.trim()
        }
    }

    fun isLocalDeviceCommand(rawInput: String): Boolean {
        val clean = normalize(rawInput)
        if (clean.isEmpty()) return false
        if (TURN_ON_TORCH_REGEX.matches(clean) ||
            TURN_OFF_TORCH_REGEX.matches(clean) ||
            TURN_ON_FLASHLIGHT_REGEX.matches(clean) ||
            TURN_OFF_FLASHLIGHT_REGEX.matches(clean)
        ) {
            return true
        }
        if (clean in LOCAL_EXACT) return true
        if (clean.startsWith("open ") || clean.startsWith("kholo ")) {
            return isLikelyAppOpenCommand(clean, rawInput)
        }
        return LOCAL_PREFIXES.any { prefix ->
            prefix != "open " &&
                prefix != "kholo " &&
                prefix != "turn on torch" &&
                prefix != "turn off torch" &&
                prefix != "turn on flashlight" &&
                prefix != "turn off flashlight" &&
                clean.startsWith(prefix)
        }
    }

    fun classify(rawInput: String, safetyBlocked: Boolean): CommandRouteDecision {
        val clean = normalize(rawInput)
        if (clean.isEmpty()) {
            return CommandRouteDecision(CommandRouteKind.AI_CHAT, "", "Empty input")
        }
        if (isLocalDeviceCommand(rawInput)) {
            val normalizedCommand = normalizeForExecution(rawInput)
            if (safetyBlocked) {
                return CommandRouteDecision(
                    kind = CommandRouteKind.BLOCKED_SAFETY,
                    normalizedInput = normalizedCommand,
                    reason = "Device actions are currently blocked by Pause All or Emergency Stop."
                )
            }
            return CommandRouteDecision(
                kind = CommandRouteKind.LOCAL_DEVICE_ACTION,
                normalizedInput = normalizedCommand,
                reason = "Matched in-process Android device action"
            )
        }
        return CommandRouteDecision(
            kind = CommandRouteKind.AI_CHAT,
            normalizedInput = rawInput.trim(),
            reason = "General question routed to ANKITA AI backend"
        )
    }

    private fun normalize(raw: String): String =
        raw.trim().lowercase().replace(Regex("\\s+"), " ").replace(Regex("[.!?,;।]+$"), "")
}

/**
 * In-process command router for the unified ANKITA AI Android application.
 * Routes device actions through [DefaultCompanionDeviceGateway] in `:companion`
 * without requiring `LocalBridgeServer` (`127.0.0.1:8765`) or a separate Companion app.
 */
object DeviceCommandRouter {
    fun dispatch(
        context: Context,
        rawInput: String,
        source: String = "chat"
    ): DeviceRouteExecutionResult {
        val decision = DeviceCommandRouterLogic.classify(
            rawInput = rawInput,
            safetyBlocked = AutomationControlState.isExecutionBlocked()
        )
        return when (decision.kind) {
            CommandRouteKind.BLOCKED_SAFETY -> {
                val gate = AutomationControlState.checkExecutionAllowed("device_command")
                AutomationHistoryManager.record(
                    action = "device_command",
                    source = source,
                    summary = gate.message,
                    status = AutomationStatus.BLOCKED_SECURITY
                )
                DeviceRouteExecutionResult.BlockedBySafety(gate.message)
            }
            CommandRouteKind.LOCAL_DEVICE_ACTION -> {
                val result = DefaultCompanionDeviceGateway.executeSafeCommand(
                    context = context,
                    rawCommand = decision.normalizedInput,
                    source = source
                )
                DeviceRouteExecutionResult.HandledLocally(
                    ok = result.ok,
                    message = result.messageOrReason()
                )
            }
            CommandRouteKind.AI_CHAT -> {
                DeviceRouteExecutionResult.DelegateToAi(decision.normalizedInput)
            }
        }
    }
}

