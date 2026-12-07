package com.colink.android.ui.transfers

import android.content.res.Resources
import com.colink.android.R
import com.colink.android.domain.model.FileTransfer

internal enum class TransferContentKind { File, Folder, MultipleItems }

internal data class TransferContentPresentation(
    val kind: TransferContentKind,
    val name: String? = null,
    val fileCount: Int? = null,
    val dirCount: Int? = null,
)

internal fun FileTransfer.displayTitle(resources: Resources): String {
    val content = contentPresentation()
    val title = listOfNotNull(
        content.name?.ifBlank { resources.getString(R.string.unnamed_file) },
        content.fileCount?.let { resources.getQuantityString(R.plurals.transfer_file_count, it, it) },
        content.dirCount?.let { resources.getQuantityString(R.plurals.transfer_folder_count, it, it) },
    ).joinToString(" · ")
    if (content.kind != TransferContentKind.MultipleItems || topLevelNames.isEmpty()) return title
    val names = topLevelNames.take(2).joinToString(resources.getString(R.string.transfer_names_separator))
    val template = if (topLevelCount > 2) R.string.transfer_title_names_more else R.string.transfer_title_names
    return resources.getString(template, title, names)
}

internal fun FileTransfer.contentPresentation(): TransferContentPresentation = when {
    topLevelCount > 1 -> TransferContentPresentation(
        kind = TransferContentKind.MultipleItems,
        fileCount = fileCount.takeIf { it > 0 },
        dirCount = dirCount.takeIf { it > 0 },
    )
    dirCount > 0 -> TransferContentPresentation(
        kind = TransferContentKind.Folder,
        name = fileName,
        fileCount = fileCount,
    )
    else -> TransferContentPresentation(kind = TransferContentKind.File, name = fileName)
}
