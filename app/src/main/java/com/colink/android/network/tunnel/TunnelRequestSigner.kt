package com.colink.android.network.tunnel

import com.colink.android.crypto.KeyManager
import com.colink.android.domain.model.DeviceIdentity
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

interface TunnelClock {
    fun wallTimeMillis(): Long
    fun monotonicTimeMillis(): Long
}

object SystemTunnelClock : TunnelClock {
    override fun wallTimeMillis(): Long = System.currentTimeMillis()
    override fun monotonicTimeMillis(): Long = android.os.SystemClock.elapsedRealtime()
}

data class TunnelRequestIdentity(
    val accountId: String,
    val deviceId: String,
    val publicKey: String,
    val privateKey: String,
) {
    companion object {
        fun from(accountId: String, identity: DeviceIdentity): TunnelRequestIdentity =
            TunnelRequestIdentity(
                accountId.lowercase(Locale.ROOT),
                identity.deviceId,
                identity.publicKey,
                identity.privateKey,
            )
    }
}

data class TunnelSignedHeaders(
    val deviceId: String,
    val timestamp: String,
    val nonce: String,
    val keyId: String,
    val signature: String,
) {
    fun asMap(): Map<String, String> = mapOf(
        "CoLink-Device-Id" to deviceId,
        "CoLink-Timestamp" to timestamp,
        "CoLink-Nonce" to nonce,
        "CoLink-Key-Id" to keyId,
        "CoLink-Signature" to signature,
    )
}

@Singleton
class TunnelRequestSigner @Inject constructor(
    private val keyManager: KeyManager,
) {
    @Volatile private var clockOffsetMillis: Long = 0
    private val nonceRandom = SecureRandom()
    private val base64Url = Base64.getUrlEncoder().withoutPadding()

    fun sign(
        method: String,
        target: String,
        identity: TunnelRequestIdentity,
        body: ByteArray,
        clock: TunnelClock = SystemTunnelClock,
        timestampMillis: Long? = null,
        nonceBytes: ByteArray? = null,
    ): TunnelSignedHeaders {
        require(method == method.uppercase() && method.isNotBlank()) { "method must be uppercase" }
        require(target.startsWith("/api/")) { "target must start with /api/" }
        requireCanonicalUuid(identity.accountId, "accountId")
        requireCanonicalUuid(identity.deviceId, "deviceId")
        val publicKey = Base64.getDecoder().decode(identity.publicKey)
        require(publicKey.size == 32) { "public key must be 32 bytes" }
        val timestamp = (timestampMillis ?: Math.addExact(clock.wallTimeMillis(), clockOffsetMillis)).toString()
        val nonceRaw = nonceBytes ?: ByteArray(16).also(nonceRandom::nextBytes)
        require(nonceRaw.size == 16) { "nonce must be 16 bytes" }
        val nonce = base64Url.encodeToString(nonceRaw)
        val keyId = "sha256:${sha256Hex(publicKey)}"
        val input = signingInput(
            method = method,
            target = target,
            accountId = identity.accountId,
            deviceId = identity.deviceId,
            timestamp = timestamp,
            nonce = nonce,
            keyId = keyId,
            body = body,
        )
        val standardSignature = keyManager.sign(identity.privateKey, input)
        val signature = base64Url.encodeToString(Base64.getDecoder().decode(standardSignature))
        return TunnelSignedHeaders(identity.deviceId, timestamp, nonce, keyId, signature)
    }

    fun updateServerTime(serverTimeMillis: Long, clock: TunnelClock = SystemTunnelClock) {
        clockOffsetMillis = Math.subtractExact(serverTimeMillis, clock.wallTimeMillis())
    }

    internal fun currentClockOffsetMillis(): Long = clockOffsetMillis

    internal fun signingInput(
        method: String,
        target: String,
        accountId: String,
        deviceId: String,
        timestamp: String,
        nonce: String,
        keyId: String,
        body: ByteArray,
    ): ByteArray = listOf(
        "colink-device-request-v1",
        method,
        target,
        accountId,
        deviceId,
        timestamp,
        nonce,
        keyId,
        sha256Hex(body),
    ).joinToString("\n").encodeToByteArray()

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
