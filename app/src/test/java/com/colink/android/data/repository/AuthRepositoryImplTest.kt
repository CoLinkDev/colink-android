package com.colink.android.data.repository

import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.data.remote.api.AuthApi
import com.colink.android.data.remote.dto.AuthResponseDto
import com.colink.android.domain.model.DeviceIdentity
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.colink.android.data.remote.dto.ApiEnvelope
import com.colink.android.data.remote.dto.RefreshResponseDto
import com.colink.android.data.remote.dto.UserProfileDto
import com.colink.android.domain.model.AppSettings
import com.colink.android.domain.model.Session
import com.colink.android.domain.repository.DeviceRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthRepositoryImplTest {
    private val authApi = mockk<AuthApi>()
    private val settingsDataStore = mockk<SettingsDataStore>()
    private val deviceRepository = mockk<DeviceRepository>(relaxed = true)
    private val notesScopeManager = mockk<NotesScopeManager>(relaxed = true)

    @Test
    fun concurrentSessionRequestsShareSingleTokenRefresh() = runTest {
        var storedSession = expiringSession()
        every { settingsDataStore.session } returns MutableStateFlow(storedSession)
        coEvery { settingsDataStore.currentSession() } answers { storedSession }
        coEvery { settingsDataStore.currentSettings() } returns AppSettings("https://example.test")
        coEvery { settingsDataStore.saveSession(any()) } coAnswers {
            storedSession = firstArg()
        }
        coEvery { authApi.refresh(any(), any()) } coAnswers {
            delay(100)
            ApiEnvelope(
                code = 0,
                data = RefreshResponseDto(
                    token = "new-access",
                    refreshToken = "new-refresh",
                    expiresIn = 3_600,
                ),
                message = "ok",
            )
        }
        val repository = AuthRepositoryImpl(
            authApi,
            settingsDataStore,
            deviceRepository,
            notesScopeManager,
        )

        val sessions = List(8) { async { repository.currentSession().getOrThrow() } }.awaitAll()

        assertEquals(List(8) { "new-access" }, sessions.map(Session::accessToken))
        coVerify(exactly = 1) { authApi.refresh(any(), any()) }
        coVerify(exactly = 1) { settingsDataStore.saveSession(any()) }
    }

    @Test
    fun validSessionDoesNotCallRefreshEndpoint() = runTest {
        val session = expiringSession().copy(
            accessTokenRefreshAt = System.currentTimeMillis() + 60_000,
        )
        every { settingsDataStore.session } returns MutableStateFlow(session)
        coEvery { settingsDataStore.currentSession() } returns session
        val repository = AuthRepositoryImpl(
            authApi,
            settingsDataStore,
            deviceRepository,
            notesScopeManager,
        )

        val result = repository.currentSession().getOrThrow()

        assertEquals(session, result)
        coVerify(exactly = 0) { authApi.refresh(any(), any()) }
    }

    @Test
    fun logoutClearsLocalSessionBeforeRemoteLogoutCompletes() = runTest {
        var storedSession: Session? = expiringSession()
        val sessionFlow = MutableStateFlow(storedSession)
        every { settingsDataStore.session } returns sessionFlow
        coEvery { settingsDataStore.currentSession() } answers { storedSession }
        coEvery { settingsDataStore.currentSettings() } returns AppSettings("https://example.test")
        coEvery { settingsDataStore.clearSession() } coAnswers {
            storedSession = null
            sessionFlow.value = null
        }
        coEvery { deviceRepository.clearCloudTrust() } returns Result.success(Unit)
        coEvery { authApi.logout(any(), any(), any()) } coAnswers {
            delay(10_000)
            ApiEnvelope(code = 0, data = JsonNull, message = "ok")
        }
        val repository = AuthRepositoryImpl(
            authApi,
            settingsDataStore,
            deviceRepository,
            notesScopeManager,
        )

        val logout = async { repository.logout() }
        testScheduler.runCurrent()

        assertNull(storedSession)
        assertTrue(logout.await().isSuccess)
        coVerify(exactly = 1) { settingsDataStore.clearSession() }
        coVerifyOrder {
            notesScopeManager.releaseAccount("https://example.test", "user-1")
            settingsDataStore.clearSession()
        }
    }

    @Test
    fun profileRefreshCannotRestoreSessionAfterLogout() = runTest {
        var storedSession: Session? = expiringSession().copy(
            accessTokenRefreshAt = System.currentTimeMillis() + 60_000,
        )
        val sessionFlow = MutableStateFlow(storedSession)
        val profileResponse = CompletableDeferred<ApiEnvelope<UserProfileDto>>()
        every { settingsDataStore.session } returns sessionFlow
        coEvery { settingsDataStore.currentSession() } answers { storedSession }
        coEvery { settingsDataStore.currentSettings() } returns AppSettings("https://example.test")
        coEvery { settingsDataStore.clearSession() } coAnswers {
            storedSession = null
            sessionFlow.value = null
        }
        coEvery { deviceRepository.clearCloudTrust() } returns Result.success(Unit)
        coEvery { authApi.getProfile(any(), any()) } coAnswers { profileResponse.await() }
        coEvery { authApi.logout(any(), any(), any()) } returns ApiEnvelope(
            code = 0,
            data = JsonNull,
            message = "ok",
        )
        val repository = AuthRepositoryImpl(
            authApi,
            settingsDataStore,
            deviceRepository,
            notesScopeManager,
        )

        val refresh = async { repository.refreshProfile() }
        testScheduler.runCurrent()
        repository.logout().getOrThrow()
        profileResponse.complete(
            ApiEnvelope(
                code = 0,
                data = UserProfileDto(
                    userId = "user-1",
                    username = "alice",
                    email = "alice@example.test",
                ),
                message = "ok",
            ),
        )

        assertTrue(refresh.await().isSuccess)
        assertNull(storedSession)
        coVerify(exactly = 0) { settingsDataStore.saveSession(any()) }
    }

    @Test
    fun loginUsesTargetForEveryRequestAndCommitsOnlyAfterDeviceSync() = runTest {
        prepareLogin()
        val syncComplete = CompletableDeferred<Unit>()
        coEvery { deviceRepository.syncDevices(any(), "https://new.test") } coAnswers {
            syncComplete.await()
            Result.success(emptyList())
        }
        val repository = AuthRepositoryImpl(authApi, settingsDataStore, deviceRepository, notesScopeManager)
        val login = async { repository.login(" HTTPS://NEW.TEST/// ", "alice", "password") }
        testScheduler.runCurrent()
        coVerify(exactly = 0) { settingsDataStore.saveSession(any(), any()) }
        coVerify(exactly = 0) { settingsDataStore.saveServerUrl(any()) }
        syncComplete.complete(Unit)
        assertTrue(login.await().isSuccess)
        coVerifyOrder {
            authApi.login("https://new.test/api/v1/auth/login", any())
            authApi.getProfile("https://new.test/api/v1/me", any())
            deviceRepository.ensureDeviceIdentity(any(), "https://new.test")
            deviceRepository.syncDevices(any(), "https://new.test")
            settingsDataStore.saveSession(any(), "https://new.test")
        }
    }

    @Test
    fun failedLoginDoesNotOverwriteServerSessionOrCredentials() = runTest {
        prepareLogin()
        coEvery { authApi.login(any(), any()) } throws IllegalStateException("login failed")
        val repository = AuthRepositoryImpl(authApi, settingsDataStore, deviceRepository, notesScopeManager)
        assertTrue(repository.login("https://new.test", "alice", "password").isFailure)
        verifyNoLoginCommit()
    }

    @Test
    fun failedDeviceRegistrationDoesNotOverwriteServerSessionOrCredentials() = runTest {
        prepareLogin()
        coEvery { deviceRepository.ensureDeviceIdentity(any(), any()) } returns Result.failure(IllegalStateException("device limit"))
        val repository = AuthRepositoryImpl(authApi, settingsDataStore, deviceRepository, notesScopeManager)
        assertTrue(repository.login("https://new.test", "alice", "password").isFailure)
        verifyNoLoginCommit()
        coVerify(exactly = 0) { deviceRepository.syncDevices(any(), any()) }
    }

    @Test
    fun failedDeviceSyncDoesNotOverwriteServerSessionOrCredentials() = runTest {
        prepareLogin()
        coEvery { deviceRepository.syncDevices(any(), any()) } returns Result.failure(IllegalStateException("sync failed"))
        val repository = AuthRepositoryImpl(authApi, settingsDataStore, deviceRepository, notesScopeManager)
        assertTrue(repository.login("https://new.test", "alice", "password").isFailure)
        verifyNoLoginCommit()
    }

    @Test
    fun serverSwitchReleasesOldNotesAndTrustBeforeSavingWithoutWaitingForRemoteLogout() = runTest {
        var storedSession: Session? = expiringSession()
        var serverUrl = "https://old.test"
        every { settingsDataStore.session } returns MutableStateFlow(storedSession)
        coEvery { settingsDataStore.currentSession() } answers { storedSession }
        coEvery { settingsDataStore.currentSettings() } answers { AppSettings(serverUrl) }
        coEvery { settingsDataStore.clearSession() } coAnswers { storedSession = null }
        coEvery { settingsDataStore.saveServerUrl(any()) } coAnswers { serverUrl = firstArg() }
        coEvery { deviceRepository.clearCloudTrust() } returns Result.success(Unit)
        val logoutStarted = CompletableDeferred<String>()
        val logoutRelease = CompletableDeferred<Unit>()
        coEvery { authApi.logout(any(), any(), any()) } coAnswers {
            logoutStarted.complete(firstArg())
            logoutRelease.await()
            ApiEnvelope(code = 0, data = JsonNull, message = "ok")
        }
        val repository = AuthRepositoryImpl(authApi, settingsDataStore, deviceRepository, notesScopeManager)
        try {
            repository.switchServer("HTTPS://NEW.TEST/").getOrThrow()
            assertNull(storedSession)
            assertEquals("https://new.test", serverUrl)
            val logoutUrl = withContext(Dispatchers.Default) {
                withTimeout(5_000) { logoutStarted.await() }
            }
            assertEquals("https://old.test/api/v1/auth/logout", logoutUrl)
            coVerifyOrder {
                notesScopeManager.releaseAccount("https://old.test", "user-1")
                settingsDataStore.clearSession()
                deviceRepository.clearCloudTrust()
                settingsDataStore.saveServerUrl("https://new.test")
            }
        } finally {
            logoutRelease.complete(Unit)
        }
    }

    private fun prepareLogin() {
        every { settingsDataStore.session } returns MutableStateFlow(null)
        coEvery { settingsDataStore.currentSettings() } returns AppSettings("https://old.test")
        coEvery { authApi.login(any(), any()) } returns ApiEnvelope(
            code = 0, data = AuthResponseDto("user-1", "access", "refresh", 3600), message = "ok",
        )
        coEvery { authApi.getProfile(any(), any()) } returns ApiEnvelope(
            code = 0, data = UserProfileDto("user-1", "alice", "alice@example.test"), message = "ok",
        )
        coEvery { deviceRepository.ensureDeviceIdentity(any(), any()) } returns Result.success(mockk<DeviceIdentity>())
        coEvery { deviceRepository.syncDevices(any(), any()) } returns Result.success(emptyList())
        coEvery { settingsDataStore.saveSession(any(), any()) } returns Unit
    }

    private fun verifyNoLoginCommit() {
        coVerify(exactly = 0) { settingsDataStore.saveServerUrl(any()) }
        coVerify(exactly = 0) { settingsDataStore.saveSession(any(), any()) }
        coVerify(exactly = 0) { settingsDataStore.saveCredential(any(), any(), any(), any()) }
    }

    private fun expiringSession(): Session = Session(
        userId = "user-1",
        accessToken = "old-access",
        refreshToken = "old-refresh",
        accessTokenExpiresAt = System.currentTimeMillis() + 60_000,
        accessTokenRefreshAt = 0,
        email = "alice@example.test",
    )
}
