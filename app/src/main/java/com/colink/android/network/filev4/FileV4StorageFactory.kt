package com.colink.android.network.filev4

import com.colink.android.network.filesystem.LocalFilesystem
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Resolves the Downloads destination and optional exact fs.v1 target for an accepted offer. */
@Singleton
class FileV4StorageFactory @Inject constructor(
    private val localFilesystem: LocalFilesystem,
) {
    fun create(policy: FileV4IncomingOfferPolicy): FileV4DownloadsStorage =
        policy.uploadDestination?.let { destination ->
            FileV4DownloadsStorage(localFilesystem.revalidateUploadDestination(destination))
        } ?: FileV4DownloadsStorage()

    fun hasSpace(policy: FileV4IncomingOfferPolicy, totalBytes: Long): Boolean =
        create(policy).hasSpace(totalBytes)

    fun revalidateForPublication(policy: FileV4IncomingOfferPolicy) {
        policy.uploadDestination?.let(localFilesystem::revalidateUploadDestination)
    }

    fun authorizedTarget(policy: FileV4IncomingOfferPolicy): File? =
        policy.uploadDestination?.target?.toFile()
}
