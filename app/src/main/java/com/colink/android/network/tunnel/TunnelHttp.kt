package com.colink.android.network.tunnel

import com.colink.android.network.tls.Sha256PinHostnameVerifier
import com.colink.android.network.tls.createPinnedClientSslContext
import com.colink.android.network.tls.hasCertificatePinFailure
import com.colink.android.network.tls.parseSha256Fingerprint
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.TlsVersion

const val TUNNEL_HTTP_ORIGIN = "https://tunnel.invalid"

class TunnelCertificatePinException(cause: Throwable) :
    IOException("tunnel TLS certificate fingerprint did not match", cause)

/**
 * Creates a dedicated HTTP/1.1 client for one already-paired tunnel.
 *
 * The returned client owns [socket]. Its one connection is retained in a private pool so sequential
 * requests reuse the same TLS session and tunnel. Call [OkHttpClient.connectionPool].`evictAll()`
 * when the business exchange is complete; that closes the tunnel with WebSocket code 1000.
 */
fun createTunnelHttpClient(
    socket: TunnelSocket,
    certificateFingerprintSha256: String,
    trafficMonitor: com.colink.android.developer.TrafficMonitor? = null,
): OkHttpClient {
    val expectedFingerprint = parseSha256Fingerprint(certificateFingerprintSha256)
    val (sslContext, trustManager) = createPinnedClientSslContext(certificateFingerprintSha256)
    return OkHttpClient.Builder()
        .socketFactory(SingleUseTunnelSocketFactory(socket))
        .sslSocketFactory(sslContext.socketFactory, trustManager)
        .hostnameVerifier(Sha256PinHostnameVerifier(expectedFingerprint))
        .dns(
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getLoopbackAddress())
            },
        )
        .proxy(Proxy.NO_PROXY)
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionSpecs(
            listOf(
                ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                    .tlsVersions(TlsVersion.TLS_1_3)
                    .build(),
            ),
        )
        .connectionPool(ConnectionPool(1, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(false)
        .apply {
            if (trafficMonitor != null) {
                addInterceptor(com.colink.android.developer.TrafficMonitorInterceptor(trafficMonitor))
            }
        }
        .addInterceptor { chain ->
            try {
                chain.proceed(chain.request())
            } catch (error: IOException) {
                if (error.hasCertificatePinFailure()) {
                    throw TunnelCertificatePinException(error)
                }
                throw error
            }
        }
        .build()
}

/**
 * Approved TLS-server fallback: forward one tunnel to an existing HTTPS listener owned by this
 * device. No listener is created here and TLS bytes remain opaque to the forwarder.
 */
class TunnelHttpsForwarder {
    suspend fun forward(
        tunnel: TunnelSocket,
        localHttpsPort: Int,
        connectTimeoutMillis: Int = 10_000,
    ): TunnelNodeTermination = withContext(Dispatchers.IO) {
        require(localHttpsPort in 1..65_535) { "localHttpsPort is invalid" }
        require(connectTimeoutMillis >= 0) { "connectTimeoutMillis must not be negative" }
        val local = Socket()
        try {
            local.connect(InetSocketAddress("127.0.0.1", localHttpsPort), connectTimeoutMillis)
            coroutineScope {
                val tunnelToLocal = async(Dispatchers.IO) {
                    tunnel.getInputStream().copyTo(local.getOutputStream())
                    runCatching { local.shutdownOutput() }
                }
                val localToTunnel = async(Dispatchers.IO) {
                    local.getInputStream().copyTo(tunnel.getOutputStream())
                    // WebSocket has no wire-level half-close. End the opposite local copy first;
                    // the normal tunnel close below then happens only after both copies finish.
                    tunnel.shutdownInput()
                }
                try {
                    awaitAll(tunnelToLocal, localToTunnel)
                } catch (error: Throwable) {
                    tunnel.abort()
                    runCatching { local.close() }
                    throw error
                }
            }
            tunnel.close()
            tunnel.awaitTermination()
        } finally {
            runCatching { local.close() }
        }
    }
}

private class SingleUseTunnelSocketFactory(
    private val socket: TunnelSocket,
) : SocketFactory() {
    private val created = AtomicBoolean(false)

    override fun createSocket(): Socket = takeSocket()

    override fun createSocket(host: String?, port: Int): Socket = takeSocket()

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket = takeSocket()

    override fun createSocket(host: InetAddress?, port: Int): Socket = takeSocket()

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = takeSocket()

    private fun takeSocket(): TunnelSocket {
        if (!created.compareAndSet(false, true)) {
            throw IOException("the tunnel HTTP connection is single-use")
        }
        return socket
    }
}
