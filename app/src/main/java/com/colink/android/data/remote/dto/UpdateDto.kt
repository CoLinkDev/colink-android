package com.colink.android.data.remote.dto

import com.colink.android.domain.model.AppReleaseNotes
import com.colink.android.domain.model.AppUpdate
import com.colink.android.domain.model.AppUpdateAsset
import kotlinx.serialization.Serializable

@Serializable
data class UpdateCheckResponseDto(
    val hasUpdate: Boolean,
    val latest: UpdateReleaseDto? = null,
    /** Missing on servers that predate the field. */
    val releases: List<UpdateReleaseNotesDto>? = null,
)

@Serializable
data class UpdateReleaseNotesDto(
    val version: String,
    val releaseNotes: String = "",
    val publishedAt: String,
)

@Serializable
data class UpdateReleaseDto(
    val version: String,
    val releaseNotes: String = "",
    val publishedAt: String,
    val assets: List<UpdateAssetDto> = emptyList(),
)

@Serializable
data class UpdateAssetDto(
    val name: String,
    val size: Long,
    val downloadUrl: String,
    val sha256: String? = null,
)

fun UpdateReleaseDto.toDomain(
    baseUrl: String,
    releases: List<UpdateReleaseNotesDto>? = null,
): AppUpdate =
    AppUpdate(
        version = version,
        releaseNotes = releaseNotes,
        publishedAt = publishedAt,
        releases = releases
            ?.takeIf { it.isNotEmpty() }
            ?.map { AppReleaseNotes(it.version, it.releaseNotes, it.publishedAt) }
            ?: listOf(AppReleaseNotes(version, releaseNotes, publishedAt)),
        assets = assets.map { asset ->
            AppUpdateAsset(
                name = asset.name,
                size = asset.size,
                downloadUrl = resolveDownloadUrl(baseUrl, asset.downloadUrl),
                sha256 = asset.sha256,
            )
        },
    )

private fun resolveDownloadUrl(baseUrl: String, value: String): String =
    if (value.startsWith("http://") || value.startsWith("https://")) {
        value
    } else {
        com.colink.android.data.remote.api.apiEndpoint(baseUrl, value)
    }
