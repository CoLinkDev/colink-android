package com.colink.android.network.filev4

import com.colink.android.network.tls.TlsServerIdentity
import com.colink.android.network.tls.createEphemeralTlsServerIdentity
import com.colink.android.network.tls.createServerKeyStore
import io.ktor.server.application.serverConfig
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.routing.routing
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

private const val INTEROP_MTIME = 1_763_800_000_000L
private const val INTEROP_BIG_BYTES = 48 * 1024 * 1024
internal const val INTEROP_CUT_BYTES = 8L * 1024L * 1024L

/** Opt-in production coordinator interop entry point. See README.md. */
class FileV4InteropTest {
    @Test
    fun exchangesStandardTree() {
        val role = System.getenv("COLINK_FILE_V4_INTEROP_ROLE").orEmpty()
        assumeTrue("set COLINK_FILE_V4_INTEROP_ROLE to sender or receiver", role in setOf("sender", "receiver"))
        val environment = InteropEnvironment.fromEnvironment(role)
        try {
            runBlocking {
                withTimeout(120_000L) {
                    if (role == "sender") runSender(environment) else runReceiver(environment)
                }
            }
        } catch (error: Throwable) {
            println("FILEV4 INTEROP FAIL role=$role error=${error.javaClass.simpleName}")
            throw error
        }
    }

    internal suspend fun runSender(env: InteropEnvironment) {
        FileV4CoordinatorInteropHarness(env).run(sender = true)
    }

    internal suspend fun runReceiver(env: InteropEnvironment) {
        FileV4CoordinatorInteropHarness(env).run(sender = false)
    }

    companion object {
        val json = Json { ignoreUnknownKeys = false; encodeDefaults = true; explicitNulls = false }
        val fixtureJson = Json { ignoreUnknownKeys = true }
    }
}

internal class InteropDataServer(registry: FileV4DataRegistry) : AutoCloseable {
    val identity: TlsServerIdentity = createEphemeralTlsServerIdentity("file-v4-interop", listOf("127.0.0.1"))
    private val password = "interop-password".toCharArray()
    private val server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
    val port: Int

    init {
        val keyStore = createServerKeyStore(identity, password)
        server = embeddedServer(
            factory = Netty,
            rootConfig = serverConfig(applicationEnvironment()) {
                watchPaths = emptyList()
                module { routing { fileV4DataRoutes(registry) } }
            },
            configure = {
                sslConnector(keyStore, "server", { password.copyOf() }, { password.copyOf() }) {
                    host = "127.0.0.1"
                    port = 0
                    enabledProtocols = listOf("TLSv1.3")
                }
            },
        ).start(wait = false)
        port = runBlocking { server.engine.resolvedConnectors().single().port }
    }

    override fun close() = server.stop(0, 1_000)
}

internal fun generateStandardTree(root: File) {
    val tree = File(root, "Tree")
    File(tree, "empty").mkdirs()
    val small = File(tree, "small").apply { mkdirs() }
    repeat(300) { index ->
        val size = (index * 977) % 20_000
        File(small, "f%04d.bin".format(index)).writeBytes(ByteArray(size) { ((index + it) % 251).toByte() })
    }
    File(tree, "deep/a/b/c/d/e").apply { mkdirs() }.resolve("leaf.txt").writeText("leaf\n")
    File(tree, "unicode").apply { mkdirs() }.resolve("日本語 ファイル.txt").writeText("unicode\n")
    File(root, "big.bin").outputStream().buffered().use { output ->
        val buffer = ByteArray(64 * 1024)
        var offset = 0
        while (offset < INTEROP_BIG_BYTES) {
            val count = minOf(buffer.size, INTEROP_BIG_BYTES - offset)
            for (index in 0 until count) buffer[index] = ((offset + index) % 241).toByte()
            output.write(buffer, 0, count)
            offset += count
        }
    }
    root.walkTopDown().filter(File::isFile).forEach { it.setLastModified(INTEROP_MTIME) }
}

internal fun verifyStandardTree(destination: File) {
    assertTrue(File(destination, "Tree/empty").isDirectory)
    repeat(300) { index ->
        val file = File(destination, "Tree/small/f%04d.bin".format(index))
        val expectedSize = (index * 977) % 20_000
        assertEquals(expectedSize.toLong(), file.length())
        file.inputStream().use { input ->
            var offset = 0
            while (true) {
                val value = input.read()
                if (value < 0) break
                check(value == (index + offset) % 251) { "small file content mismatch at $index:$offset" }
                offset++
            }
        }
        assertTrue(kotlin.math.abs(file.lastModified() - INTEROP_MTIME) <= 2_000)
    }
    assertEquals("leaf\n", File(destination, "Tree/deep/a/b/c/d/e/leaf.txt").readText())
    assertEquals("unicode\n", File(destination, "Tree/unicode/日本語 ファイル.txt").readText())
    val big = File(destination, "big.bin")
    assertEquals(INTEROP_BIG_BYTES.toLong(), big.length())
    big.inputStream().use { input ->
        var offset = 0
        while (true) {
            val value = input.read()
            if (value < 0) break
            check(value == offset % 241) { "big.bin content mismatch at $offset" }
            offset++
        }
    }
    assertTrue(destination.listFiles()?.none { it.name.startsWith(".colink-partial-") } == true)
}

internal fun writeEndpoint(bus: File, port: Int) {
    val target = File(bus, "lan-endpoint.json")
    val temporary = File(bus, ".lan-endpoint.tmp-${UUID.randomUUID()}")
    temporary.parentFile?.mkdirs()
    temporary.writeText(FileV4InteropTest.json.encodeToString(InteropEndpoint("127.0.0.1", port)))
    Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

internal suspend fun waitForEndpoint(bus: File): InteropEndpoint {
    val file = File(bus, "lan-endpoint.json")
    repeat(2_400) {
        if (file.isFile) return FileV4InteropTest.json.decodeFromString(file.readText())
        delay(25)
    }
    error("LAN endpoint was not published")
}

@Serializable internal data class InteropEndpoint(val host: String, val port: Int)

internal data class InteropEnvironment(
    val role: String,
    val device: String,
    val peer: String,
    val bus: File,
    val work: File,
    val scenario: String,
    val faults: String,
    val fixturePath: String?,
) {
    fun fixtures(): List<FileV4InteropFixture> = fixturePath
        ?.split(File.pathSeparatorChar)
        ?.filter(String::isNotBlank)
        ?.map { path ->
            FileV4InteropTest.fixtureJson.decodeFromString<FileV4InteropFixture>(File(path).readText())
        }
        .orEmpty()

    companion object {
        fun fromEnvironment(role: String): InteropEnvironment {
            fun required(name: String) = requireNotNull(System.getenv(name)?.takeIf(String::isNotBlank)) {
                "$name is required"
            }
            val scenario = required("COLINK_FILE_V4_INTEROP_SCENARIO")
            val faults = required("COLINK_FILE_V4_INTEROP_FAULTS")
            require(scenario in setOf("lan", "tunnel", "lan-fail"))
            require(faults in setOf("none", "lossy", "cut-once"))
            val fixture = System.getenv("COLINK_FILE_V4_INTEROP_TUNNEL_FIXTURE")?.takeIf(String::isNotBlank)
            if (scenario != "lan" || faults == "cut-once") {
                require(fixture != null) { "tunnel fixture is required" }
            }
            return InteropEnvironment(
                role,
                required("COLINK_FILE_V4_INTEROP_DEVICE"),
                required("COLINK_FILE_V4_INTEROP_PEER"),
                File(required("COLINK_FILE_V4_INTEROP_BUS")),
                File(required("COLINK_FILE_V4_INTEROP_WORK")),
                scenario,
                faults,
                fixture,
            )
        }
    }
}

@Serializable internal data class FileV4InteropFixture(
    val nodeUrl: String,
    val tunnelId: String,
    val sessionId: String,
    val devices: Map<String, FileV4InteropDevice>,
)

@Serializable internal data class FileV4InteropDevice(val role: String, val ticket: String)
