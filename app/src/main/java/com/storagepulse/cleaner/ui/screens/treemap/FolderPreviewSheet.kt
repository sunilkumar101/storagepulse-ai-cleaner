package com.storagepulse.cleaner.ui.screens.treemap

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.storagepulse.cleaner.R
import com.storagepulse.cleaner.data.storage.FileClassifier
import com.storagepulse.cleaner.data.storage.StorageAccess
import com.storagepulse.cleaner.data.storage.model.StorageNode
import com.storagepulse.cleaner.ui.theme.Emerald
import com.storagepulse.cleaner.ui.theme.EmeraldLight
import com.storagepulse.cleaner.ui.theme.IndigoLight
import com.storagepulse.cleaner.ui.theme.SurfaceCard
import com.storagepulse.cleaner.ui.theme.SurfaceRaised
import com.storagepulse.cleaner.ui.theme.SurfaceStroke
import com.storagepulse.cleaner.ui.theme.Telemetry
import com.storagepulse.cleaner.ui.theme.TextPrimary
import com.storagepulse.cleaner.ui.theme.TextSecondary
import com.storagepulse.cleaner.ui.util.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import com.storagepulse.cleaner.data.trash.SafeTrashRepository

private data class PreviewEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
)

private const val MAX_ENTRIES = 1_000

/** "View": what is inside a folder (largest first), with thumbnails for photos and videos. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderPreviewSheet(
    path: String,
    node: StorageNode?,
    sizeOf: (String) -> Long?,
    onOpenFolder: (String) -> Unit,
    onTrashFile: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val realPath = node?.kind?.hasRealPath ?: true
    // Keyed on the node: its size changes when a file moves to Safe Trash, so the list reloads.
    val entries by produceState<List<PreviewEntry>?>(null, path, node) {
        if (!realPath) {
            value = node?.children.orEmpty().map {
                PreviewEntry(it.name, it.path, it.isDirectory, it.sizeBytes, 0L)
            }
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            val target = File(path)
            val files = if (target.isDirectory) target.listFiles()?.toList().orEmpty() else listOf(target)
            files.filter { it.name != SafeTrashRepository.TRASH_DIR_NAME }.map { f ->
                PreviewEntry(
                    name = f.name,
                    path = f.path,
                    isDirectory = f.isDirectory,
                    sizeBytes = if (f.isDirectory) sizeOf(f.path) ?: 0L else f.length(),
                    lastModified = f.lastModified(),
                )
            }.sortedByDescending { it.sizeBytes }.take(MAX_ENTRIES)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceCard,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Text(
                stringResource(if (realPath) R.string.preview_title else R.string.preview_title_apps, node?.name ?: File(path).name),
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (realPath) Text(path, style = Telemetry.sm, color = TextSecondary, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            Spacer(Modifier.size(12.dp))

            val list = entries
            when {
                list == null -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = Emerald, trackColor = SurfaceStroke)
                list.isEmpty() -> Text(stringResource(R.string.preview_empty), color = TextSecondary, modifier = Modifier.padding(vertical = 24.dp))
                else -> LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 520.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(list, key = { it.path }) { e ->
                        PreviewRow(
                            entry = e,
                            onClick = when {
                                e.isDirectory -> ({ onOpenFolder(e.path) })
                                realPath -> ({ FileOpener.open(context, File(e.path)) })
                                else -> null
                            },
                            onTrash = if (realPath && !e.isDirectory) ({ onTrashFile(e.path) }) else null,
                        )
                    }
                    if (list.size >= MAX_ENTRIES) item {
                        Text(
                            stringResource(R.string.preview_truncated, MAX_ENTRIES),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.size(16.dp))
        }
    }
}

@Composable
private fun PreviewRow(entry: PreviewEntry, onClick: (() -> Unit)?, onTrash: (() -> Unit)?) {
    val ext = FileClassifier.extensionOf(entry.name)
    val visual = !entry.isDirectory && (FileClassifier.isPhoto(ext) || FileClassifier.isVideo(ext))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(SurfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            if (visual) {
                AsyncImage(
                    model = File(entry.path),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.Description,
                    contentDescription = if (entry.isDirectory) stringResource(R.string.preview_folder) else null,
                    tint = if (entry.isDirectory) EmeraldLight else IndigoLight,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            val closed = entry.isDirectory && StorageAccess.isClosedByAndroid(entry.path)
            if (closed || entry.lastModified > 0) Text(
                if (closed) stringResource(R.string.preview_closed) else ageText(entry.lastModified),
                style = Telemetry.sm,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(formatBytes(entry.sizeBytes), style = Telemetry.sm, color = TextPrimary, maxLines = 1)
        if (onTrash != null) {
            IconButton(onClick = onTrash) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = stringResource(R.string.preview_trash, entry.name),
                    tint = TextSecondary,
                )
            }
        } else if (onClick != null) {
            Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = stringResource(R.string.preview_open_folder, entry.name),
                tint = TextSecondary,
            )
        }
    }
}
