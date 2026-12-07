package com.colink.android.network.filev4

import com.colink.android.crypto.KeyManager
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.domain.model.AppSettings
import com.colink.android.domain.model.DeviceIdentity
import com.colink.android.domain.model.Session
import com.colink.android.domain.repository.DeviceRepository
import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.developer.TunnelRestFault
import com.colink.android.developer.TunnelRestFaultError
import com.colink.android.developer.TunnelRestOperation
import com.colink.android.network.tunnel.TunnelAllocation
import com.colink.android.network.tunnel.TunnelException
import com.colink.android.network.tunnel.TunnelNodeConnector
import com.colink.android.network.tunnel.TunnelRequestIdentity
import com.colink.android.network.tunnel.TunnelRequestSigner
import com.colink.android.network.tunnel.TunnelRestClient
import com.colink.android.network.tunnel.TunnelServerError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4TunnelBrokerTest {
    private val settingsDataStore = mockk<SettingsDataStore>()
    private val deviceRepository = mockk<DeviceRepository>()
    private val restClient = mockk<TunnelRestClient>()
    private val nodeConnector = mockk<TunnelNodeConnector>()
    private val requestSigner = mockk<TunnelRequestSigner>(relaxed = true)
    private val broker = FileV4TunnelBroker(
        settingsDataStore,
        deviceRepository,
        restClient,
        nodeConnector,
        requestSigner,
    )
    private val session = Session(
        userId = ACCOUNT_ID.uppercase(),
        accessToken = "token",
        refreshToken = "refresh",
        accessTokenExpiresAt = Long.MAX_VALUE,
        accessTokenRefreshAt = Long.MAX_VALUE,
    )
    private val identity = identity("old-public", "old-private")
    private val allocation = TunnelAllocation(
        tunnelId = TUNNEL_ID,
        nodeUrl = "wss://node.example/tunnel/v1",
        ticket = "ticket",
        receivedAtMonotonicMillis = 0,
        ticketDeadlineMillis = 1,
        exchangeDeadlineMillis = 2,
        requestId = "0b7d9c3e-2a41-4f6e-8c5d-7e9f1a2b3c4d",
    )

    @Test
    fun injectedKeyOutOfSyncOnceSyncsKeyAndRetriesSuccessfully() = runBlocking {
        setUpCommon()
        val manager = DeveloperFaultManager().apply {
            setTunnelRest(TunnelRestFault(error = TunnelRestFaultError.Code2021, remaining = 1))
        }
        val synced = identity("new-public", "new-private")
        coEvery { deviceRepository.ensureDeviceIdentity(session) } returns Result.success(synced)
        coEvery {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        } coAnswers {
            manager.tunnelRestFailure(TunnelRestOperation.Allocate)?.let { throw it }
            allocation
        }

        assertSame(allocation, broker.allocateClient(PEER_ID))

        coVerify(exactly = 1) { deviceRepository.ensureDeviceIdentity(session) }
        coVerify(exactly = 2) { restClient.allocate(any(), any(), any(), PEER_ID, any(), any()) }
    }

    @Test
    fun injectedKeyOutOfSyncTwiceFailsAfterSingleCorrectiveRetry() = runBlocking {
        setUpCommon()
        val manager = DeveloperFaultManager().apply {
            setTunnelRest(TunnelRestFault(error = TunnelRestFaultError.Code2021, remaining = 2))
        }
        coEvery { deviceRepository.ensureDeviceIdentity(session) } returns Result.success(identity)
        coEvery {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        } coAnswers {
            manager.tunnelRestFailure(TunnelRestOperation.Allocate)?.let { throw it }
            allocation
        }

        val failure = runCatching { broker.allocateClient(PEER_ID) }.exceptionOrNull()

        assertEquals(2021, (failure as TunnelException.Server).code)
        assertEquals(false, failure.isRetryable)
        coVerify(exactly = 1) { deviceRepository.ensureDeviceIdentity(session) }
        coVerify(exactly = 2) { restClient.allocate(any(), any(), any(), PEER_ID, any(), any()) }
    }

    @Test
    fun injectedClockSkewOnceCorrectsWithLocalTimeAndRetriesSuccessfully() = runBlocking {
        setUpCommon()
        val manager = DeveloperFaultManager().apply {
            setTunnelRest(TunnelRestFault(error = TunnelRestFaultError.Code2022, remaining = 1))
        }
        coEvery {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        } coAnswers {
            manager.tunnelRestFailure(TunnelRestOperation.Allocate)?.let { throw it }
            allocation
        }
        val actualSigner = TunnelRequestSigner(KeyManager())
        val actualBroker = FileV4TunnelBroker(
            settingsDataStore,
            deviceRepository,
            restClient,
            nodeConnector,
            actualSigner,
        )

        assertSame(allocation, actualBroker.allocateClient(PEER_ID))

        assertTrue(kotlin.math.abs(actualSigner.currentClockOffsetMillis()) < 5_000)
        coVerify(exactly = 2) { restClient.allocate(any(), any(), any(), PEER_ID, any(), any()) }
    }

    @Test
    fun keyOutOfSyncRegistersIdentityThenRetriesOnceWithFreshIdentity() = runBlocking {
        setUpCommon()
        val synced = identity("new-public", "new-private")
        coEvery { deviceRepository.ensureDeviceIdentity(session) } returns Result.success(synced)
        val identities = mutableListOf<TunnelRequestIdentity>()
        val requestIds = mutableListOf<String>()
        coEvery {
            restClient.allocate(any(), any(), capture(identities), PEER_ID, capture(requestIds), any())
        } throws
            serverError(2021, TunnelServerError.DEVICE_KEY_OUT_OF_SYNC) andThen allocation

        assertSame(allocation, broker.allocateClient(PEER_ID))

        assertEquals(listOf(identity.publicKey, synced.publicKey), identities.map { it.publicKey })
        assertEquals(listOf(ACCOUNT_ID, ACCOUNT_ID), identities.map { it.accountId })
        assertEquals(1, requestIds.distinct().size)
        coVerify(exactly = 1) { deviceRepository.ensureDeviceIdentity(session) }
        coVerify(exactly = 2) {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        }
    }

    @Test
    fun clockSkewStoresOffsetThenRetriesOnce() = runBlocking {
        setUpCommon()
        coEvery {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        } throws
            serverError(2022, TunnelServerError.DEVICE_CLOCK_SKEW, SERVER_TIME) andThen allocation

        assertSame(allocation, broker.allocateClient(PEER_ID))

        verify(exactly = 1) { requestSigner.updateServerTime(SERVER_TIME) }
        coVerify(exactly = 2) {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        }
    }

    @Test
    fun invalidSignatureIsNotRetried() = runBlocking {
        setUpCommon()
        val expected = serverError(2020, TunnelServerError.DEVICE_SIGNATURE_INVALID)
        coEvery {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        } throws expected

        val actual = runCatching { broker.allocateClient(PEER_ID) }.exceptionOrNull()

        assertSame(expected, actual)
        assertEquals(false, expected.isRetryable)
        coVerify(exactly = 1) {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        }
        coVerify(exactly = 0) { deviceRepository.ensureDeviceIdentity(any()) }
        verify(exactly = 0) { requestSigner.updateServerTime(any()) }
    }

    @Test
    fun eachRecoveryKindIsAttemptedAtMostOnce() = runBlocking {
        setUpCommon()
        coEvery { deviceRepository.ensureDeviceIdentity(session) } returns Result.success(identity)
        coEvery {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        } throws serverError(2021, TunnelServerError.DEVICE_KEY_OUT_OF_SYNC)

        val error = runCatching { broker.allocateClient(PEER_ID) }.exceptionOrNull() as TunnelException.Server

        assertEquals(2021, error.code)
        assertEquals(false, error.isRetryable)
        coVerify(exactly = 1) { deviceRepository.ensureDeviceIdentity(session) }
        coVerify(exactly = 2) {
            restClient.allocate(any(), any(), any(), PEER_ID, any(), any())
        }
    }

    private fun setUpCommon() {
        coEvery { settingsDataStore.currentSession() } returns session
        coEvery { settingsDataStore.currentSettings() } returns AppSettings("https://example.test")
        coEvery { deviceRepository.localDeviceIdentity() } returns identity
    }

    private fun identity(publicKey: String, privateKey: String) = DeviceIdentity(
        userId = ACCOUNT_ID,
        deviceId = DEVICE_ID,
        name = "device",
        type = "android",
        publicKey = Base64.getEncoder().encodeToString(publicKey.encodeToByteArray()),
        privateKey = Base64.getEncoder().encodeToString(privateKey.encodeToByteArray()),
    )

    private fun serverError(
        code: Int,
        kind: TunnelServerError,
        serverTime: Long? = null,
    ) = TunnelException.Server(kind, code, if (code == 2021) 409 else 400, "failure", serverTime)

    private companion object {
        const val ACCOUNT_ID = "550e8400-e29b-41d4-a716-446655440000"
        const val DEVICE_ID = "660e8400-e29b-41d4-a716-446655440001"
        const val PEER_ID = "770e8400-e29b-41d4-a716-446655440002"
        const val TUNNEL_ID = "a1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e"
        const val SERVER_TIME = 1_764_563_400_999L
    }
}
