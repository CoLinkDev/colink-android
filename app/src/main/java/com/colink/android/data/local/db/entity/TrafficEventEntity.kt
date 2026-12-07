package com.colink.android.data.local.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "traffic_events",
    indices = [Index(value = ["createdAt"])],
)
data class TrafficEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val direction: String,
    val category: String,
    val peerDeviceId: String? = null,
    val peerName: String? = null,
    val route: String? = null,
    val kind: String,
    val sizeBytes: Long,
    val status: String,
    val durationMs: Long,
    val attempt: Int? = null,
    val correlationId: String? = null,
    val sessionId: String? = null,
    val detail: String,
    val body: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0")
    val isError: Boolean = com.colink.android.developer.trafficStatusIsError(status),
)
