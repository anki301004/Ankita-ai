package com.ankita.companion

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Pure-JVM storage contract so migration, validation, and revoke logic can be
 * thoroughly unit-tested without an Android emulator.
 */
interface CompanionKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun putStringVerified(key: String, value: String): Boolean {
        putString(key, value)
        return getString(key) == value
    }
    fun remove(key: String)
    fun removeVerified(key: String): Boolean {
        remove(key)
        return getString(key) == null
    }
    fun clear()
    fun clearVerified(): Boolean {
        clear()
        return true
    }
}

/**
 * Pure-JVM Keystore lookup abstraction so alias-protection rules can be unit-tested
 * without an Android emulator.
 */
interface KeystoreLookup {
    fun containsAlias(): Boolean
    fun getExistingKey(): Any?
    fun generateNewKey(): Any
    fun deleteAlias()
}

class KeystoreTransientException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Guarantees we NEVER silently generate a replacement master key over an existing alias
 * after an uncertain or transient getKey() failure.
 */
object KeystoreAliasPolicy {
    fun resolveKey(
        lookup: KeystoreLookup,
        allowRegenerateOnAbsent: Boolean = true,
        isPermanentInvalidation: (Throwable) -> Boolean = { false }
    ): Any {
        val aliasExists = try {
            lookup.containsAlias()
        } catch (e: Exception) {
            throw KeystoreTransientException("Keystore unavailable while checking alias (preserved)", e)
        }
        if (aliasExists) {
            val existing = try {
                lookup.getExistingKey()
            } catch (e: Exception) {
                if (isPermanentInvalidation(e)) throw e
                throw KeystoreTransientException("Keystore key temporarily unavailable (alias preserved)", e)
            }
            if (existing != null) return existing
            throw KeystoreTransientException("Keystore alias exists but returned null key (alias preserved)")
        }
        if (!allowRegenerateOnAbsent) {
            throw KeystoreTransientException("Keystore alias absent")
        }
        return lookup.generateNewKey()
    }
}

/**
 * Classification for decryption failures so transient Keystore errors NEVER purge
 * otherwise valid encrypted credentials.
 */
enum class DecryptFailureKind {
    NONE,
    TRANSIENT,
    MALFORMED,
    AUTH_FAILED,
    PERMANENTLY_INVALIDATED
}

data class DecryptResult(
    val value: String?,
    val failure: DecryptFailureKind
)

data class StoredPairingCredentials(
    val bridgeUrl: String,
    val pairCode: String,
    val deviceId: String,
    val deviceLabel: String,
    val encryptedAtRest: Boolean,
    val migratedFromLegacy: Boolean,
    val encryptionStatus: String
)

data class PairingSaveResult(
    val credentials: StoredPairingCredentials,
    val ok: Boolean,
    val errorMessage: String? = null
)

data class RevokeResult(
    val ok: Boolean,
    val encryptedCleared: Boolean,
    val legacyCleared: Boolean,
    val keystoreDeleted: Boolean,
    val errorMessage: String? = null
)

/**
 * Pure-JVM helpers for validating, normalizing, masking, redacting, and migrating pairing credentials.
 * Never returns or logs raw secrets in diagnostic strings.
 */
object PairingCredentialUtils {
    private val PAIR_CODE_REGEX = Regex("^[A-Z0-9]{4,12}$")
    // Matches both literal '=' and URL-encoded '%3D' (plus '&' and '%26' delimiters).
    private val SENSITIVE_PARAM_REGEX = Regex(
        """(?i)(?:^|(?<=[?&\s"'<>])|(?<=%3F|%26))(pair_?code|token|access_?token|api_?key|key|secret|authorization)(=|%3D)((?:(?!%26|&|\s|"|'|<|>).)+)"""
    )
    private val BEARER_TOKEN_REGEX = Regex("""(?i)\bbearer(?:\s+|%20)[A-Za-z0-9._\-+/=%]+""")

    fun shouldPurgeCiphertext(failure: DecryptFailureKind): Boolean = when (failure) {
        DecryptFailureKind.MALFORMED,
        DecryptFailureKind.AUTH_FAILED,
        DecryptFailureKind.PERMANENTLY_INVALIDATED -> true
        DecryptFailureKind.NONE,
        DecryptFailureKind.TRANSIENT -> false
    }

    /**
     * Scrubs pair codes, tokens, secrets, URL-encoded params, and Bearer headers from
     * network/exception messages before displaying them in the UI, diagnostics panel, or logs.
     */
    fun sanitizeErrorMessage(raw: String?): String {
        val original = raw.orEmpty().trim()
        if (original.isEmpty()) return "network error"
        if (original.contains("<!doctype", ignoreCase = true) || original.contains("JSONObject", ignoreCase = true)) {
            return "HTML received instead of JSON"
        }
        val scrubbed = original
            .replace(SENSITIVE_PARAM_REGEX) { m -> "${m.groupValues[1]}${m.groupValues[2]}[REDACTED]" }
            .replace(BEARER_TOKEN_REGEX, "Bearer [REDACTED]")
        return scrubbed.take(100)
    }

    fun emptyRevokedState(encryptionStatus: String = "Credentials revoked (re-pairing required)"): StoredPairingCredentials =
        StoredPairingCredentials(
            bridgeUrl = "",
            pairCode = "",
            deviceId = "",
            deviceLabel = "",
            encryptedAtRest = false,
            migratedFromLegacy = false,
            encryptionStatus = encryptionStatus
        )

    fun isRevokedState(legacyStore: CompanionKeyValueStore, encryptedStore: CompanionKeyValueStore): Boolean {
        val markerSet = legacyStore.getString(SecureDeviceStore.KEY_REVOKED) == "true"
        if (!markerSet) return false
        val hasCreds = !encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_URL).isNullOrBlank() ||
            !encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE).isNullOrBlank() ||
            !legacyStore.getString(SecureDeviceStore.KEY_BRIDGE_URL).isNullOrBlank() ||
            !legacyStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE).isNullOrBlank()
        return !hasCreds
    }

    fun normalizeBridgeUrl(raw: String?): String {
        var cleaned = raw.orEmpty().trim()
        if (cleaned.isEmpty()) return ""
        val apiIdx = cleaned.indexOf("/api/")
        if (apiIdx > 8) cleaned = cleaned.substring(0, apiIdx)
        cleaned = cleaned.substringBefore("?").substringBefore("#").trimEnd('/')
        if (cleaned.equals("https:", ignoreCase = true) || cleaned.equals("http:", ignoreCase = true)) return ""
        return cleaned
    }

    fun isValidBridgeUrl(raw: String?): Boolean {
        val normalized = normalizeBridgeUrl(raw)
        if (!normalized.startsWith("https://") && !normalized.startsWith("http://")) return false
        if (normalized.length < 10) return false
        return try {
            val uri = URI(normalized)
            val host = uri.host
            !host.isNullOrBlank() && (uri.scheme.equals("https", true) || uri.scheme.equals("http", true))
        } catch (_: Exception) {
            false
        }
    }

    fun extractHost(raw: String?): String {
        val normalized = normalizeBridgeUrl(raw)
        if (normalized.isEmpty()) return "Not configured"
        return try {
            URI(normalized).host?.takeIf { it.isNotBlank() } ?: "Invalid URL"
        } catch (_: Exception) {
            "Invalid URL"
        }
    }

    fun isPreviewRedirectHost(raw: String?): Boolean {
        val host = extractHost(raw).lowercase()
        return host.startsWith("ais-dev-") || host.startsWith("ais-pre-")
    }

    fun normalizePairCode(raw: String?): String =
        raw.orEmpty().trim().uppercase()

    fun isValidPairCode(raw: String?): Boolean =
        PAIR_CODE_REGEX.matches(normalizePairCode(raw))

    fun maskPairCode(raw: String?): String {
        val clean = normalizePairCode(raw)
        return when {
            clean.isEmpty() -> "Not paired"
            clean.length <= 2 -> "••"
            else -> "••••${clean.takeLast(2)}"
        }
    }

    fun maskDeviceId(raw: String?): String {
        val clean = raw.orEmpty().trim()
        return when {
            clean.isEmpty() -> "Unregistered"
            clean.length <= 6 -> clean
            else -> "${clean.take(4)}…${clean.takeLast(4)}"
        }
    }

    /**
     * Safely migrates legacy plaintext bridge_url / bridge_pair_code values into the
     * encrypted store, preserving existing settings and removing legacy keys only after
     * encrypted persistence succeeds and read-back matches.
     *
     * Respects revoked state: never regenerates device_id / device_label after revoke
     * until explicit re-pairing occurs.
     */
    fun migrateAndLoad(
        legacyStore: CompanionKeyValueStore,
        encryptedStore: CompanionKeyValueStore,
        deviceIdFactory: () -> String = { "ank_${UUID.randomUUID().toString().replace("-", "").take(12)}" },
        defaultLabel: String = "Android Companion"
    ): Boolean {
        if (isRevokedState(legacyStore, encryptedStore)) {
            return false
        }

        var migrated = false

        val legacyUrl = legacyStore.getString(SecureDeviceStore.KEY_BRIDGE_URL)
        val existingUrl = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_URL)
        if (existingUrl.isNullOrBlank() && !legacyUrl.isNullOrBlank()) {
            val normalized = normalizeBridgeUrl(legacyUrl)
            if (normalized.isNotEmpty()) {
                if (encryptedStore.putStringVerified(SecureDeviceStore.KEY_BRIDGE_URL, normalized)) {
                    if (legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_URL)) {
                        migrated = true
                    }
                }
            } else {
                legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_URL)
            }
        } else if (!existingUrl.isNullOrBlank() && legacyUrl != null) {
            legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_URL)
        }

        val legacyCode = legacyStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE)
        val existingCode = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE)
        if (existingCode.isNullOrBlank() && !legacyCode.isNullOrBlank()) {
            val normalized = normalizePairCode(legacyCode)
            if (normalized.isNotEmpty()) {
                if (encryptedStore.putStringVerified(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE, normalized)) {
                    if (legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE)) {
                        migrated = true
                    }
                }
            } else {
                legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE)
            }
        } else if (!existingCode.isNullOrBlank() && legacyCode != null) {
            legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE)
        }

        if (encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_ID).isNullOrBlank()) {
            encryptedStore.putStringVerified(SecureDeviceStore.KEY_DEVICE_ID, deviceIdFactory())
        }
        if (encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_LABEL).isNullOrBlank()) {
            encryptedStore.putStringVerified(SecureDeviceStore.KEY_DEVICE_LABEL, defaultLabel)
        }
        return migrated
    }

    /**
     * Atomically persists bridge URL and pair code as one logical transaction:
     * - Validates both inputs upfront before mutating storage.
     * - Never deletes either legacy plaintext key until BOTH encrypted writes succeed and verify.
     * - Rolls back partial encrypted writes on failure so existing valid credentials stay intact.
     * - Never silently replaces valid stored pairing info with empty values.
     * - Clears the revoked marker only after the transaction succeeds.
     */
    fun savePairingSafe(
        legacyStore: CompanionKeyValueStore,
        encryptedStore: CompanionKeyValueStore,
        rawBridgeUrl: String,
        rawPairCode: String,
        deviceIdFactory: () -> String = { "ank_${UUID.randomUUID().toString().replace("-", "").take(12)}" },
        defaultLabel: String = "Android Companion",
        encryptionHealthyProvider: () -> Boolean = { true },
        encryptionStatusProvider: () -> String = { "Encrypted" }
    ): PairingSaveResult {
        val normalizedUrl = normalizeBridgeUrl(rawBridgeUrl)
        val normalizedCode = normalizePairCode(rawPairCode)

        val currentUrl = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_URL).orEmpty()
        val currentCode = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE).orEmpty()
        val currentDeviceId = encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_ID).orEmpty()
        val currentLabel = encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_LABEL).orEmpty()

        fun buildCurrent() = StoredPairingCredentials(
            bridgeUrl = currentUrl,
            pairCode = currentCode,
            deviceId = currentDeviceId,
            deviceLabel = currentLabel,
            encryptedAtRest = encryptionHealthyProvider(),
            migratedFromLegacy = false,
            encryptionStatus = encryptionStatusProvider()
        )

        if (normalizedUrl.isEmpty() && normalizedCode.isEmpty()) {
            return PairingSaveResult(
                credentials = buildCurrent(),
                ok = false,
                errorMessage = "Enter a valid server URL or pair code (use Revoke & Clear to erase pairing)."
            )
        }

        if (normalizedUrl.isNotEmpty() && !isValidBridgeUrl(normalizedUrl)) {
            return PairingSaveResult(
                credentials = buildCurrent(),
                ok = false,
                errorMessage = "Enter a valid https:// or http:// server URL."
            )
        }

        if (normalizedCode.isNotEmpty() && !isValidPairCode(normalizedCode)) {
            return PairingSaveResult(
                credentials = buildCurrent(),
                ok = false,
                errorMessage = "Pair code must be 4-12 alphanumeric characters."
            )
        }

        fun buildObservedCurrent() = StoredPairingCredentials(
            bridgeUrl = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_URL).orEmpty(),
            pairCode = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE).orEmpty(),
            deviceId = encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_ID).orEmpty(),
            deviceLabel = encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_LABEL).orEmpty(),
            encryptedAtRest = encryptionHealthyProvider(),
            migratedFromLegacy = false,
            encryptionStatus = encryptionStatusProvider()
        )

        fun rollbackField(key: String, previousValue: String, wasWritten: Boolean): Boolean {
            if (!wasWritten) return true
            return if (previousValue.isNotEmpty()) {
                encryptedStore.putStringVerified(key, previousValue)
            } else {
                encryptedStore.removeVerified(key)
            }
        }

        var urlWritten = false
        var codeWritten = false

        if (normalizedUrl.isNotEmpty()) {
            urlWritten = encryptedStore.putStringVerified(SecureDeviceStore.KEY_BRIDGE_URL, normalizedUrl)
            if (!urlWritten) {
                return PairingSaveResult(
                    credentials = buildCurrent(),
                    ok = false,
                    errorMessage = "Could not securely encrypt server URL. Previous credentials were retained — retry or unlock device."
                )
            }
        }

        if (normalizedCode.isNotEmpty()) {
            codeWritten = encryptedStore.putStringVerified(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE, normalizedCode)
            if (!codeWritten) {
                // Roll back the URL written earlier in this transaction and verify rollback succeeded.
                val rollbackOk = rollbackField(SecureDeviceStore.KEY_BRIDGE_URL, currentUrl, urlWritten)
                return if (rollbackOk) {
                    PairingSaveResult(
                        credentials = buildCurrent(),
                        ok = false,
                        errorMessage = "Could not securely encrypt pair code. Previous credentials were retained — retry or unlock device."
                    )
                } else {
                    PairingSaveResult(
                        credentials = buildObservedCurrent(),
                        ok = false,
                        errorMessage = "Could not save pair code and rollback failed — stored credentials may be inconsistent. Retry pairing or revoke & clear."
                    )
                }
            }
        }

        // Verify both intended values are readable from the encrypted store before touching legacy plaintext.
        val urlVerified = normalizedUrl.isEmpty() ||
            encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_URL) == normalizedUrl
        val codeVerified = normalizedCode.isEmpty() ||
            encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE) == normalizedCode

        if (!urlVerified || !codeVerified) {
            val urlRollbackOk = rollbackField(SecureDeviceStore.KEY_BRIDGE_URL, currentUrl, urlWritten)
            val codeRollbackOk = rollbackField(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE, currentCode, codeWritten)
            val rollbackOk = urlRollbackOk && codeRollbackOk
            return if (rollbackOk) {
                PairingSaveResult(
                    credentials = buildCurrent(),
                    ok = false,
                    errorMessage = "Encrypted credential verification failed. Previous credentials were retained."
                )
            } else {
                PairingSaveResult(
                    credentials = buildObservedCurrent(),
                    ok = false,
                    errorMessage = "Encrypted credential verification failed and rollback was incomplete — stored credentials may be inconsistent. Retry pairing or revoke & clear."
                )
            }
        }

        // Both encrypted values succeeded and verified — now safely clear legacy plaintext copies & revoked flag.
        var legacyCleanupOk = true
        var revokedFlagCleared = true
        if (normalizedUrl.isNotEmpty()) {
            if (!legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_URL)) legacyCleanupOk = false
        }
        if (normalizedCode.isNotEmpty()) {
            if (!legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE)) legacyCleanupOk = false
        }
        if (!legacyStore.removeVerified(SecureDeviceStore.KEY_REVOKED)) {
            revokedFlagCleared = false
        }

        if (encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_ID).isNullOrBlank()) {
            if (!encryptedStore.putStringVerified(SecureDeviceStore.KEY_DEVICE_ID, deviceIdFactory())) {
                return PairingSaveResult(
                    credentials = StoredPairingCredentials(
                        bridgeUrl = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_URL).orEmpty(),
                        pairCode = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE).orEmpty(),
                        deviceId = currentDeviceId,
                        deviceLabel = currentLabel,
                        encryptedAtRest = encryptionHealthyProvider(),
                        migratedFromLegacy = false,
                        encryptionStatus = encryptionStatusProvider()
                    ),
                    ok = false,
                    errorMessage = "Credentials saved, but could not persist device identity. Please retry."
                )
            }
        }
        if (encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_LABEL).isNullOrBlank()) {
            if (!encryptedStore.putStringVerified(SecureDeviceStore.KEY_DEVICE_LABEL, defaultLabel)) {
                return PairingSaveResult(
                    credentials = StoredPairingCredentials(
                        bridgeUrl = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_URL).orEmpty(),
                        pairCode = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE).orEmpty(),
                        deviceId = encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_ID).orEmpty(),
                        deviceLabel = currentLabel,
                        encryptedAtRest = encryptionHealthyProvider(),
                        migratedFromLegacy = false,
                        encryptionStatus = encryptionStatusProvider()
                    ),
                    ok = false,
                    errorMessage = "Credentials saved, but could not persist device label. Please retry."
                )
            }
        }

        val allCleanupOk = legacyCleanupOk && revokedFlagCleared
        val cleanupError = when {
            allCleanupOk -> null
            !legacyCleanupOk && !revokedFlagCleared ->
                "Saved encrypted pairing, but failed to erase legacy plaintext copy and revoked marker — retry."
            !legacyCleanupOk ->
                "Saved encrypted pairing, but failed to erase legacy plaintext copy — retry."
            else ->
                "Saved encrypted pairing, but failed to clear revoked state marker — retry."
        }

        return PairingSaveResult(
            credentials = StoredPairingCredentials(
                bridgeUrl = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_URL).orEmpty(),
                pairCode = encryptedStore.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE).orEmpty(),
                deviceId = encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_ID).orEmpty(),
                deviceLabel = encryptedStore.getString(SecureDeviceStore.KEY_DEVICE_LABEL).orEmpty(),
                encryptedAtRest = encryptionHealthyProvider(),
                migratedFromLegacy = false,
                encryptionStatus = encryptionStatusProvider()
            ),
            ok = allCleanupOk,
            errorMessage = cleanupError
        )
    }

    /**
     * Clears both encrypted and legacy credential entries without regenerating device_id or device_label,
     * checks commit results, and records the revoked marker so subsequent reads stay unregistered.
     */
    fun revokeAndClearVerified(
        legacyStore: CompanionKeyValueStore,
        encryptedStore: CompanionKeyValueStore,
        deleteKeystoreAlias: () -> Boolean = { true }
    ): RevokeResult {
        val encCleared = encryptedStore.clearVerified()
        val urlRemoved = legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_URL)
        val codeRemoved = legacyStore.removeVerified(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE)
        val markerWritten = legacyStore.putStringVerified(SecureDeviceStore.KEY_REVOKED, "true")
        val legacyCleared = urlRemoved && codeRemoved
        val ksDeleted = try {
            deleteKeystoreAlias()
        } catch (_: Exception) {
            false
        }

        val problems = mutableListOf<String>()
        if (!encCleared) problems.add("encrypted store clear failed")
        if (!legacyCleared) problems.add("legacy plaintext removal failed")
        if (!markerWritten) problems.add("revoked state marker write failed")
        if (!ksDeleted) problems.add("Keystore key deletion failed")

        val allOk = problems.isEmpty()
        return RevokeResult(
            ok = allOk,
            encryptedCleared = encCleared,
            legacyCleared = legacyCleared,
            keystoreDeleted = ksDeleted,
            errorMessage = if (allOk) null else "Partial revoke (${problems.joinToString(", ")}) — retry required."
        )
    }

    /**
     * Backwards-compatible wrapper used by existing pure-JVM tests.
     */
    fun revokeAndClear(
        legacyStore: CompanionKeyValueStore,
        encryptedStore: CompanionKeyValueStore
    ) {
        revokeAndClearVerified(legacyStore, encryptedStore)
    }
}

/**
 * Android Keystore (AES-256-GCM) encrypted storage for ANKITA Companion credentials.
 *
 * Guarantees:
 * - Uses hardware-backed AndroidKeyStore where available (zero third-party deps).
 * - Never overwrites an existing Keystore alias after an uncertain/transient getKey() failure.
 * - Verifies every synchronous SharedPreferences.commit() result and reports failures honestly.
 * - Atomically saves URL + pair code with rollback on partial failure.
 * - Retains ciphertext on transient Keystore errors; purges only on malformed, auth-tag, or permanent invalidation.
 * - Prevents device_id/device_label regeneration after revoke until explicit re-pairing.
 * - Never logs raw pairing codes, URLs, or keys.
 */
object SecureDeviceStore {
    const val LEGACY_PREFS_NAME = "ankita_companion_prefs"
    private const val SECURE_PREFS_NAME = "ankita_companion_secure_store"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "ankita_companion_master_aes_gcm_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val CIPHER_PREFIX = "v1:"

    const val KEY_BRIDGE_URL = "bridge_url"
    const val KEY_BRIDGE_PAIR_CODE = "bridge_pair_code"
    const val KEY_DEVICE_ID = "device_id"
    const val KEY_DEVICE_LABEL = "device_label"
    const val KEY_REVOKED = "credentials_revoked"

    private val lock = Any()

    @Volatile
    private var lastEncryptionStatus: String = "Checking Keystore..."

    @Volatile
    private var lastKeystoreHealthy: Boolean = true

    @Volatile
    private var keyInvalidatedAwaitingRepair: Boolean = false

    fun getEncryptionStatus(): String = lastEncryptionStatus
    fun isKeystoreHealthy(): Boolean = lastKeystoreHealthy

    fun load(context: Context): StoredPairingCredentials = synchronized(lock) {
        val appCtx = context.applicationContext
        val legacy = SharedPrefsAdapter(appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE))
        val securePrefs = appCtx.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE)
        val encrypted = EncryptedPrefsAdapter(securePrefs)

        if (PairingCredentialUtils.isRevokedState(legacy, encrypted)) {
            if (!keyInvalidatedAwaitingRepair) {
                lastEncryptionStatus = "Credentials revoked (re-pairing required)"
            }
            return PairingCredentialUtils.emptyRevokedState(lastEncryptionStatus)
        }

        val migrated = PairingCredentialUtils.migrateAndLoad(
            legacyStore = legacy,
            encryptedStore = encrypted,
            defaultLabel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim()
                .ifBlank { "Android Companion" }
        )

        val url = encrypted.getString(KEY_BRIDGE_URL).orEmpty()
        val pairCode = encrypted.getString(KEY_BRIDGE_PAIR_CODE).orEmpty()
        val deviceId = encrypted.getString(KEY_DEVICE_ID).orEmpty()
        val label = encrypted.getString(KEY_DEVICE_LABEL).orEmpty()

        return StoredPairingCredentials(
            bridgeUrl = url,
            pairCode = pairCode,
            deviceId = deviceId,
            deviceLabel = label,
            encryptedAtRest = lastKeystoreHealthy && !keyInvalidatedAwaitingRepair,
            migratedFromLegacy = migrated,
            encryptionStatus = lastEncryptionStatus
        )
    }

    fun getBridgeUrl(context: Context): String = synchronized(lock) {
        val appCtx = context.applicationContext
        val legacy = SharedPrefsAdapter(appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE))
        val encrypted = EncryptedPrefsAdapter(appCtx.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE))
        if (PairingCredentialUtils.isRevokedState(legacy, encrypted)) return ""
        PairingCredentialUtils.migrateAndLoad(legacy, encrypted)
        return encrypted.getString(KEY_BRIDGE_URL).orEmpty()
    }

    fun getPairCode(context: Context): String = synchronized(lock) {
        val appCtx = context.applicationContext
        val legacy = SharedPrefsAdapter(appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE))
        val encrypted = EncryptedPrefsAdapter(appCtx.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE))
        if (PairingCredentialUtils.isRevokedState(legacy, encrypted)) return ""
        PairingCredentialUtils.migrateAndLoad(legacy, encrypted)
        return encrypted.getString(KEY_BRIDGE_PAIR_CODE).orEmpty()
    }

    fun savePairing(context: Context, rawBridgeUrl: String, rawPairCode: String): PairingSaveResult =
        synchronized(lock) {
            val appCtx = context.applicationContext
            val legacy = SharedPrefsAdapter(appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE))
            val encrypted = EncryptedPrefsAdapter(appCtx.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE))

            val healthyBefore = lastKeystoreHealthy
            val statusBefore = lastEncryptionStatus
            val invalidatedBefore = keyInvalidatedAwaitingRepair

            val result = PairingCredentialUtils.savePairingSafe(
                legacyStore = legacy,
                encryptedStore = encrypted,
                rawBridgeUrl = rawBridgeUrl,
                rawPairCode = rawPairCode,
                defaultLabel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim()
                    .ifBlank { "Android Companion" },
                encryptionHealthyProvider = { lastKeystoreHealthy && !keyInvalidatedAwaitingRepair },
                encryptionStatusProvider = { lastEncryptionStatus }
            )

            if (result.ok) {
                keyInvalidatedAwaitingRepair = false
                lastKeystoreHealthy = true
                lastEncryptionStatus = "Android Keystore AES-256-GCM active"
                return result.copy(
                    credentials = result.credentials.copy(
                        encryptedAtRest = true,
                        encryptionStatus = lastEncryptionStatus
                    )
                )
            }

            // Never falsely report Keystore health as restored after a failed/partial save.
            if (invalidatedBefore) {
                keyInvalidatedAwaitingRepair = true
                lastKeystoreHealthy = false
                lastEncryptionStatus = statusBefore
            } else if (!healthyBefore) {
                lastKeystoreHealthy = false
            }
            return result.copy(
                credentials = result.credentials.copy(
                    encryptedAtRest = lastKeystoreHealthy && !keyInvalidatedAwaitingRepair,
                    encryptionStatus = lastEncryptionStatus
                )
            )
        }

    /**
     * Permanently removes stored pairing credentials and rotates the Keystore entry.
     * Reports partial failures accurately and does NOT regenerate device_id or device_label.
     */
    fun revokeAndClear(context: Context): RevokeResult = synchronized(lock) {
        val appCtx = context.applicationContext
        val legacy = SharedPrefsAdapter(appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE))
        val encrypted = EncryptedPrefsAdapter(appCtx.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE))

        val revokeResult = PairingCredentialUtils.revokeAndClearVerified(
            legacyStore = legacy,
            encryptedStore = encrypted,
            deleteKeystoreAlias = {
                val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
                if (ks.containsAlias(KEY_ALIAS)) {
                    ks.deleteEntry(KEY_ALIAS)
                }
                !ks.containsAlias(KEY_ALIAS)
            }
        )

        if (revokeResult.ok) {
            keyInvalidatedAwaitingRepair = false
            lastKeystoreHealthy = true
            lastEncryptionStatus = "Credentials revoked (re-pairing required)"
        } else {
            lastKeystoreHealthy = revokeResult.keystoreDeleted && lastKeystoreHealthy
            lastEncryptionStatus = revokeResult.errorMessage ?: "Partial revoke — retry required"
        }
        revokeResult
    }

    private fun getOrCreateKey(updateStatus: Boolean = true, allowRegenerateOnAbsent: Boolean = true): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val resolved = KeystoreAliasPolicy.resolveKey(
            lookup = object : KeystoreLookup {
                override fun containsAlias(): Boolean = ks.containsAlias(KEY_ALIAS)
                override fun getExistingKey(): Any? = ks.getKey(KEY_ALIAS, null) as? SecretKey
                override fun generateNewKey(): Any {
                    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
                    val spec = KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                    keyGen.init(spec)
                    return keyGen.generateKey()
                }
                override fun deleteAlias() {
                    if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
                }
            },
            allowRegenerateOnAbsent = allowRegenerateOnAbsent,
            isPermanentInvalidation = { it is KeyPermanentlyInvalidatedException }
        ) as SecretKey

        if (updateStatus && !keyInvalidatedAwaitingRepair) {
            lastKeystoreHealthy = true
            lastEncryptionStatus = "Android Keystore AES-256-GCM active"
        }
        return resolved
    }

    private fun recreateKeyAfterInvalidation(): SecretKey? {
        keyInvalidatedAwaitingRepair = true
        lastKeystoreHealthy = false
        lastEncryptionStatus = "Previous key invalidated — re-pairing required"
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
            getOrCreateKey(updateStatus = false, allowRegenerateOnAbsent = true)
        } catch (_: Exception) {
            lastKeystoreHealthy = false
            lastEncryptionStatus = "Previous key invalidated and Keystore unavailable — re-pairing required"
            null
        }
    }

    private fun encryptValue(plain: String): String? {
        return try {
            val key = getOrCreateKey(updateStatus = !keyInvalidatedAwaitingRepair)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val dataB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
            "$CIPHER_PREFIX$ivB64:$dataB64"
        } catch (_: KeyPermanentlyInvalidatedException) {
            recreateKeyAfterInvalidation()?.let { retryKey ->
                try {
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(Cipher.ENCRYPT_MODE, retryKey)
                    val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
                    val dataB64 = Base64.encodeToString(
                        cipher.doFinal(plain.toByteArray(Charsets.UTF_8)),
                        Base64.NO_WRAP
                    )
                    // Do NOT restore lastKeystoreHealthy here — wait until entire atomic savePairing() succeeds.
                    "$CIPHER_PREFIX$ivB64:$dataB64"
                } catch (_: Exception) {
                    lastKeystoreHealthy = false
                    lastEncryptionStatus = "Previous key invalidated — re-pairing required"
                    null
                }
            }
        } catch (_: KeystoreTransientException) {
            lastKeystoreHealthy = false
            if (!keyInvalidatedAwaitingRepair) {
                lastEncryptionStatus = "Keystore temporarily unavailable — credentials retained"
            }
            null
        } catch (_: Exception) {
            lastKeystoreHealthy = false
            if (!keyInvalidatedAwaitingRepair) {
                lastEncryptionStatus = "Keystore unavailable — credentials retained"
            }
            null
        }
    }

    private fun decryptValue(encoded: String): DecryptResult {
        if (!encoded.startsWith(CIPHER_PREFIX)) {
            return DecryptResult(null, DecryptFailureKind.MALFORMED)
        }
        val payload = encoded.removePrefix(CIPHER_PREFIX)
        val sep = payload.indexOf(':')
        if (sep <= 0 || sep >= payload.lastIndex) {
            return DecryptResult(null, DecryptFailureKind.MALFORMED)
        }
        val ivB64 = payload.substring(0, sep)
        val dataB64 = payload.substring(sep + 1)
        val iv: ByteArray
        val ciphertext: ByteArray
        try {
            iv = Base64.decode(ivB64, Base64.NO_WRAP)
            ciphertext = Base64.decode(dataB64, Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return DecryptResult(null, DecryptFailureKind.MALFORMED)
        }

        return try {
            val key = getOrCreateKey(updateStatus = true, allowRegenerateOnAbsent = false)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            DecryptResult(String(cipher.doFinal(ciphertext), Charsets.UTF_8), DecryptFailureKind.NONE)
        } catch (_: KeyPermanentlyInvalidatedException) {
            recreateKeyAfterInvalidation()
            DecryptResult(null, DecryptFailureKind.PERMANENTLY_INVALIDATED)
        } catch (_: AEADBadTagException) {
            keyInvalidatedAwaitingRepair = true
            lastKeystoreHealthy = false
            lastEncryptionStatus = "Stored credentials failed integrity check — re-pairing required"
            DecryptResult(null, DecryptFailureKind.AUTH_FAILED)
        } catch (_: KeystoreTransientException) {
            lastKeystoreHealthy = false
            if (!keyInvalidatedAwaitingRepair) {
                lastEncryptionStatus = "Keystore temporarily unavailable — credentials retained"
            }
            DecryptResult(null, DecryptFailureKind.TRANSIENT)
        } catch (_: Exception) {
            lastKeystoreHealthy = false
            if (!keyInvalidatedAwaitingRepair) {
                lastEncryptionStatus = "Keystore temporarily unavailable — credentials retained"
            }
            DecryptResult(null, DecryptFailureKind.TRANSIENT)
        }
    }

    private class SharedPrefsAdapter(private val prefs: SharedPreferences) : CompanionKeyValueStore {
        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun putString(key: String, value: String) {
            putStringVerified(key, value)
        }
        override fun putStringVerified(key: String, value: String): Boolean {
            if (!prefs.edit().putString(key, value).commit()) return false
            return prefs.getString(key, null) == value
        }
        override fun remove(key: String) {
            removeVerified(key)
        }
        override fun removeVerified(key: String): Boolean =
            prefs.edit().remove(key).commit()
        override fun clear() {
            clearVerified()
        }
        override fun clearVerified(): Boolean =
            prefs.edit().clear().commit()
    }

    private class EncryptedPrefsAdapter(private val prefs: SharedPreferences) : CompanionKeyValueStore {
        override fun getString(key: String): String? {
            val raw = prefs.getString(key, null) ?: return null
            val result = decryptValue(raw)
            if (result.value == null && PairingCredentialUtils.shouldPurgeCiphertext(result.failure)) {
                // Confirmed malformed, tampered, or permanently invalidated ciphertext — purge synchronously.
                val purged = prefs.edit().remove(key).commit()
                if (!purged) {
                    lastKeystoreHealthy = false
                    lastEncryptionStatus = "Failed to purge invalid credential — retry required"
                }
            }
            return result.value
        }

        override fun putString(key: String, value: String) {
            putStringVerified(key, value)
        }

        override fun putStringVerified(key: String, value: String): Boolean {
            val encrypted = encryptValue(value) ?: return false
            val verifyEncrypted = decryptValue(encrypted)
            if (verifyEncrypted.failure != DecryptFailureKind.NONE || verifyEncrypted.value != value) {
                return false
            }
            if (!prefs.edit().putString(key, encrypted).commit()) return false
            val stored = prefs.getString(key, null) ?: return false
            val verifyStored = decryptValue(stored)
            return verifyStored.failure == DecryptFailureKind.NONE && verifyStored.value == value
        }

        override fun remove(key: String) {
            removeVerified(key)
        }

        override fun removeVerified(key: String): Boolean =
            prefs.edit().remove(key).commit()

        override fun clear() {
            clearVerified()
        }

        override fun clearVerified(): Boolean =
            prefs.edit().clear().commit()
    }
}
