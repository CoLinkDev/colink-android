package com.colink.android.ui.auth

import androidx.lifecycle.ViewModelStore
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.domain.model.AppSettings
import com.colink.android.domain.repository.AuthRepository
import com.colink.android.network.ConnectionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthViewModelTest {
    private val auth = mockk<AuthRepository>()
    private val settings = mockk<SettingsDataStore>(relaxed = true)
    private val connection = mockk<ConnectionManager>(relaxed = true)
    private val store = ViewModelStore()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { settings.settings } returns MutableStateFlow(AppSettings("https://old.test"))
    }

    @After fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun credentialsAndCloudStartWaitForSuccessfulAuthentication() = runBlocking {
        val authentication = CompletableDeferred<Result<Unit>>()
        val started = CompletableDeferred<Unit>()
        coEvery { auth.login(any(), any(), any()) } coAnswers {
            started.complete(Unit)
            authentication.await()
        }
        val viewModel = AuthViewModel(auth, settings, connection).also { store.put("auth", it) }
        viewModel.login("https://new.test", "alice", "secret", false)
        withTimeout(5_000) { started.await() }
        coVerify(exactly = 0) { settings.saveCredential(any(), any(), any(), any()) }
        verify(exactly = 0) { connection.startCloud() }
        authentication.complete(Result.success(Unit))
        withTimeout(5_000) { viewModel.uiState.first { !it.loading } }
        assertTrue(viewModel.uiState.value.authenticated)
        coVerifyOrder {
            auth.login("https://new.test", "alice", "secret")
            settings.saveCredential("https://new.test", "alice", "secret", false)
            connection.startCloud()
        }
        coVerify(exactly = 0) { settings.saveServerUrl(any()) }
    }

    @Test
    fun failedAuthenticationPreservesCredentialsAndDoesNotConnect() = runBlocking {
        coEvery { auth.login(any(), any(), any()) } returns Result.failure(IllegalStateException("device limit"))
        val viewModel = AuthViewModel(auth, settings, connection).also { store.put("auth", it) }
        viewModel.login("https://new.test", "alice", "secret", true)
        withTimeout(5_000) { viewModel.uiState.first { !it.loading } }
        assertFalse(viewModel.uiState.value.authenticated)
        assertEquals("device limit", viewModel.uiState.value.error)
        coVerify(exactly = 0) { settings.saveCredential(any(), any(), any(), any()) }
        coVerify(exactly = 0) { settings.saveServerUrl(any()) }
        verify(exactly = 0) { connection.startCloud() }
    }
}
