package com.ankita.companion

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A single message in the unified ANKITA AI local conversation history.
 */
data class ChatMessage(
    val id: String,
    val role: String, // "user" | "assistant"
    val text: String,
    val timestampMs: Long,
    val providerName: String = "",
    val model: String = "",
    val source: String = "chat" // "chat" | "voice"
)

data class ChatSession(
    val id: String,
    val title: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val messages: List<ChatMessage> = emptyList()
)

/**
 * Pure-JVM bounded JSON serializer/parser for [ChatSession] records (zero `org.json` dependency).
 *
 * Conservative storage budget for single-SharedPreferences persistence:
 * - Max sessions: 30
 * - Max messages per session: 80
 * - Max characters per message: 12,000
 * - Max total encoded JSON length: 512,000 chars (prunes oldest sessions/messages safely)
 */
object ChatHistoryCodec {
    const val MAX_SESSIONS = 30
    const val MAX_MESSAGES_PER_SESSION = 80
    const val MAX_MESSAGE_CHARS = 12_000
    const val MAX_TITLE_CHARS = 80
    const val MAX_TOTAL_STORAGE_CHARS = 512_000

    fun sanitizeTitle(raw: String): String {
        val singleLine = raw.replace(Regex("\\s+"), " ").trim()
        return singleLine.ifEmpty { "New chat" }.take(MAX_TITLE_CHARS)
    }

    /**
     * Enforces session/message count caps AND [maxTotalChars] by pruning oldest sessions first,
     * then oldest messages in the single remaining session, and finally trimming an oversized
     * message if a single entry still exceeds the budget.
     */
    fun enforceStorageBudget(
        sessions: List<ChatSession>,
        maxTotalChars: Int = MAX_TOTAL_STORAGE_CHARS
    ): List<ChatSession> {
        val safeBudget = maxTotalChars.coerceAtLeast(256)
        val working = sessions
            .sortedByDescending { it.updatedAtMs }
            .take(MAX_SESSIONS)
            .map { s ->
                s.copy(
                    title = sanitizeTitle(s.title),
                    messages = s.messages.takeLast(MAX_MESSAGES_PER_SESSION).map { m ->
                        m.copy(
                            text = m.text.take(MAX_MESSAGE_CHARS),
                            providerName = m.providerName.take(64),
                            model = m.model.take(80)
                        )
                    }
                )
            }
            .toMutableList()

        while (working.isNotEmpty() && encodeSessionsRaw(working).length > safeBudget) {
            if (working.size > 1) {
                working.removeAt(working.lastIndex)
            } else {
                val only = working[0]
                if (only.messages.size > 1) {
                    working[0] = only.copy(messages = only.messages.drop(1))
                } else if (only.messages.size == 1) {
                    val msg = only.messages[0]
                    val overhead = encodeSessionsRaw(listOf(only.copy(messages = listOf(msg.copy(text = ""))))).length
                    val allowedRawChars = (safeBudget - overhead).coerceAtLeast(1)
                    if (msg.text.isEmpty()) break
                    // Shrink by half if escaped length still exceeds budget (e.g. quotes/newlines/control chars).
                    var trimmed = msg.text.take(minOf(msg.text.length - 1, allowedRawChars))
                    working[0] = only.copy(messages = listOf(msg.copy(text = trimmed)))
                    while (trimmed.isNotEmpty() && encodeSessionsRaw(working).length > safeBudget) {
                        trimmed = trimmed.take(trimmed.length / 2)
                        working[0] = only.copy(messages = listOf(msg.copy(text = trimmed)))
                    }
                    break
                } else {
                    break
                }
            }
        }
        return working
    }

    fun encodeSessions(
        sessions: List<ChatSession>,
        maxTotalChars: Int = MAX_TOTAL_STORAGE_CHARS
    ): String {
        val bounded = enforceStorageBudget(sessions, maxTotalChars)
        return encodeSessionsRaw(bounded)
    }

    private fun encodeSessionsRaw(sessions: List<ChatSession>): String {
        val sb = StringBuilder()
        sb.append("{\"version\":1,\"sessions\":[")
        sessions.forEachIndexed { sIdx, session ->
            if (sIdx > 0) sb.append(',')
            sb.append("{\"id\":\"").append(CloudTtsProtocol.escapeJsonString(session.id))
            sb.append("\",\"title\":\"").append(CloudTtsProtocol.escapeJsonString(sanitizeTitle(session.title)))
            sb.append("\",\"createdAtMs\":").append(session.createdAtMs)
            sb.append(",\"updatedAtMs\":").append(session.updatedAtMs)
            sb.append(",\"messages\":[")
            session.messages.forEachIndexed { mIdx, msg ->
                if (mIdx > 0) sb.append(',')
                val role = if (msg.role == "assistant" || msg.role == "model") "assistant" else "user"
                val src = if (msg.source == "voice") "voice" else "chat"
                sb.append("{\"id\":\"").append(CloudTtsProtocol.escapeJsonString(msg.id))
                sb.append("\",\"role\":\"").append(role)
                sb.append("\",\"text\":\"").append(CloudTtsProtocol.escapeJsonString(msg.text))
                sb.append("\",\"timestampMs\":").append(msg.timestampMs)
                sb.append(",\"providerName\":\"").append(CloudTtsProtocol.escapeJsonString(msg.providerName))
                sb.append("\",\"model\":\"").append(CloudTtsProtocol.escapeJsonString(msg.model))
                sb.append("\",\"source\":\"").append(src).append("\"}")
            }
            sb.append("]}")
        }
        sb.append("]}")
        return sb.toString()
    }

    fun decodeSessions(json: String?): List<ChatSession> {
        if (json.isNullOrBlank()) return emptyList()
        val sessionsArray = extractArray(json, "sessions") ?: return emptyList()
        return splitObjects(sessionsArray).mapNotNull { sObj ->
            val id = CloudTtsProtocol.extractJsonStringField(sObj, "id")?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val title = sanitizeTitle(CloudTtsProtocol.extractJsonStringField(sObj, "title").orEmpty())
            val createdAt = extractLong(sObj, "createdAtMs") ?: 0L
            val updatedAt = extractLong(sObj, "updatedAtMs") ?: createdAt
            val messagesSlice = extractArray(sObj, "messages")
            val messages = if (messagesSlice != null) {
                splitObjects(messagesSlice).mapNotNull { mObj ->
                    val mId = CloudTtsProtocol.extractJsonStringField(mObj, "id")?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val rawRole = CloudTtsProtocol.extractJsonStringField(mObj, "role").orEmpty()
                    val role = if (rawRole == "assistant" || rawRole == "model") "assistant" else "user"
                    val text = CloudTtsProtocol.extractJsonStringField(mObj, "text").orEmpty()
                    if (text.isBlank()) return@mapNotNull null
                    val ts = extractLong(mObj, "timestampMs") ?: 0L
                    val provider = CloudTtsProtocol.extractJsonStringField(mObj, "providerName").orEmpty()
                    val model = CloudTtsProtocol.extractJsonStringField(mObj, "model").orEmpty()
                    val src = if (CloudTtsProtocol.extractJsonStringField(mObj, "source") == "voice") "voice" else "chat"
                    ChatMessage(
                        id = mId,
                        role = role,
                        text = text.take(MAX_MESSAGE_CHARS),
                        timestampMs = ts,
                        providerName = provider,
                        model = model,
                        source = src
                    )
                }.takeLast(MAX_MESSAGES_PER_SESSION)
            } else {
                emptyList()
            }
            ChatSession(
                id = id,
                title = title,
                createdAtMs = createdAt,
                updatedAtMs = updatedAt,
                messages = messages
            )
        }.sortedByDescending { it.updatedAtMs }.take(MAX_SESSIONS)
    }

    private fun extractLong(json: String, fieldName: String): Long? {
        val m = Regex("\"${Regex.escape(fieldName)}\"\\s*:\\s*(-?\\d+)").find(json) ?: return null
        return m.groupValues[1].toLongOrNull()
    }

    private fun extractArray(json: String, fieldName: String): String? {
        val keyMatch = Regex("\"${Regex.escape(fieldName)}\"\\s*:\\s*\\[").find(json) ?: return null
        val start = keyMatch.range.last
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
            } else {
                when (ch) {
                    '"' -> inString = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) return json.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun splitObjects(arrayJson: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false
        for (i in arrayJson.indices) {
            val ch = arrayJson[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> {
                        if (depth == 0) start = i
                        depth++
                    }
                    '}' -> {
                        depth--
                        if (depth == 0 && start >= 0) {
                            out.add(arrayJson.substring(start, i + 1))
                            start = -1
                        }
                    }
                }
            }
        }
        return out
    }
}

/**
 * Pure-JVM AES-GCM framing & Keystore failure classification for [ChatHistoryStore].
 */
object ChatHistoryCryptoPolicy {
    const val GCM_IV_MIN_BYTES = 12
    const val GCM_IV_MAX_BYTES = 16
    const val GCM_TAG_BYTES = 16
    const val CIPHER_PREFIX = "v1:"

    fun isValidGcmIv(iv: ByteArray): Boolean = iv.size in GCM_IV_MIN_BYTES..GCM_IV_MAX_BYTES

    fun isValidCiphertext(ciphertext: ByteArray): Boolean = ciphertext.size >= GCM_TAG_BYTES

    fun classifyMissingKeyForStoredCiphertext(): DecryptFailureKind =
        DecryptFailureKind.PERMANENTLY_INVALIDATED

    fun classifyKeyFailure(throwable: Throwable): DecryptFailureKind = when {
        throwable is UnrecoverableKeyException -> DecryptFailureKind.PERMANENTLY_INVALIDATED
        throwable.javaClass.name.endsWith("KeyPermanentlyInvalidatedException") ->
            DecryptFailureKind.PERMANENTLY_INVALIDATED
        else -> DecryptFailureKind.TRANSIENT
    }

    fun classifyDecryptFailure(throwable: Throwable): DecryptFailureKind = when {
        throwable is AEADBadTagException -> DecryptFailureKind.AUTH_FAILED
        throwable is UnrecoverableKeyException -> DecryptFailureKind.PERMANENTLY_INVALIDATED
        throwable is IllegalArgumentException -> DecryptFailureKind.MALFORMED
        throwable.javaClass.name.endsWith("KeyPermanentlyInvalidatedException") ->
            DecryptFailureKind.PERMANENTLY_INVALIDATED
        else -> DecryptFailureKind.TRANSIENT
    }

    /**
     * Parses and validates `v1:<ivBase64>:<ciphertextBase64>` framing before invoking JCE.
     */
    fun parseCipherEnvelope(
        encoded: String,
        base64Decoder: (String) -> ByteArray
    ): Pair<ByteArray, ByteArray>? {
        if (!encoded.startsWith(CIPHER_PREFIX)) return null
        val payload = encoded.removePrefix(CIPHER_PREFIX)
        val sep = payload.indexOf(':')
        if (sep <= 0 || sep >= payload.lastIndex) return null
        val iv = try { base64Decoder(payload.substring(0, sep)) } catch (_: Exception) { return null }
        val ct = try { base64Decoder(payload.substring(sep + 1)) } catch (_: Exception) { return null }
        if (!isValidGcmIv(iv) || !isValidCiphertext(ct)) return null
        return iv to ct
    }
}

/**
 * Pure-JVM thread-safe conversation history repository backed by any [CompanionKeyValueStore].
 */
class ChatHistoryRepository(
    private val store: CompanionKeyValueStore,
    private val storageKey: String = KEY_SESSIONS_JSON,
    private val maxTotalChars: Int = ChatHistoryCodec.MAX_TOTAL_STORAGE_CHARS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idGen: () -> String = { UUID.randomUUID().toString() }
) {
    private val lock = Any()

    fun listSessions(): List<ChatSession> = synchronized(lock) {
        ChatHistoryCodec.decodeSessions(store.getString(storageKey))
    }

    fun getSession(sessionId: String): ChatSession? = synchronized(lock) {
        listSessionsLocked().firstOrNull { it.id == sessionId }
    }

    fun createSession(title: String = "New chat"): ChatSession = synchronized(lock) {
        val now = clockMs()
        val created = ChatSession(
            id = idGen(),
            title = ChatHistoryCodec.sanitizeTitle(title),
            createdAtMs = now,
            updatedAtMs = now,
            messages = emptyList()
        )
        val next = (listOf(created) + listSessionsLocked()).take(ChatHistoryCodec.MAX_SESSIONS)
        persistLocked(next)
        created
    }

    fun appendMessage(
        sessionId: String,
        role: String,
        text: String,
        providerName: String = "",
        model: String = "",
        source: String = "chat"
    ): ChatSession? = synchronized(lock) {
        val clean = text.trim()
        if (clean.isEmpty()) return@synchronized getSessionLocked(sessionId)
        val now = clockMs()
        val normalizedRole = if (role == "assistant" || role == "model") "assistant" else "user"
        val normalizedSource = if (source == "voice") "voice" else "chat"
        val message = ChatMessage(
            id = idGen(),
            role = normalizedRole,
            text = clean.take(ChatHistoryCodec.MAX_MESSAGE_CHARS),
            timestampMs = now,
            providerName = providerName.take(64),
            model = model.take(80),
            source = normalizedSource
        )
        val sessions = listSessionsLocked().toMutableList()
        val idx = sessions.indexOfFirst { it.id == sessionId }
        val updated = if (idx >= 0) {
            val existing = sessions.removeAt(idx)
            val autoTitle = if (existing.messages.isEmpty() && normalizedRole == "user") {
                ChatHistoryCodec.sanitizeTitle(clean)
            } else {
                existing.title
            }
            existing.copy(
                title = autoTitle,
                updatedAtMs = now,
                messages = (existing.messages + message).takeLast(ChatHistoryCodec.MAX_MESSAGES_PER_SESSION)
            )
        } else {
            ChatSession(
                id = sessionId,
                title = if (normalizedRole == "user") ChatHistoryCodec.sanitizeTitle(clean) else "New chat",
                createdAtMs = now,
                updatedAtMs = now,
                messages = listOf(message)
            )
        }
        val next = (listOf(updated) + sessions).take(ChatHistoryCodec.MAX_SESSIONS)
        if (!persistLocked(next)) return@synchronized null
        updated
    }

    fun deleteSession(sessionId: String): Boolean = synchronized(lock) {
        val remaining = listSessionsLocked().filterNot { it.id == sessionId }
        persistLocked(remaining)
    }

    fun clearAll(): Boolean = synchronized(lock) {
        store.clearVerified()
    }

    fun toConversationTurns(
        sessionId: String,
        maxTurns: Int = LiveVoiceStateStore.MAX_HISTORY_TURNS
    ): List<ConversationTurn> = synchronized(lock) {
        val session = getSessionLocked(sessionId) ?: return@synchronized emptyList()
        session.messages.takeLast(maxTurns.coerceAtLeast(1)).map { msg ->
            ConversationTurn(role = msg.role, text = msg.text, timestampMs = msg.timestampMs)
        }
    }

    private fun listSessionsLocked(): List<ChatSession> =
        ChatHistoryCodec.decodeSessions(store.getString(storageKey))

    private fun getSessionLocked(sessionId: String): ChatSession? =
        listSessionsLocked().firstOrNull { it.id == sessionId }

    private fun persistLocked(sessions: List<ChatSession>): Boolean {
        val encoded = ChatHistoryCodec.encodeSessions(sessions, maxTotalChars)
        return store.putStringVerified(storageKey, encoded)
    }

    companion object {
        const val KEY_SESSIONS_JSON = "encrypted_sessions_json"
    }
}

/**
 * Android Keystore AES-256-GCM storage for local unified ANKITA AI chat history.
 *
 * Completely isolated from [SecureDeviceStore] pairing credentials:
 * - Dedicated Keystore alias: `ankita_ai_chat_history_v1`
 * - Dedicated private SharedPreferences: `ankita_ai_chat_history_prefs`
 * - Fails closed: never writes plaintext history to disk if Keystore encryption fails.
 * - Cleared atomically when user taps Clear History or Revoke & Clear Local Data.
 */
object ChatHistoryStore {
    private const val PREFS_NAME = "ankita_ai_chat_history_prefs"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "ankita_ai_chat_history_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val CIPHER_PREFIX = "v1:"

    private val lock = Any()

    private fun repository(context: Context): ChatHistoryRepository {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ChatHistoryRepository(EncryptedHistoryStore(prefs))
    }

    fun listSessions(context: Context): List<ChatSession> = synchronized(lock) {
        repository(context).listSessions()
    }

    fun getSession(context: Context, sessionId: String): ChatSession? = synchronized(lock) {
        repository(context).getSession(sessionId)
    }

    fun createSession(context: Context, title: String = "New chat"): ChatSession = synchronized(lock) {
        repository(context).createSession(title)
    }

    fun appendMessage(
        context: Context,
        sessionId: String,
        role: String,
        text: String,
        providerName: String = "",
        model: String = "",
        source: String = "chat"
    ): ChatSession? = synchronized(lock) {
        repository(context).appendMessage(sessionId, role, text, providerName, model, source)
    }

    fun deleteSession(context: Context, sessionId: String): Boolean = synchronized(lock) {
        repository(context).deleteSession(sessionId)
    }

    fun toConversationTurns(
        context: Context,
        sessionId: String,
        maxTurns: Int = LiveVoiceStateStore.MAX_HISTORY_TURNS
    ): List<ConversationTurn> = synchronized(lock) {
        repository(context).toConversationTurns(sessionId, maxTurns)
    }

    fun clearAll(context: Context): Boolean = synchronized(lock) {
        val cleared = repository(context).clearAll()
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
        cleared
    }

    private sealed class KeyLookupResult {
        data class Found(val key: SecretKey) : KeyLookupResult()
        data object Missing : KeyLookupResult()
        data object PermanentlyInvalidated : KeyLookupResult()
        data object TransientFailure : KeyLookupResult()
    }

    private fun deleteKeyAliasQuietly() {
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
    }

    private fun generateFreshKey(): SecretKey? = try {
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
        keyGen.generateKey()
    } catch (_: Exception) {
        null
    }

    private fun lookupKey(allowCreate: Boolean): KeyLookupResult = try {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (ks.containsAlias(KEY_ALIAS)) {
            val key = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (key != null) KeyLookupResult.Found(key)
            else KeyLookupResult.PermanentlyInvalidated
        } else if (allowCreate) {
            val created = generateFreshKey()
            if (created != null) KeyLookupResult.Found(created)
            else KeyLookupResult.TransientFailure
        } else {
            KeyLookupResult.Missing
        }
    } catch (t: Throwable) {
        if (ChatHistoryCryptoPolicy.classifyKeyFailure(t) == DecryptFailureKind.PERMANENTLY_INVALIDATED) {
            KeyLookupResult.PermanentlyInvalidated
        } else {
            KeyLookupResult.TransientFailure
        }
    }

    private fun encryptWithKey(key: SecretKey, plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val dataB64 = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$CIPHER_PREFIX$ivB64:$dataB64"
    }

    private fun encrypt(plain: String): String? {
        val key = when (val res = lookupKey(allowCreate = true)) {
            is KeyLookupResult.Found -> res.key
            KeyLookupResult.PermanentlyInvalidated -> {
                deleteKeyAliasQuietly()
                generateFreshKey() ?: return null
            }
            KeyLookupResult.Missing, KeyLookupResult.TransientFailure -> return null
        }
        return try {
            encryptWithKey(key, plain)
        } catch (_: KeyPermanentlyInvalidatedException) {
            deleteKeyAliasQuietly()
            val fresh = generateFreshKey() ?: return null
            try { encryptWithKey(fresh, plain) } catch (_: Exception) { null }
        } catch (_: Exception) {
            null
        }
    }

    private fun decrypt(encoded: String): DecryptResult {
        val (iv, ct) = ChatHistoryCryptoPolicy.parseCipherEnvelope(encoded) { b64 ->
            Base64.decode(b64, Base64.NO_WRAP)
        } ?: return DecryptResult(null, DecryptFailureKind.MALFORMED)

        val key = when (val keyRes = lookupKey(allowCreate = false)) {
            is KeyLookupResult.Found -> keyRes.key
            KeyLookupResult.Missing ->
                return DecryptResult(null, ChatHistoryCryptoPolicy.classifyMissingKeyForStoredCiphertext())
            KeyLookupResult.PermanentlyInvalidated ->
                return DecryptResult(null, DecryptFailureKind.PERMANENTLY_INVALIDATED)
            KeyLookupResult.TransientFailure ->
                return DecryptResult(null, DecryptFailureKind.TRANSIENT)
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            DecryptResult(String(cipher.doFinal(ct), Charsets.UTF_8), DecryptFailureKind.NONE)
        } catch (t: Throwable) {
            DecryptResult(null, ChatHistoryCryptoPolicy.classifyDecryptFailure(t))
        }
    }

    private class EncryptedHistoryStore(private val prefs: SharedPreferences) : CompanionKeyValueStore {
        override fun getString(key: String): String? {
            val raw = prefs.getString(key, null) ?: return null
            val decoded = decrypt(raw)
            if (decoded.value == null && PairingCredentialUtils.shouldPurgeCiphertext(decoded.failure)) {
                prefs.edit().remove(key).commit()
                if (decoded.failure == DecryptFailureKind.PERMANENTLY_INVALIDATED) {
                    deleteKeyAliasQuietly()
                }
            }
            return decoded.value
        }

        override fun putString(key: String, value: String) {
            putStringVerified(key, value)
        }

        override fun putStringVerified(key: String, value: String): Boolean {
            if (value.length > ChatHistoryCodec.MAX_TOTAL_STORAGE_CHARS) return false
            val enc = encrypt(value) ?: return false
            if (!prefs.edit().putString(key, enc).commit()) return false
            val readBack = prefs.getString(key, null) ?: return false
            val verify = decrypt(readBack)
            return verify.failure == DecryptFailureKind.NONE && verify.value == value
        }

        override fun remove(key: String) {
            removeVerified(key)
        }

        override fun removeVerified(key: String): Boolean = prefs.edit().remove(key).commit()

        override fun clear() {
            clearVerified()
        }

        override fun clearVerified(): Boolean = prefs.edit().clear().commit()
    }
}
