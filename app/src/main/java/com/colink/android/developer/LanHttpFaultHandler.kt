package com.colink.android.developer

import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.LastHttpContent
import io.netty.util.ReferenceCountUtil
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit

/** HTTP transport hook, before Ktor handlers and after HTTP decoding. Never blocks a Netty event loop. */
class LanHttpFaultHandler(private val faults: DeveloperFaultManager) : ChannelDuplexHandler() {
    private var session: TransportFaultSession? = null
    private var nextWriteNanos = 0L

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg is HttpRequest) {
            session?.close()
            session = null
            val state = faults.state.value
            // Loopback HTTPS is the tunnel forwarder; tunnel bytes are controlled at TunnelSocket.
            val loopback = (ctx.channel().remoteAddress() as? InetSocketAddress)?.address?.isLoopbackAddress == true
            if (!loopback && msg.headers().get("Upgrade") == null && (state.lanDataCut.armed || state.lanBandwidthKbps > 0)) {
                session = TransportFaultSession(faults, DataRouteTarget.Lan) { ctx.close() }
            }
        }
        ctx.fireChannelRead(msg)
    }

    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
        val active = session
        if (active == null) { ctx.write(msg, promise); return }
        val count = (msg as? HttpContent)?.content()?.readableBytes() ?: 0
        try {
            active.account(count)
            val now = System.nanoTime()
            val reserved = active.reserve(count)
            nextWriteNanos = maxOf(nextWriteNanos, now + reserved * 1_000_000)
            val wait = (nextWriteNanos - now).coerceAtLeast(0)
            if (msg is LastHttpContent) {
                promise.addListener { active.close() }
                session = null
            }
            if (wait == 0L) ctx.write(msg, promise)
            else ctx.executor().schedule({
                if (ctx.channel().isActive) ctx.writeAndFlush(msg, promise)
                else { ReferenceCountUtil.release(msg); promise.tryFailure(java.io.IOException("LAN disconnected")) }
            }, wait, TimeUnit.NANOSECONDS)
        } catch (error: java.io.IOException) {
            ReferenceCountUtil.release(msg)
            promise.tryFailure(error)
            ctx.close()
        }
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        session?.close()
        session = null
        ctx.fireChannelInactive()
    }
}
