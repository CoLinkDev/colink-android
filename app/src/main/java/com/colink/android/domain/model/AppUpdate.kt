package com.colink.android.domain.model

data class AppUpdate(
    val version: String,
    val releaseNotes: String,
    val publishedAt: String,
    val assets: List<AppUpdateAsset>,
    /** Versions from the latest release down to the one after the installed version, newest first. */
    val releases: List<AppReleaseNotes>,
)

data class AppReleaseNotes(
    val version: String,
    val releaseNotes: String,
    val publishedAt: String,
)

data class AppUpdateAsset(
    val name: String,
    val size: Long,
    val downloadUrl: String,
    val sha256: String? = null,
)

sealed interface UpdateDownloadState {
    object Idle : UpdateDownloadState

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long?,
    ) : UpdateDownloadState

    object Installing : UpdateDownloadState
    object Failed : UpdateDownloadState
}
