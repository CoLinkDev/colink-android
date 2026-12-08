package com.colink.android.data.local.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.colink.android.crypto.AndroidKeyStoreCredentialCipher
import com.colink.android.crypto.CredentialCipher
import com.colink.android.util.normalizeServerUrl
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.colink.android.BuildConfig
import com.colink.android.domain.model.AppSettings
import com.colink.android.domain.model.DeviceIdentity
import com.colink.android.domain.model.Session
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.coLinkDataStore by preferencesDataStore(name = "colink")

@Singleton
class SettingsDataStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val credentialCipher: CredentialCipher,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        credentialCipher: AndroidKeyStoreCredentialCipher = AndroidKeyStoreCredentialCipher(),
    ) : this(context.coLinkDataStore, credentialCipher)

    val settings: Flow<AppSettings> =
        dataStore.data.map { preferences ->
            AppSettings(
                serverUrl = preferences[SERVER_URL]?.let(::normalizeServerUrl)
                    ?: normalizeServerUrl(BuildConfig.SERVER_BASE_URL) ?: BuildConfig.SERVER_BASE_URL,
                autoStartOnBoot = preferences[AUTO_START_ON_BOOT] ?: false,
                deviceName = preferences[SETTINGS_DEVICE_NAME] ?: "",
                language = preferences[LANGUAGE] ?: "system",
                autoAcceptFileOffers = preferences[AUTO_ACCEPT_FILE_OFFERS] ?: true,
            )
        }

    val session: Flow<Session?> =
        dataStore.data.map { preferences ->
            val userId = preferences[SESSION_USER_ID]
            val accessToken = preferences[SESSION_ACCESS_TOKEN]
            val refreshToken = preferences[SESSION_REFRESH_TOKEN]
            val expiresAt = preferences[SESSION_ACCESS_EXPIRES_AT]
            val refreshAt = preferences[SESSION_ACCESS_REFRESH_AT]
            val email = preferences[SESSION_EMAIL]
            if (userId == null || accessToken == null || refreshToken == null || expiresAt == null) {
                null
            } else {
                Session(
                    userId = userId,
                    accessToken = accessToken,
                    refreshToken = refreshToken,
                    accessTokenExpiresAt = expiresAt,
                    accessTokenRefreshAt = refreshAt ?: (expiresAt - 60_000L),
                    username = preferences[SESSION_USERNAME],
                    email = email,
                )
            }
        }

    val deviceIdentity: Flow<DeviceIdentity?> =
        dataStore.data.map { preferences ->
            val userId = preferences[DEVICE_USER_ID]
            val deviceId = preferences[DEVICE_ID]
            val name = preferences[DEVICE_NAME]
            val type = preferences[DEVICE_TYPE]
            val publicKey = preferences[DEVICE_PUBLIC_KEY]
            val privateKey = preferences[DEVICE_PRIVATE_KEY]
            if (
                deviceId == null ||
                name == null ||
                type == null ||
                publicKey == null ||
                privateKey == null
            ) {
                null
            } else {
                DeviceIdentity(
                    userId = userId?.takeIf { it.isNotBlank() },
                    deviceId = deviceId,
                    name = name,
                    type = type,
                    publicKey = publicKey,
                    privateKey = privateKey,
                    cloudKeySyncPending = preferences[DEVICE_CLOUD_KEY_SYNC_PENDING] ?: false,
                )
            }
        }

    val recentWakeOnLanMacs: Flow<List<String>> =
        dataStore.data.map { preferences ->
            decodeRecentWakeOnLanMacs(preferences[RECENT_WAKE_ON_LAN_MACS])
        }

    val onboardingCompleted: Flow<Boolean> =
        dataStore.data.map { preferences ->
            preferences[ONBOARDING_COMPLETED] ?: false
        }

    val developerModeEnabled: Flow<Boolean> =
        dataStore.data.map { preferences ->
            preferences[DEVELOPER_MODE_ENABLED] ?: BuildConfig.DEBUG
        }

    val trafficRecordingEnabled: Flow<Boolean> =
        dataStore.data.map { preferences ->
            preferences[TRAFFIC_RECORDING_ENABLED]
                ?: (preferences[DEVELOPER_MODE_ENABLED] ?: BuildConfig.DEBUG)
        }

    suspend fun currentSettings(): AppSettings = settings.first()

    suspend fun currentSession(): Session? = session.first()

    suspend fun currentDeviceIdentity(): DeviceIdentity? = deviceIdentity.first()

    suspend fun saveSettings(settings: AppSettings) {
        dataStore.edit { preferences ->
            preferences[SERVER_URL] = requireNotNull(normalizeServerUrl(settings.serverUrl)) { "invalid server URL" }
            preferences[AUTO_START_ON_BOOT] = settings.autoStartOnBoot
            preferences[SETTINGS_DEVICE_NAME] = settings.deviceName.trim()
            preferences[LANGUAGE] = settings.language
            preferences[AUTO_ACCEPT_FILE_OFFERS] = settings.autoAcceptFileOffers
        }
    }

    suspend fun saveServerUrl(serverUrl: String) {
        dataStore.edit { preferences ->
            preferences[SERVER_URL] = requireNotNull(normalizeServerUrl(serverUrl)) { "invalid server URL" }
        }
    }

    suspend fun savedCredential(serverUrl: String): SavedCredential? {
        val normalizedUrl = requireNotNull(normalizeServerUrl(serverUrl)) { "invalid server URL" }
        var credential: SavedCredential? = null
        // Read and discard an invalid ciphertext in the same transaction, so a concurrent save is not erased.
        dataStore.edit { preferences ->
            val records = decodeCredentials(preferences[SAVED_CREDENTIALS])
            val record = records[normalizedUrl] ?: return@edit
            val password = if (record.rememberPassword && record.encryptedPassword != null) {
                try {
                    credentialCipher.decrypt(normalizedUrl, record.encryptedPassword)
                } catch (_: Exception) {
                    null
                }
            } else null
            val remember = record.rememberPassword && password != null
            if (password == null && (record.encryptedPassword != null || record.rememberPassword)) {
                preferences[SAVED_CREDENTIALS] = Json.encodeToString(
                    records + (normalizedUrl to record.copy(encryptedPassword = null, rememberPassword = false)),
                )
            }
            credential = SavedCredential(record.identifier, password, remember)
        }
        return credential
    }

    suspend fun saveCredential(serverUrl: String, identifier: String, password: String, rememberPassword: Boolean) {
        val normalizedUrl = requireNotNull(normalizeServerUrl(serverUrl)) { "invalid server URL" }
        // A temporarily unavailable Keystore must not turn a successful login into a failure.
        val encrypted = if (rememberPassword) {
            try {
                credentialCipher.encrypt(normalizedUrl, password)
            } catch (_: Exception) {
                null
            }
        } else null
        val record = SavedCredentialRecord(identifier.trim(), encrypted, rememberPassword && encrypted != null)
        dataStore.edit { preferences ->
            preferences[SAVED_CREDENTIALS] = Json.encodeToString(
                decodeCredentials(preferences[SAVED_CREDENTIALS]) + (normalizedUrl to record),
            )
        }
    }

    private fun decodeCredentials(value: String?): Map<String, SavedCredentialRecord> =
        value?.let { runCatching { Json.decodeFromString<Map<String, SavedCredentialRecord>>(it) }.getOrNull() }
            ?: emptyMap()

    suspend fun completeOnboarding() {
        dataStore.edit { preferences ->
            preferences[ONBOARDING_COMPLETED] = true
        }
    }

    suspend fun setDeveloperModeEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[DEVELOPER_MODE_ENABLED] = enabled
            if (!enabled) preferences[TRAFFIC_RECORDING_ENABLED] = false
        }
    }

    suspend fun disableDeveloperBehavior() {
        dataStore.edit { preferences ->
            preferences[TRAFFIC_RECORDING_ENABLED] = false
        }
    }

    suspend fun setTrafficRecordingEnabled(enabled: Boolean) {
        dataStore.edit { it[TRAFFIC_RECORDING_ENABLED] = enabled }
    }

    suspend fun rememberWakeOnLanMac(mac: String) {
        val normalizedMac = normalizeWakeOnLanMac(mac)
            ?: throw IllegalArgumentException("invalid Wake-on-LAN MAC address")
        dataStore.edit { preferences ->
            preferences[RECENT_WAKE_ON_LAN_MACS] = updateRecentWakeOnLanMacs(
                decodeRecentWakeOnLanMacs(preferences[RECENT_WAKE_ON_LAN_MACS]),
                normalizedMac,
            ).joinToString(RECENT_WAKE_ON_LAN_MACS_SEPARATOR)
        }
    }

    suspend fun saveSession(session: Session, serverUrl: String? = null) {
        val normalizedUrl = serverUrl?.let { requireNotNull(normalizeServerUrl(it)) { "invalid server URL" } }
        dataStore.edit { preferences ->
            normalizedUrl?.let { preferences[SERVER_URL] = it }
            preferences[SESSION_USER_ID] = session.userId
            preferences[SESSION_ACCESS_TOKEN] = session.accessToken
            preferences[SESSION_REFRESH_TOKEN] = session.refreshToken
            preferences[SESSION_ACCESS_EXPIRES_AT] = session.accessTokenExpiresAt
            preferences[SESSION_ACCESS_REFRESH_AT] = session.accessTokenRefreshAt
            session.username?.let { preferences[SESSION_USERNAME] = it } ?: preferences.remove(SESSION_USERNAME)
            session.email?.let { preferences[SESSION_EMAIL] = it } ?: preferences.remove(SESSION_EMAIL)
        }
    }

    suspend fun clearSession() {
        dataStore.edit { preferences ->
            preferences.remove(SESSION_USER_ID)
            preferences.remove(SESSION_ACCESS_TOKEN)
            preferences.remove(SESSION_REFRESH_TOKEN)
            preferences.remove(SESSION_ACCESS_EXPIRES_AT)
            preferences.remove(SESSION_ACCESS_REFRESH_AT)
            preferences.remove(SESSION_USERNAME)
            preferences.remove(SESSION_EMAIL)
        }
    }

    suspend fun saveDeviceIdentity(identity: DeviceIdentity) {
        dataStore.edit { preferences ->
            identity.userId?.let { preferences[DEVICE_USER_ID] = it } ?: preferences.remove(DEVICE_USER_ID)
            preferences[DEVICE_ID] = identity.deviceId
            preferences.remove(DEVICE_SECRET)
            preferences[DEVICE_NAME] = identity.name
            preferences[DEVICE_TYPE] = identity.type
            preferences[DEVICE_PUBLIC_KEY] = identity.publicKey
            preferences[DEVICE_PRIVATE_KEY] = identity.privateKey
            preferences[DEVICE_CLOUD_KEY_SYNC_PENDING] = identity.cloudKeySyncPending
        }
    }

    suspend fun clearDeviceIdentity() {
        dataStore.edit { preferences ->
            preferences.remove(DEVICE_USER_ID)
            preferences.remove(DEVICE_ID)
            preferences.remove(DEVICE_SECRET)
            preferences.remove(DEVICE_NAME)
            preferences.remove(DEVICE_TYPE)
            preferences.remove(DEVICE_PUBLIC_KEY)
            preferences.remove(DEVICE_PRIVATE_KEY)
            preferences.remove(DEVICE_CLOUD_KEY_SYNC_PENDING)
        }
    }

    companion object {
        private val SAVED_CREDENTIALS = stringPreferencesKey("saved_credentials")
        private val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        private val DEVICE_ID = stringPreferencesKey("device_id")
        private val DEVICE_CLOUD_KEY_SYNC_PENDING = booleanPreferencesKey("device_cloud_key_sync_pending")
        private val DEVICE_NAME = stringPreferencesKey("device_name")
        private val DEVICE_PRIVATE_KEY = stringPreferencesKey("device_private_key")
        private val DEVICE_PUBLIC_KEY = stringPreferencesKey("device_public_key")
        private val DEVICE_SECRET = stringPreferencesKey("device_secret")
        private val DEVICE_TYPE = stringPreferencesKey("device_type")
        private val DEVICE_USER_ID = stringPreferencesKey("device_user_id")
        private val SERVER_URL = stringPreferencesKey("server_url")
        private val SETTINGS_DEVICE_NAME = stringPreferencesKey("settings_device_name")
        private val SESSION_ACCESS_EXPIRES_AT = longPreferencesKey("session_access_expires_at")
        private val SESSION_ACCESS_REFRESH_AT = longPreferencesKey("session_access_refresh_at")
        private val SESSION_ACCESS_TOKEN = stringPreferencesKey("session_access_token")
        private val SESSION_REFRESH_TOKEN = stringPreferencesKey("session_refresh_token")
        private val SESSION_USER_ID = stringPreferencesKey("session_user_id")
        private val SESSION_USERNAME = stringPreferencesKey("session_username")
        private val SESSION_EMAIL = stringPreferencesKey("session_email")
        private val LANGUAGE = stringPreferencesKey("language")
        private val AUTO_ACCEPT_FILE_OFFERS = booleanPreferencesKey("auto_accept_file_offers")
        private val DEVELOPER_MODE_ENABLED = booleanPreferencesKey("developer_mode_enabled")
        private val TRAFFIC_RECORDING_ENABLED = booleanPreferencesKey("traffic_recording_enabled")
        private val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        private val RECENT_WAKE_ON_LAN_MACS = stringPreferencesKey("recent_wake_on_lan_macs")
        private const val RECENT_WAKE_ON_LAN_MACS_SEPARATOR = ","

    }
}

data class SavedCredential(val identifier: String, val password: String?, val rememberPassword: Boolean)

@Serializable
private data class SavedCredentialRecord(
    val identifier: String,
    val encryptedPassword: String?,
    val rememberPassword: Boolean,
)

internal fun normalizeWakeOnLanMac(value: String): String? {
    val normalized = value.trim().replace('-', ':').uppercase(Locale.ROOT)
    return normalized.takeIf { mac ->
        mac.length == 17 && mac.split(':').all { part ->
            part.length == 2 && part.all { character ->
                character in '0'..'9' || character in 'A'..'F'
            }
        }
    }
}

internal fun decodeRecentWakeOnLanMacs(value: String?): List<String> =
    value.orEmpty()
        .split(',')
        .mapNotNull(::normalizeWakeOnLanMac)
        .distinct()
        .take(MAX_RECENT_WAKE_ON_LAN_MACS)

internal fun updateRecentWakeOnLanMacs(current: List<String>, mac: String): List<String> =
    (listOf(mac) + current.filter { it != mac }).take(MAX_RECENT_WAKE_ON_LAN_MACS)

private const val MAX_RECENT_WAKE_ON_LAN_MACS = 8
