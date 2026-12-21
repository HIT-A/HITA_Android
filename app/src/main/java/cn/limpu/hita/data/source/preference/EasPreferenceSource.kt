package cn.limpu.hita.data.source.preference

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.google.gson.Gson
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.utils.LogUtils

/**
 * 层次：DataSource
 * 教务登录状态的数据源
 * 类型：SharedPreference (Encrypted)
 * 数据：同步读取，异步写入
 */
private const val LEGACY_SP_NAME_EAS_TOKEN = "local_eas_token"
private const val SP_NAME_EAS_TOKEN = "local_eas_token_secure_v2"
private const val KEY_MIGRATION_COMPLETE = "eas_token_migration_complete"
private const val ENCRYPTED_PREFS_KEY_PREFIX = "__androidx_security_crypto_encrypted_prefs"
private val LEGACY_TOKEN_STRING_KEYS = listOf(
    "accessToken", "refreshToken", "campus", "username", "password", "cookies", "webCookies",
    "webBaseUrl", "name", "stutype", "picture", "id", "stuId", "school", "major",
    "grade", "className", "sfxsx", "email", "phone", "electronicExpToken"
)

internal fun openEncryptedPrefs(context: Context, name: String, discard: Boolean = false): SharedPreferences? {
    fun create(): SharedPreferences = EncryptedSharedPreferences.create(
        name,
        MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
        context.applicationContext,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )
    // A temporary Keystore failure (e.g. while unlocking) must not delete a valid session.
    repeat(2) { attempt ->
        try {
            return create()
        } catch (error: Exception) {
            // Recreate unreadable keysets only after a previous explicit logout or replacement.
            if (attempt == 0 && discard) runCatching { context.deleteSharedPreferences(name) }
            if (attempt == 1) {
                LogUtils.e("encrypted prefs $name unavailable; using a temporary session", error)
            }
        }
    }
    return null
}

// Explicit on-disk keys. Password migration is deliberately kept out of session snapshots.
private val sessionStrings = listOf(
    "accessToken" to EASToken::accessToken,
    "shenzhenApiRole" to EASToken::shenzhenApiRole,
    "refreshToken" to EASToken::refreshToken,
    "username" to EASToken::username,
    "webBaseUrl" to EASToken::webBaseUrl,
    "name" to EASToken::name,
    "picture" to EASToken::picture,
    "id" to EASToken::id,
    "stuId" to EASToken::stuId,
    "school" to EASToken::school,
    "major" to EASToken::major,
    "grade" to EASToken::grade,
    "className" to EASToken::className,
    "sfxsx" to EASToken::sfxsx,
    "email" to EASToken::email,
    "phone" to EASToken::phone,
    "electronicExpToken" to EASToken::electronicExpToken,
)
private val cookieJson = Gson()
private const val DISCARD_OLD_SESSION = "discard_unavailable_session"

private fun EASToken.sessionCopy() = EASToken().also { copy ->
    for ((_, field) in sessionStrings) field.set(copy, field.get(this))
    copy.grade = grade.orEmpty()
    copy.campus = campus
    copy.stutype = stutype
    copy.sessionGeneration = sessionGeneration
    copy.cookies = HashMap(cookies)
    copy.shenzhenWebRevision = shenzhenWebRevision
    copy.shenzhenReadHints = shenzhenReadHints
    copy.webCookies = HashMap(webCookies)
}

private fun readCookies(raw: String?): HashMap<String, String> {
    val cookies = HashMap<String, String>()
    if (raw.isNullOrBlank()) return cookies
    val decoded = runCatching { cookieJson.fromJson(raw, HashMap::class.java) }.getOrNull()
    decoded?.forEach { (key, value) ->
        if (key is String && key.isNotBlank()) cookies[key] = value?.toString().orEmpty()
    }
    return cookies
}

private fun readPersistedToken(preferences: SharedPreferences) = EASToken().apply {
    for ((key, field) in sessionStrings) field.set(this, preferences.getString(key, null))
    grade = grade.orEmpty()
    campus = preferences.getString("campus", null)?.let {
        runCatching { EASToken.Campus.valueOf(it) }.getOrNull()
    } ?: EASToken.Campus.SHENZHEN
    stutype = if (preferences.getString("stutype", "1") == "1") EASToken.TYPE.UNDERGRAD else EASToken.TYPE.GRAD
    sessionGeneration = preferences.getLong("sessionGeneration", 0L)
    cookies = readCookies(preferences.getString("cookies", null))
    webCookies = readCookies(preferences.getString("webCookies", null))
}

// Each editor encrypts both keys and values. Never touch Keystore or encode cookies on a no-op save.
private fun SharedPreferences.writeChanges(previous: EASToken, next: EASToken): Boolean {
    var pending: SharedPreferences.Editor? = null
    fun editor() = pending ?: edit().also { pending = it }
    for ((key, field) in sessionStrings) {
        val value = field.get(next)
        if (value != field.get(previous)) editor().putString(key, value)
    }
    if (previous.campus != next.campus) editor().putString("campus", next.campus.name)
    if (previous.stutype != next.stutype) editor().putString("stutype", next.getStudentType())
    if (previous.sessionGeneration != next.sessionGeneration) editor().putLong("sessionGeneration", next.sessionGeneration)
    if (previous.cookies != next.cookies) editor().putString("cookies", cookieJson.toJson(next.cookies))
    if (previous.webCookies != next.webCookies) editor().putString("webCookies", cookieJson.toJson(next.webCookies))
    val changes = pending ?: return false
    changes.apply()
    return true
}

private fun SharedPreferences.clearSession(): Boolean = try {
    edit().clear().putBoolean(KEY_MIGRATION_COMPLETE, true).commit()
} catch (_: Exception) {
    // EncryptedSharedPreferences enumerates and decrypts keys when clearing. Even one
    // corrupt entry must not abort logout or leave the current account published.
    false
}

private class SessionStore(context: Context, coordination: SharedPreferences) {
    private fun open(context: Context, coordination: SharedPreferences): SharedPreferences {
        val discard = coordination.getBoolean(DISCARD_OLD_SESSION, false)
        var encryptedPrefs = openEncryptedPrefs(context, SP_NAME_EAS_TOKEN, discard) ?: run {
            LogUtils.e("EAS encrypted prefs unavailable; not persisting session or migrating secrets")
            return InMemorySharedPreferences()
        }
        runCatching { context.deleteSharedPreferences("${SP_NAME_EAS_TOKEN}_fallback") }
        // A logout/account change while the keys were unavailable invalidates the old disk session.
        if (discard) {
            if (!encryptedPrefs.clearSession()) {
                // Only a recorded user logout/replacement permits dropping a corrupt session.
                if (!context.deleteSharedPreferences(SP_NAME_EAS_TOKEN)) return InMemorySharedPreferences()
                encryptedPrefs = openEncryptedPrefs(context, SP_NAME_EAS_TOKEN) ?: return InMemorySharedPreferences()
                if (!encryptedPrefs.clearSession()) return InMemorySharedPreferences()
            }
            coordination.edit().remove(DISCARD_OLD_SESSION).apply()
        }
        if (!encryptedPrefs.getBoolean(KEY_MIGRATION_COMPLETE, false)) {
            val rawLegacy = context.getSharedPreferences(LEGACY_SP_NAME_EAS_TOKEN, Context.MODE_PRIVATE).all
            val hasEncryptedLegacy = rawLegacy.keys.any { it.startsWith(ENCRYPTED_PREFS_KEY_PREFIX) }
            val plainData = rawLegacy.filterKeys {
                it in LEGACY_TOKEN_STRING_KEYS || it == "sessionGeneration"
            }
            val encryptedData = if (hasEncryptedLegacy) {
                runCatching {
                    EncryptedSharedPreferences.create(
                        LEGACY_SP_NAME_EAS_TOKEN,
                        MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
                        context.applicationContext,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                    )
                }.getOrNull()?.let { oldEncrypted ->
                    runCatching { oldEncrypted.all }.getOrElse {
                        buildMap<String, Any> {
                            LEGACY_TOKEN_STRING_KEYS.forEach { key ->
                                if (oldEncrypted.contains(key)) {
                                    oldEncrypted.getString(key, null)?.let { put(key, it) }
                                }
                            }
                            if (oldEncrypted.contains("sessionGeneration")) {
                                put("sessionGeneration", oldEncrypted.getLong("sessionGeneration", 0L))
                            }
                        }
                    }
                }
            } else {
                null
            }
            if (hasEncryptedLegacy && encryptedData == null) {
                // A locked old keyset is not an empty account. Leave the migration pending so a
                // subsequent process can retry, unless the user explicitly replaces the session.
                LogUtils.w("EAS legacy keyset unavailable; deferring credential migration")
                return InMemorySharedPreferences()
            }
            val oldData = LegacyPreferenceMigration.preferredSource(plainData, encryptedData)
            val saved = LegacyPreferenceMigration.copyThenDelete(
                oldData,
                persist = { values ->
                    val editor = encryptedPrefs.edit()
                    values.forEach { (key, value) ->
                        when (value) {
                            is String -> editor.putString(key, value)
                            is Int -> editor.putInt(key, value)
                            is Long -> editor.putLong(key, value)
                            is Float -> editor.putFloat(key, value)
                            is Boolean -> editor.putBoolean(key, value)
                            is Set<*> -> {
                                editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                            }
                            else -> LogUtils.e("Unsupported legacy preference type for $key")
                        }
                    }
                    editor.putBoolean(KEY_MIGRATION_COMPLETE, true).commit()
                },
                deleteLegacy = {
                    runCatching { context.deleteSharedPreferences(LEGACY_SP_NAME_EAS_TOKEN) }
                        .getOrDefault(false)
                }
            )
            if (!saved && !encryptedPrefs.getBoolean(KEY_MIGRATION_COMPLETE, false)) {
                LogUtils.e("Could not persist EAS session migration")
            }
        } else {
            runCatching { context.deleteSharedPreferences(LEGACY_SP_NAME_EAS_TOKEN) }
        }
        return encryptedPrefs
    }

    val preference: SharedPreferences
    // Never expose or mutate a published EASToken. Readers only copy this one complete snapshot.
    @Volatile var snapshot: EASToken

    init {
        val initial = try {
            val prefs = open(context, coordination)
            prefs to readPersistedToken(prefs)
        } catch (error: Exception) {
            LogUtils.e("Could not read encrypted session; retaining original for recovery", error)
            InMemorySharedPreferences() to EASToken().apply { grade = "" }
        }
        preference = initial.first
        snapshot = initial.second
    }

    val teachingOwner = TeachingOwner(coordination, snapshot)
    val state = EasQuerySessionState.forPreferences(coordination) { snapshot }
}

class EasPreferenceSource(context: Context) {
    private val coordination = context.applicationContext.getSharedPreferences("eas_query_coordination", Context.MODE_PRIVATE)
    private val store = synchronized(stores) {
        stores.getOrPut(coordination) { SessionStore(context.applicationContext, coordination) }
    }
    private val preference get() = store.preference
    internal val querySessionState get() = store.state
    internal val teachingOwner get() = store.teachingOwner

    /** False means a service callback returned the exact same persisted session. */
    fun saveEasToken(token: EASToken): Boolean = synchronized(querySessionState.lock) {
        val next = token.sessionCopy()
        val previous = store.snapshot
        if (next.campus == EASToken.Campus.SHENZHEN) {
            next.shenzhenWebRevision = if (previous.webCookies == next.webCookies && previous.webBaseUrl == next.webBaseUrl) {
                previous.shenzhenWebRevision
            } else previous.shenzhenWebRevision + 1L
        }
        val changed = preference.writeChanges(previous, next)
        token.shenzhenWebRevision = next.shenzhenWebRevision
        if (changed && preference is InMemorySharedPreferences) invalidateUnavailableSession()
        store.teachingOwner.update(previous, next)
        store.snapshot = next
        querySessionState.publish(next)
        changed
    }

    fun getEasToken(): EASToken = store.snapshot.sessionCopy()

    fun getLegacyCredentialFields(): LegacyEasCredentialFields {
        val campus = preference.getString("campus", EASToken.Campus.SHENZHEN.name)
            ?.let { runCatching { EASToken.Campus.valueOf(it) }.getOrNull() }
            ?: EASToken.Campus.SHENZHEN
        return LegacyEasCredentialFields(
            campus = campus,
            username = preference.getString("username", null),
            password = preference.getString("password", null)
        )
    }

    fun clearLegacyPassword(): Boolean = preference !is InMemorySharedPreferences &&
        preference.edit().remove("password").commit()

    fun clearEasToken() = synchronized(querySessionState.lock) {
        // Credentials live separately. An unavailable key must not undo an explicit logout on restart.
        if (!preference.clearSession() || preference is InMemorySharedPreferences) invalidateUnavailableSession()
        val empty = EASToken().apply { grade = "" }
        store.teachingOwner.update(store.snapshot, empty)
        store.snapshot = empty
        querySessionState.publish(empty)
    }

    private fun invalidateUnavailableSession() {
        if (!coordination.getBoolean(DISCARD_OLD_SESSION, false)) {
            coordination.edit().putBoolean(DISCARD_OLD_SESSION, true).commit()
        }
    }

    private companion object {
        // Key by the same application preference file as the query coordinator (including isolated tests).
        val stores = mutableMapOf<SharedPreferences, SessionStore>()
    }
}
