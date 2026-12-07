package com.colink.android.network.filev4

import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.domain.model.DeviceIdentity
import com.colink.android.domain.model.Session
import com.colink.android.domain.repository.DeviceRepository
import com.colink.android.network.tunnel.TunnelAllocation
import com.colink.android.network.tunnel.TunnelAvailabilityResult
import com.colink.android.network.tunnel.TunnelException
import com.colink.android.network.tunnel.TunnelNodeConnector
import com.colink.android.network.tunnel.TunnelRequestIdentity
import com.colink.android.network.tunnel.TunnelRequestSigner
import com.colink.android.network.tunnel.TunnelRestClient
import com.colink.android.network.tunnel.TunnelServerError
import com.colink.android.network.tunnel.TunnelSocket
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Resolves authenticated tunnel API calls and node connections for file-v4 sessions. */
@Singleton
class FileV4TunnelBroker @Inject constructor(
    private val settingsDataStore: SettingsDataStore,
    private val deviceRepository: DeviceRepository,
    private val restClient: TunnelRestClient,
    private val nodeConnector: TunnelNodeConnector,
    private val requestSigner: TunnelRequestSigner,
) {
    suspend fun isAvailable(): Boolean {
        val auth = settingsDataStore.currentSession() ?: return false
        val settings = settingsDataStore.currentSettings()
        return runCatching {
            signedCall(auth) { identity ->
                restClient.availability(settings.serverUrl, auth.accessToken, identity)
            }
        }.getOrNull().let { result ->
            result is TunnelAvailabilityResult.Supported && result.availability.available
        }
    }

    suspend fun allocateClient(peerDeviceId: String): TunnelAllocation {
        val auth = requireSession()
        val settings = settingsDataStore.currentSettings()
        val requestId = UUID.randomUUID().toString()
        return signedCall(auth) { identity ->
            restClient.allocate(
                serverUrl = settings.serverUrl,
                accessToken = auth.accessToken,
                identity = identity,
                peerDeviceId = peerDeviceId,
                requestId = requestId,
            )
        }
    }

    suspend fun connect(allocation: TunnelAllocation): TunnelSocket = nodeConnector.connect(allocation)

    suspend fun cancel(tunnelId: String) {
        val auth = requireSession()
        val settings = settingsDataStore.currentSettings()
        signedCall(auth) { identity ->
            restClient.cancel(settings.serverUrl, auth.accessToken, identity, tunnelId)
        }
    }

    suspend fun connectServer(tunnelId: String): TunnelSocket {
        val auth = requireSession()
        val settings = settingsDataStore.currentSettings()
        val ticket = signedCall(auth) { identity ->
            restClient.ticket(settings.serverUrl, auth.accessToken, identity, tunnelId)
        }
        return nodeConnector.connect(ticket)
    }

    private suspend fun <T> signedCall(
        session: Session,
        operation: suspend (TunnelRequestIdentity) -> T,
    ): T {
        var identity = requireLocalIdentity()
        var keySyncRetried = false
        var clockRetried = false
        while (true) {
            try {
                return operation(TunnelRequestIdentity.from(session.userId, identity))
            } catch (error: TunnelException.Server) {
                when (error.kind) {
                    TunnelServerError.DEVICE_KEY_OUT_OF_SYNC -> {
                        if (keySyncRetried) throw error
                        identity = deviceRepository.ensureDeviceIdentity(session).getOrThrow()
                        keySyncRetried = true
                    }
                    TunnelServerError.DEVICE_CLOCK_SKEW -> {
                        if (clockRetried) throw error
                        val serverTime = error.serverTimeMillis ?: throw error
                        requestSigner.updateServerTime(serverTime)
                        clockRetried = true
                    }
                    else -> throw error
                }
            }
        }
    }

    private suspend fun requireLocalIdentity(): DeviceIdentity =
        deviceRepository.localDeviceIdentity() ?: error("Current device is not registered")

    private suspend fun requireSession(): Session =
        settingsDataStore.currentSession() ?: error("Not signed in")
}
