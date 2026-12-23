package com.colink.android.ui.components

import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.colink.android.BuildConfig
import com.colink.android.R
import com.colink.android.domain.model.AppReleaseNotes
import com.colink.android.domain.model.AppUpdate
import com.colink.android.domain.model.UpdateDownloadState
import com.colink.android.util.isBreakingVersionUpdate
import com.colink.android.util.localizeReleaseNotes
import io.noties.markwon.Markwon
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
fun AppUpdateDialog(
    update: AppUpdate?,
    downloadState: UpdateDownloadState,
    onDismiss: () -> Unit,
    onUpdate: () -> Unit,
    onInstallerReturned: () -> Unit,
) {
    val current = update ?: return
    val asset = current.assets.singleOrNull()
    val required = asset != null && !BuildConfig.DEV_BUILD && isBreakingVersionUpdate(BuildConfig.VERSION_NAME, current.version)
    val downloading = downloadState as? UpdateDownloadState.Downloading
    val downloadingInProgress = downloading != null
    val installing = downloadState is UpdateDownloadState.Installing
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnInstallerReturned = rememberUpdatedState(onInstallerReturned)
    val emptyNotes = stringResource(R.string.update_available_body, current.version)
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    // Each version starts expanded or collapsed per its position; only the latest is expanded at first.
    val expandedVersions = remember(current.version) {
        mutableStateListOf<String>().apply { current.releases.firstOrNull()?.let { add(it.version) } }
    }

    DisposableEffect(lifecycleOwner, installing) {
        var appWasPaused = !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> appWasPaused = true
                Lifecycle.Event.ON_RESUME -> {
                    if (appWasPaused) {
                        appWasPaused = false
                        currentOnInstallerReturned.value()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = {
            if (!required && !downloadingInProgress) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !downloadingInProgress,
            dismissOnClickOutside = !downloadingInProgress,
        ),
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .height(560.dp),
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.update_available_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.update_versions_summary,
                        current.releases.size,
                        "v${BuildConfig.VERSION_NAME}",
                        "v${current.version}",
                        current.releases.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    itemsIndexed(current.releases, key = { _, release -> release.version }) { index, release ->
                        val expanded = release.version in expandedVersions
                        ContentGroupItem(
                            isFirst = index == 0,
                            isLast = index == current.releases.lastIndex,
                        ) {
                            ReleaseNotesItem(
                                release = release,
                                latest = index == 0,
                                expanded = expanded,
                                notes = localizeReleaseNotes(release.releaseNotes, locale).ifBlank { emptyNotes },
                                locale = locale,
                                onToggle = {
                                    if (expanded) {
                                        expandedVersions.remove(release.version)
                                    } else {
                                        expandedVersions.add(release.version)
                                    }
                                },
                            )
                        }
                    }
                }
                when (downloadState) {
                    is UpdateDownloadState.Downloading -> {
                        val progress = downloadState.totalBytes
                            ?.takeIf { it > 0 }
                            ?.let { total -> (downloadState.downloadedBytes.toFloat() / total).coerceIn(0f, 1f) }
                        Text(
                            text = progress?.let {
                                stringResource(R.string.update_downloading_progress, (it * 100).toInt())
                            } ?: stringResource(R.string.update_downloading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (progress == null) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    UpdateDownloadState.Installing -> Text(
                        text = stringResource(R.string.update_installing),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    UpdateDownloadState.Failed -> Text(
                        text = stringResource(R.string.update_download_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    UpdateDownloadState.Idle -> Unit
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!required && !downloadingInProgress) {
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.update_later_btn))
                        }
                    }
                    if (asset != null && !downloadingInProgress && !installing) {
                        Button(
                            onClick = onUpdate,
                        ) {
                            Text(stringResource(R.string.update_download_btn))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseNotesItem(
    release: AppReleaseNotes,
    latest: Boolean,
    expanded: Boolean,
    notes: String,
    locale: Locale,
    onToggle: () -> Unit,
) {
    val chevronRotation by animateFloatAsState(if (expanded) 180f else 0f, label = "releaseChevron")
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "v${release.version}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (latest) {
                        BadgeChip(
                            text = stringResource(R.string.update_latest_badge),
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
                formatReleaseDate(release.publishedAt, locale)?.let { date ->
                    Text(
                        text = date,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                imageVector = Icons.Default.ExpandMore,
                contentDescription = null,
                modifier = Modifier.rotate(chevronRotation),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                MarkdownReleaseNotes(notes)
            }
        }
    }
}

private fun formatReleaseDate(publishedAt: String, locale: Locale): String? =
    runCatching {
        OffsetDateTime.parse(publishedAt)
            .atZoneSameInstant(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    }.getOrNull()

@Composable
private fun MarkdownReleaseNotes(markdown: String) {
    val context = LocalContext.current
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val markwon = remember(context) { Markwon.create(context) }

    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = {
            TextView(it).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setLineSpacing(0f, 1.2f)
                movementMethod = LinkMovementMethod.getInstance()
            }
        },
        update = { textView ->
            textView.setTextColor(textColor)
            markwon.setMarkdown(textView, markdown)
        },
    )
}
