package com.colink.android.network.filev4

import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test

class FileV4InteropLoopbackTest {
    @Test
    fun exchangesStandardTreeOverProductionLanDataPlane() {
        assumeTrue(
            "set COLINK_FILE_V4_INTEROP_SELF_TEST=true to run the local two-peer interop",
            System.getenv("COLINK_FILE_V4_INTEROP_SELF_TEST") == "true",
        )
        val fault = System.getenv("COLINK_FILE_V4_INTEROP_SELF_FAULTS").orEmpty().ifBlank { "none" }
        require(fault in setOf("none", "lossy", "cut-once"))
        val root = Files.createTempDirectory("file-v4-interop-self").toFile()
        val bus = root.resolve("bus").apply { mkdirs() }
        val senderId = UUID.randomUUID().toString()
        val receiverId = UUID.randomUUID().toString()
        val test = FileV4InteropTest()
        try {
            runBlocking {
                withTimeout(120_000L) {
                    val sender = async {
                        test.runSender(
                            InteropEnvironment(
                                "sender", senderId, receiverId, bus, root.resolve("sender"),
                                "lan", fault, null,
                            ),
                        )
                    }
                    val receiver = async {
                        test.runReceiver(
                            InteropEnvironment(
                                "receiver", receiverId, senderId, bus, root.resolve("receiver"),
                                "lan", fault, null,
                            ),
                        )
                    }
                    sender.await()
                    receiver.await()
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
