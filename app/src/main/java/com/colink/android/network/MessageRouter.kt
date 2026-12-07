package com.colink.android.network

import android.content.Context
import com.colink.android.R
import com.colink.android.developer.DeveloperModeManager
import com.colink.android.developer.MessageRouteOverride
import com.colink.android.developer.TrafficMonitor
import com.colink.android.network.message.BusinessEnvelope
import com.colink.android.util.CoLinkLog
import com.colink.android.util.LocaleHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MessageRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val developerModeManager: DeveloperModeManager,
    private val trafficMonitor: TrafficMonitor? = null,
) {
    suspend fun send(
        targetDeviceId: String,
        business: BusinessEnvelope,
        sendLan: suspend () -> Result<String>,
        sendCloud: () -> Result<String>,
    ): Result<String> {
        val started = System.nanoTime()
        val activeMonitor = trafficMonitor?.takeIf { it.isRecording() }
        val body = activeMonitor?.let { business.payload.toString() }
        val size = body?.encodeToByteArray()?.size?.toLong() ?: 0
        val override = developerModeManager.messageRoute(targetDeviceId)
        val lanResult = if (override == MessageRouteOverride.RelayOnly) {
            Result.failure(IllegalStateException("LAN route disabled by developer override"))
        } else {
            sendLan()
        }
        if (lanResult.isSuccess) {
            activeMonitor?.recordMessage("out", targetDeviceId, "lan", business.type, size, "ok", elapsed(started), null, body)
            return lanResult
        }

        val cloudResult = if (override == MessageRouteOverride.LanOnly) {
            Result.failure(IllegalStateException("Relay route disabled by developer override"))
        } else {
            sendCloud()
        }
        if (cloudResult.isSuccess) {
            activeMonitor?.recordMessage("out", targetDeviceId, "relay", business.type, size, "ok", elapsed(started), null, body)
            return cloudResult
        }

        val lanError = lanResult.exceptionOrNull()
        val cloudError = cloudResult.exceptionOrNull()
        val error = IllegalStateException(
            LocaleHelper.localized(context).getString(R.string.message_route_unavailable),
            cloudError ?: lanError,
        )
        CoLinkLog.w(
            "Connection",
            "business send failed device=${CoLinkLog.shortId(targetDeviceId)} type=${business.type} " +
                "lan=${lanError?.message ?: "failed"} cloud=${cloudError?.message ?: "failed"}",
            error,
        )
        activeMonitor?.recordMessage("out", targetDeviceId, null, business.type, size, "failed", elapsed(started), null, body)
        return Result.failure(error)
    }

    private fun elapsed(started: Long): Long = (System.nanoTime() - started) / 1_000_000
}
