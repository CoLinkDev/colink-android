package com.colink.android.data.local.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.colink.android.BuildConfig
import com.colink.android.crypto.AesGcmCredentialCipher
import com.colink.android.crypto.CredentialCipher
import com.colink.android.domain.model.AppSettings
import com.colink.android.domain.model.Session
import com.colink.android.util.normalizeServerUrl
import javax.crypto.KeyGenerator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsDataStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun cipher(): CredentialCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmCredentialCipher { key }
    }

    @Test
    fun credentialsAreEncryptedIsolatedAndCanonicalized() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            temporaryFolder.newFolder().resolve("settings.preferences_pb")
        }
        val settings = SettingsDataStore(store, cipher())
        assertNull(settings.savedCredential("https://new.test"))
        settings.saveCredential(" HTTPS://A.TEST/// ", "alice", "secret-a", true)
        settings.saveCredential("https://b.test", "bob", "secret-b", true)
        assertEquals(SavedCredential("alice", "secret-a", true), settings.savedCredential("https://a.test"))
        assertEquals(SavedCredential("bob", "secret-b", true), settings.savedCredential("https://b.test/"))
        val raw = store.data.first()[stringPreferencesKey("saved_credentials")]!!
        assertFalse(raw.contains("secret-a"))
        assertFalse(raw.contains("secret-b"))

        settings.saveCredential("https://a.test", "alice-new", "unused", false)
        assertEquals(SavedCredential("alice-new", null, false), settings.savedCredential("https://a.test"))
        assertEquals("secret-b", settings.savedCredential("https://b.test")?.password)
        assertFalse(store.data.first()[stringPreferencesKey("saved_credentials")]!!.contains("unused"))
    }

    @Test
    fun copiedCiphertextWithWrongServerAadIsDiscardedPermanently() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            temporaryFolder.newFolder().resolve("settings.preferences_pb")
        }
        val settings = SettingsDataStore(store, cipher())
        settings.saveCredential("https://a.test", "alice", "secret", true)
        val key = stringPreferencesKey("saved_credentials")
        store.edit { it[key] = it[key]!!.replace("https://a.test", "https://b.test") }
        assertEquals(SavedCredential("alice", null, false), settings.savedCredential("https://b.test"))
        assertTrue(store.data.first()[key]!!.contains("\"encryptedPassword\":null"))
        assertEquals(SavedCredential("alice", null, false), settings.savedCredential("https://b.test"))
    }

    @Test
    fun unavailableKeyClearsPasswordAndPreservesIdentifier() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            temporaryFolder.newFolder().resolve("settings.preferences_pb")
        }
        val original = SettingsDataStore(store, cipher())
        original.saveCredential("https://a.test", "alice", "secret", true)
        val unavailableCipher = object : CredentialCipher {
            override fun encrypt(serverUrl: String, password: String): String = error("key unavailable")
            override fun decrypt(serverUrl: String, encryptedPassword: String): String = error("key unavailable")
        }
        val restored = SettingsDataStore(store, unavailableCipher)
        assertEquals(SavedCredential("alice", null, false), restored.savedCredential("https://a.test"))
        assertEquals(SavedCredential("alice", null, false), original.savedCredential("https://a.test"))
        restored.saveCredential("https://b.test", "bob", "secret", true)
        assertEquals(SavedCredential("bob", null, false), restored.savedCredential("https://b.test"))
    }

    @Test
    fun invalidStoredUrlsFallBackButInvalidWritesAreRejected() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            temporaryFolder.newFolder().resolve("settings.preferences_pb")
        }
        val settings = SettingsDataStore(store, cipher())
        val fallback = normalizeServerUrl(BuildConfig.SERVER_BASE_URL) ?: BuildConfig.SERVER_BASE_URL
        assertEquals(fallback, settings.currentSettings().serverUrl)
        for (invalid in listOf("", " ", "example.test", "ftp://example.test", "https:///path")) {
            store.edit { it[stringPreferencesKey("server_url")] = invalid }
            assertEquals(fallback, settings.currentSettings().serverUrl)
            assertTrue(runCatching { settings.saveServerUrl(invalid) }.isFailure)
            assertTrue(runCatching { settings.saveSettings(AppSettings(invalid)) }.isFailure)
        }
        settings.saveServerUrl(" HTTPS://A.TEST/// ")
        assertEquals("https://a.test", settings.currentSettings().serverUrl)
        settings.saveSettings(AppSettings("HTTP://B.TEST/"))
        assertEquals("http://b.test", settings.currentSettings().serverUrl)
    }

    @Test
    fun sessionAndTargetServerAreCommittedTogether() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            temporaryFolder.newFolder().resolve("settings.preferences_pb")
        }
        val settings = SettingsDataStore(store, cipher())
        settings.saveServerUrl("https://old.test")
        val session = Session("user", "access", "refresh", 1000, 500)
        settings.saveSession(session, "HTTPS://NEW.TEST/")
        assertEquals("https://new.test", settings.currentSettings().serverUrl)
        assertEquals(session, settings.currentSession())
    }
}
