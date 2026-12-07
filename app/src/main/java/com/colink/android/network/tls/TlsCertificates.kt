package com.colink.android.network.tls

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

private const val DEFAULT_CERTIFICATE_VALIDITY_MILLIS = 24L * 60L * 60L * 1_000L
private const val SHA256_HEX_LENGTH = 64

data class TlsServerIdentity(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
) {
    val fingerprintSha256: String
        get() = certificateSha256Fingerprint(certificate)
}

fun createEphemeralTlsServerIdentity(
    commonName: String,
    subjectAlternativeIpAddresses: List<String> = emptyList(),
    validityMillis: Long = DEFAULT_CERTIFICATE_VALIDITY_MILLIS,
): TlsServerIdentity {
    require(commonName.isNotBlank()) { "commonName must not be blank" }
    require(validityMillis > 0) { "validityMillis must be positive" }

    val keyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
    }.generateKeyPair()
    val now = System.currentTimeMillis()
    val subject = X500Name("CN=$commonName")
    val certificateBuilder = JcaX509v3CertificateBuilder(
        subject,
        BigInteger(160, SecureRandom()),
        Date(now - 60_000L),
        Date(now + validityMillis),
        subject,
        keyPair.public,
    ).apply {
        addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
        addExtension(
            Extension.extendedKeyUsage,
            false,
            ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth),
        )
        if (subjectAlternativeIpAddresses.isNotEmpty()) {
            addExtension(
                Extension.subjectAlternativeName,
                false,
                GeneralNames(
                    subjectAlternativeIpAddresses
                        .map { GeneralName(GeneralName.iPAddress, it) }
                        .toTypedArray(),
                ),
            )
        }
    }
    val provider = BouncyCastleProvider()
    val certificate = JcaX509CertificateConverter()
        .setProvider(provider)
        .getCertificate(
            certificateBuilder.build(
                JcaContentSignerBuilder("SHA256withECDSA")
                    .setProvider(provider)
                    .build(keyPair.private),
            ),
        )
    certificate.checkValidity()
    certificate.verify(keyPair.public)
    return TlsServerIdentity(keyPair.private, certificate)
}

fun certificateSha256Fingerprint(certificate: X509Certificate): String =
    MessageDigest.getInstance("SHA-256")
        .digest(certificate.encoded)
        .joinToString(separator = "") { "%02x".format(it) }

fun parseSha256Fingerprint(
    value: String,
    requirePrefix: Boolean = false,
): ByteArray {
    if (requirePrefix) {
        require(value.startsWith("sha256:")) { "invalid certificate fingerprint" }
    }
    val digest = value.removePrefix("sha256:")
    require(digest.length == SHA256_HEX_LENGTH) { "invalid certificate fingerprint" }
    require(digest.all { it in '0'..'9' || it in 'a'..'f' }) { "invalid certificate fingerprint" }
    return ByteArray(SHA256_HEX_LENGTH / 2) { index ->
        digest.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

class CertificatePinException(message: String) : CertificateException(message)

class Sha256PinTrustManager(
    private val expectedFingerprint: ByteArray,
) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        throw CertificateException("client certificates are not accepted")
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val certificate = chain.firstOrNull() ?: throw CertificatePinException("server certificate is missing")
        requireP256Certificate(certificate)
        val actualFingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        if (!MessageDigest.isEqual(actualFingerprint, expectedFingerprint)) {
            throw CertificatePinException("server certificate fingerprint does not match")
        }
    }
}

class Sha256PinHostnameVerifier(
    private val expectedFingerprint: ByteArray,
) : HostnameVerifier {
    override fun verify(hostname: String, session: SSLSession): Boolean =
        runCatching {
            val certificate = session.peerCertificates.firstOrNull() as? X509Certificate ?: return false
            requireP256Certificate(certificate)
            MessageDigest.isEqual(
                MessageDigest.getInstance("SHA-256").digest(certificate.encoded),
                expectedFingerprint,
            )
        }.getOrDefault(false)
}

fun createPinnedClientSslContext(
    fingerprint: String,
): Pair<SSLContext, Sha256PinTrustManager> {
    val trustManager = Sha256PinTrustManager(parseSha256Fingerprint(fingerprint))
    val context = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
    }
    return context to trustManager
}

fun createServerKeyStore(
    identity: TlsServerIdentity,
    password: CharArray,
    alias: String = "server",
): KeyStore = KeyStore.getInstance("PKCS12").apply {
    load(null, null)
    setKeyEntry(alias, identity.privateKey, password, arrayOf(identity.certificate))
}

fun createServerSslContext(identity: TlsServerIdentity): SSLContext {
    val password = "colink-tls".toCharArray()
    val keyStore = createServerKeyStore(identity, password)
    val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
        init(keyStore, password)
    }.keyManagers
    return SSLContext.getInstance("TLS").apply {
        init(keyManagers, null, SecureRandom())
    }
}

fun Throwable.hasCertificatePinFailure(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is CertificatePinException) return true
        if (current.message?.contains("fingerprint", ignoreCase = true) == true) return true
        current = current.cause
    }
    return false
}

private fun requireP256Certificate(certificate: X509Certificate) {
    val publicKey = certificate.publicKey as? ECPublicKey
        ?: throw CertificatePinException("server certificate must use ECDSA P-256")
    if (publicKey.params.curve.field.fieldSize != 256) {
        throw CertificatePinException("server certificate must use ECDSA P-256")
    }
}
