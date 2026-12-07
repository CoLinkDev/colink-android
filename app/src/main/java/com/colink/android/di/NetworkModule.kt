package com.colink.android.di

import com.colink.android.data.remote.api.AuthApi
import com.colink.android.data.remote.api.NotesApi
import com.colink.android.data.remote.api.DeviceApi
import com.colink.android.data.remote.api.UpdateApi
import com.colink.android.data.remote.api.TunnelApi
import com.colink.android.data.remote.api.WsApi
import com.colink.android.data.remote.ApiResultCallAdapterFactory
import com.colink.android.developer.TrafficMonitorInterceptor
import com.colink.android.network.filev4.FileV4ControlScheduler
import com.colink.android.network.filev4.FileV4SessionIdFactory
import com.colink.android.network.filev4.RandomFileV4SessionIdFactory
import com.colink.android.network.filev4.SystemFileV4ControlScheduler
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun provideFileV4ControlScheduler(): FileV4ControlScheduler = SystemFileV4ControlScheduler

    @Provides
    @Singleton
    fun provideFileV4SessionIdFactory(): FileV4SessionIdFactory = RandomFileV4SessionIdFactory

    @Provides
    @Singleton
    fun provideJson(): Json =
        Json {
            ignoreUnknownKeys = true
        }

    @Provides
    @Singleton
    fun provideOkHttpClient(trafficMonitorInterceptor: TrafficMonitorInterceptor, serverFaultInterceptor: com.colink.android.developer.ServerFaultInterceptor): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }
        return OkHttpClient.Builder()
            .addInterceptor(trafficMonitorInterceptor)
            .addInterceptor(serverFaultInterceptor)
            .addInterceptor(logging)
            .build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(
        json: Json,
        okHttpClient: OkHttpClient,
    ): Retrofit =
        Retrofit.Builder()
            .baseUrl("http://127.0.0.1/")
            .client(okHttpClient)
            .addCallAdapterFactory(ApiResultCallAdapterFactory(json))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

    @Provides
    @Singleton
    fun provideAuthApi(retrofit: Retrofit): AuthApi =
        retrofit.create(AuthApi::class.java)

    @Provides
    @Singleton
    fun provideDeviceApi(retrofit: Retrofit): DeviceApi =
        retrofit.create(DeviceApi::class.java)

    @Provides
    @Singleton
    fun provideUpdateApi(retrofit: Retrofit): UpdateApi =
        retrofit.create(UpdateApi::class.java)

    @Provides
    @Singleton
    fun provideTunnelApi(retrofit: Retrofit): TunnelApi =
        retrofit.create(TunnelApi::class.java)

    @Provides
    @Singleton
    fun provideWsApi(retrofit: Retrofit): WsApi =
        retrofit.create(WsApi::class.java)

    @Provides
    @Singleton
    fun provideNotesApi(retrofit: Retrofit): NotesApi =
        retrofit.create(NotesApi::class.java)
}
