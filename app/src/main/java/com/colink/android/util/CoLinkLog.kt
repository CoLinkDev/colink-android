package com.colink.android.util

import android.util.Log
import java.util.logging.Level
import java.util.logging.Logger

interface CoLinkLogBackend {
    fun log(level: String, tag: String, message: String, throwable: Throwable?)
}

object AndroidCoLinkLogBackend : CoLinkLogBackend {
    override fun log(level: String, tag: String, message: String, throwable: Throwable?) {
        when (level) {
            "DEBUG" -> Log.d(tag, message, throwable)
            "INFO" -> Log.i(tag, message, throwable)
            "WARN" -> Log.w(tag, message, throwable)
            else -> Log.e(tag, message, throwable)
        }
    }
}

private object JvmCoLinkLogBackend : CoLinkLogBackend {
    private val logger = Logger.getLogger("CoLink")

    override fun log(level: String, tag: String, message: String, throwable: Throwable?) {
        val javaLevel = when (level) {
            "DEBUG" -> Level.FINE
            "INFO" -> Level.INFO
            "WARN" -> Level.WARNING
            else -> Level.SEVERE
        }
        logger.log(javaLevel, "[$tag] $message", throwable)
    }
}

object CoLinkLog {
    private const val TAG = "CoLink"
    @Volatile private var backend: CoLinkLogBackend = JvmCoLinkLogBackend
    @Volatile private var sink: ((String, String, String) -> Unit)? = null

    fun installBackend(newBackend: CoLinkLogBackend) {
        backend = newBackend
    }

    fun installSink(newSink: (String, String, String) -> Unit) {
        sink = newSink
    }

    fun d(component: String, message: String) {
        backend.log("DEBUG", TAG, format(component, message), null)
        sink?.invoke("DEBUG", component, message)
    }

    fun i(component: String, message: String) {
        backend.log("INFO", TAG, format(component, message), null)
        sink?.invoke("INFO", component, message)
    }

    fun w(component: String, message: String, throwable: Throwable? = null) {
        backend.log("WARN", TAG, format(component, message), throwable)
        sink?.invoke("WARN", component, formatThrowable(message, throwable))
    }

    fun e(component: String, message: String, throwable: Throwable? = null) {
        backend.log("ERROR", TAG, format(component, message), throwable)
        sink?.invoke("ERROR", component, formatThrowable(message, throwable))
    }

    fun shortId(value: String?): String =
        when {
            value == null -> "null"
            value.length <= 8 -> value
            else -> value.take(8)
        }

    private fun format(component: String, message: String): String =
        "[$component] $message"

    private fun formatThrowable(message: String, throwable: Throwable?): String =
        if (throwable == null) message else "$message (${throwable.javaClass.simpleName})"
}
