package com.colink.android.developer

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.colink.android.data.local.db.entity.TrafficEventEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Stored once on each row, so filtering, badges and exports agree (including aborted). */
fun trafficStatusIsError(status: String): Boolean = status != "ok" &&
    !(status.length == 3 && status.all(Char::isDigit) && status.toIntOrNull() in 200..299)

/** Ambiguous legacy message/WS rows use their recorded route; unknown routes remain other. */
fun trafficCategory(category: String, route: String?): String = when (category) {
    "message", "ws" -> when (route) {
        "lan" -> "lan"
        "cloud", "relay" -> "cloud"
        "server" -> if (category == "ws") "cloud" else "other"
        "tunnel" -> "tunnel"
        else -> "other"
    }
    "rest" -> "server"
    else -> category
}

data class TrafficFilter(
    val category: String? = null,
    val feature: String? = null,
    val direction: String? = null,
    val device: String? = null,
    val errorsOnly: Boolean = false,
    val search: String = "",
) {
    fun query(afterId: Long? = null, beforeId: Long? = null, limit: Int = 200): SupportSQLiteQuery {
        val clauses = mutableListOf<String>()
        val args = mutableListOf<Any>()
        fun match(column: String, value: String?) {
            if (value != null) { clauses += "$column = ?"; args += value }
        }
        match("category", category)
        match("direction", direction)
        match("peerDeviceId", device)
        feature?.let {
            clauses += when {
                it == "file" -> "(kind LIKE ? OR category = 'data')"
                it.startsWith("/") -> "instr(kind, ?) > 0"
                else -> "kind LIKE ?"
            }
            args += if (it.startsWith("/")) it else "$it.%"
        }
        if (errorsOnly) clauses += "isError = 1"
        if (search.isNotBlank()) {
            clauses += "(instr(lower(kind), lower(?)) > 0 OR instr(lower(detail), lower(?)) > 0)"
            args += search
            args += search
        }
        afterId?.let { clauses += "id > ?"; args += it }
        beforeId?.let { clauses += "id < ?"; args += it }
        val where = if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")
        val order = if (afterId == null) "DESC" else "ASC"
        args += limit.coerceIn(1, 1_000)
        return SimpleSQLiteQuery("SELECT * FROM traffic_events$where ORDER BY id $order LIMIT ?", args.toTypedArray())
    }
}

fun TrafficEventEntity.asJson() = buildJsonObject {
    put("id", id)
    put("createdAt", createdAt)
    put("direction", direction)
    put("category", category)
    peerDeviceId?.let { put("peerDeviceId", it) }
    peerName?.let { put("peerName", it) }
    route?.let { put("route", it) }
    put("kind", kind)
    put("sizeBytes", sizeBytes)
    put("status", status)
    put("isError", isError)
    put("durationMs", durationMs)
    attempt?.let { put("attempt", it) }
    correlationId?.let { put("correlationId", it) }
    sessionId?.let { put("sessionId", it) }
    put("detail", runCatching { Json.parseToJsonElement(detail) }.getOrElse { kotlinx.serialization.json.JsonPrimitive(detail) })
    body?.let { put("body", it) }
}
