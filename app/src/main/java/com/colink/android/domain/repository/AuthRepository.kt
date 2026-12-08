package com.colink.android.domain.repository

import com.colink.android.domain.model.Session
import kotlinx.coroutines.flow.Flow

interface AuthRepository {
    val session: Flow<Session?>

    suspend fun bootstrap(): Result<Unit>

    suspend fun refreshProfile(): Result<Unit>

    suspend fun login(serverUrl: String, identifier: String, password: String): Result<Unit>

    suspend fun register(email: String, username: String, password: String): Result<Unit>

    suspend fun register(serverUrl: String, email: String, username: String, password: String): Result<Unit>

    suspend fun switchServer(serverUrl: String): Result<Unit>

    suspend fun logout(): Result<Unit>

    suspend fun currentSession(): Result<Session>
}
