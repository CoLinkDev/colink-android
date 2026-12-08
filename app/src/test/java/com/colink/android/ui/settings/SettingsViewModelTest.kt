package com.colink.android.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModelStore
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.developer.DeveloperModeManager
import com.colink.android.domain.model.AppSettings
import com.colink.android.domain.model.Session
import com.colink.android.domain.repository.AuthRepository
import com.colink.android.network.ConnectionManager
import com.colink.android.util.LocaleHelper
import io.mockk.*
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
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val context = mockk<Context>(relaxed = true)
    private val settings = mockk<SettingsDataStore>(relaxed = true)
    private val connection = mockk<ConnectionManager>(relaxed = true)
    private val auth = mockk<AuthRepository>(relaxed = true)
    private val developer = mockk<DeveloperModeManager>()
    private val store = ViewModelStore()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(LocaleHelper)
        every { LocaleHelper.localized(context) } returns context
        every { settings.settings } returns MutableStateFlow(AppSettings("https://old.test"))
        every { auth.session } returns MutableStateFlow(null)
        every { developer.enabled } returns MutableStateFlow(false)
        coEvery { settings.currentSettings() } returns AppSettings("https://old.test")
        coEvery { auth.switchServer(any()) } returns Result.success(Unit)
    }

    @After fun tearDown() {
        store.clear()
        unmockkObject(LocaleHelper)
        Dispatchers.resetMain()
    }

    @Test
    fun loggedInSwitchStopsCloudBeforeClearingAccountAndApplyingSettings() = runBlocking {
        coEvery { settings.currentSession() } returns Session("user", "token", "refresh", 1000, 500)
        val viewModel = viewModel()
        viewModel.saveServerUrl("HTTPS://NEW.TEST/")
        withTimeout(5_000) { viewModel.uiState.first { !it.saving } }
        coVerifyOrder {
            connection.stopCloudAndJoin()
            auth.switchServer("https://new.test")
            connection.applySettings()
        }
        coVerify(exactly = 0) { settings.saveServerUrl(any()) }
    }

    @Test
    fun loggedOutSwitchSavesDirectlyWithoutLoggingOut() = runBlocking {
        coEvery { settings.currentSession() } returns null
        val viewModel = viewModel()
        viewModel.saveServerUrl("HTTPS://NEW.TEST/")
        withTimeout(5_000) { viewModel.uiState.first { !it.saving } }
        coVerifyOrder {
            settings.saveServerUrl("https://new.test")
            connection.applySettings()
        }
        coVerify(exactly = 0) { auth.switchServer(any()) }
        coVerify(exactly = 0) { connection.stopCloudAndJoin() }
    }

    @Test
    fun equivalentUrlDoesNotDisconnectOrRewrite() = runBlocking {
        val viewModel = viewModel()
        viewModel.saveServerUrl(" HTTPS://OLD.TEST/// ")
        withTimeout(5_000) { viewModel.uiState.first { !it.saving } }
        coVerify(exactly = 0) { auth.switchServer(any()) }
        coVerify(exactly = 0) { settings.saveServerUrl(any()) }
        coVerify(exactly = 0) { connection.stopCloudAndJoin() }
        verify(exactly = 0) { connection.applySettings() }
    }

    private fun viewModel() = SettingsViewModel(
        context, settings, connection, mockk(relaxed = true), developer, mockk(relaxed = true), auth,
    ).also { store.put("settings", it) }
}
