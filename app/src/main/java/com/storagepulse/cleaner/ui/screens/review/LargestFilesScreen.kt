package com.storagepulse.cleaner.ui.screens.review

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.storagepulse.cleaner.R
import com.storagepulse.cleaner.data.storage.FileClassifier
import com.storagepulse.cleaner.data.storage.StorageAccess
import com.storagepulse.cleaner.data.storage.StorageScannerRepository
import com.storagepulse.cleaner.data.storage.StorageTree
import com.storagepulse.cleaner.data.storage.model.ScanState
import com.storagepulse.cleaner.data.storage.model.StorageNode
import com.storagepulse.cleaner.data.trash.SafeTrashRepository
import com.storagepulse.cleaner.data.trash.TrashMoveResult
import com.storagepulse.cleaner.ui.components.FileRow
import com.storagepulse.cleaner.ui.components.ScreenHeader
import com.storagepulse.cleaner.ui.screens.treemap.FileOpener
import com.storagepulse.cleaner.ui.theme.DestructiveRed
import com.storagepulse.cleaner.ui.theme.Emerald
import com.storagepulse.cleaner.ui.theme.EmeraldLight
import com.storagepulse.cleaner.ui.theme.ObsidianCanvas
import com.storagepulse.cleaner.ui.theme.OnDestructive
import com.storagepulse.cleaner.ui.theme.OnEmeraldLight
import com.storagepulse.cleaner.ui.theme.SurfaceCard
import com.storagepulse.cleaner.ui.theme.SurfaceStroke
import com.storagepulse.cleaner.ui.theme.TextPrimary
import com.storagepulse.cleaner.ui.theme.TextSecondary
import com.storagepulse.cleaner.ui.util.formatBytes
import com.storagepulse.cleaner.ui.util.formatCount
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

enum class FileType(val label: Int, val matches: (ext: String) -> Boolean) {
    ALL(R.string.lf_all, { true }),
    VIDEO(R.string.cat_videos, { FileClassifier.isVideo(it) }),
    PHOTO(R.string.lf_photos, { FileClassifier.isPhoto(it) }),
    AUDIO(R.string.lf_audio, { it in AUDIO_EXT }),
    DOCS(R.string.lf_docs, { it in DOCUMENTS }),
    ARCHIVES(R.string.lf_archives, { it in PACKED || FileClassifier.isApk(it) }),
    OTHER(R.string.lf_other, { e -> FileType.entries.none { it != ALL && it.name != "OTHER" && it.matches(e) } }),
}

private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr", "wma", "mid")
private val DOCUMENTS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "epub", "odt", "rtf")
private val PACKED = setOf("zip", "rar", "7z", "tar", "gz", "obb", "iso")

data class LargestFilesState(
    val scan: ScanState = ScanState.Idle,
    val files: List<StorageNode> = emptyList(),
    val matches: Int = 0,
    val needsAccess: Boolean = false,
)

@HiltViewModel
class LargestFilesViewModel @Inject constructor(
    private val scanner: StorageScannerRepository,
    private val safeTrash: SafeTrashRepository,
) : ViewModel() {
    val query = MutableStateFlow("")
    val type = MutableStateFlow(FileType.ALL)
    val message = MutableStateFlow<Result<Long>?>(null)

    /** Every file of 1 MB and more on this phone and its SD card, largest first. */
    private val all = scanner.state.map { scan ->
        val parts = (scan as? ScanState.Done)?.snapshot?.parts
        scan to parts?.let { StorageTree.filesBySize(listOf(it.internal) + it.sdCards) }
    }

    val state: StateFlow<LargestFilesState> = combine(all, query, type) { (scan, files), q, t ->
        val hits = files.orEmpty().filter { f ->
            t.matches(FileClassifier.extensionOf(f.name)) && (q.isBlank() || f.path.contains(q.trim(), ignoreCase = true))
        }
        LargestFilesState(scan, hits.take(MAX_SHOWN), hits.size, needsAccess = scan is ScanState.Done && files == null)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LargestFilesState(scanner.state.value))

    init { scanner.startScan() }

    fun rescan() = scanner.startScan(force = true)

    fun moveToTrash(file: StorageNode) {
        viewModelScope.launch {
            message.value = when (val r = safeTrash.moveToSafeTrash(listOf(File(file.path))).single()) {
                is TrashMoveResult.Moved -> Result.success(r.item.sizeBytes)
                is TrashMoveResult.Failed -> Result.failure(IllegalStateException(r.reason))
            }
        }
    }

    companion object { const val MAX_SHOWN = 500 }
}

/** "Largest files": the whole phone in one searchable list, with paths. */
@Composable
fun LargestFilesScreen(onBack: () -> Unit, viewModel: LargestFilesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val type by viewModel.type.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var toTrash by remember { mutableStateOf<StorageNode?>(null) }

    val text = message?.let { r ->
        if (r.isSuccess) pluralStringResource(R.plurals.purge_done, 1, "1", formatBytes(r.getOrDefault(0L))) else stringResource(R.string.purge_failed)
    }
    LaunchedEffect(message) {
        if (text != null) {
            snackbar.showSnackbar(text)
            viewModel.message.value = null
        }
    }
    LifecycleResumeEffect(state.needsAccess) {
        if (state.needsAccess && StorageAccess.hasAllFilesAccess(context)) viewModel.rescan()
        onPauseOrDispose { }
    }

    Column(Modifier.fillMaxSize().background(ObsidianCanvas).windowInsetsPadding(WindowInsets.safeDrawing)) {
        ScreenHeader(stringResource(R.string.lf_title), stringResource(R.string.lf_subtitle), onBack)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (state.needsAccess) item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.lf_needs_access), color = TextPrimary)
                        Button(
                            onClick = { StorageAccess.allFilesAccessIntents(context).any { runCatching { context.startActivity(it) }.isSuccess } },
                            colors = ButtonDefaults.buttonColors(EmeraldLight, OnEmeraldLight),
                        ) { Text(stringResource(R.string.tm_needs_full_cta)) }
                    }
                } else {
                    item { Search(query) { viewModel.query.value = it } }
                    item { Types(type) { viewModel.type.value = it } }
                }
                when (val scan = state.scan) {
                    is ScanState.Done -> if (!state.needsAccess) item {
                        Text(
                            if (state.matches > state.files.size) stringResource(R.string.preview_truncated, state.files.size)
                            else pluralStringResource(R.plurals.lf_count, state.matches, formatCount(state.matches)),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                    is ScanState.Failed -> item { TextButton(onClick = viewModel::rescan) { Text(stringResource(R.string.tm_failed), color = TextPrimary) } }
                    else -> item {
                        Text(stringResource(R.string.tm_scanning, formatCount((scan as? ScanState.Scanning)?.filesSeen ?: 0)), color = TextPrimary)
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Emerald, trackColor = SurfaceStroke)
                    }
                }
                items(state.files, key = { it.path }) { f ->
                    FileRow(
                        path = f.path,
                        sizeBytes = f.sizeBytes,
                        onOpen = { FileOpener.open(context, File(f.path)) },
                        trailing = {
                            IconButton(onClick = { toTrash = f }) {
                                Icon(Icons.Outlined.Delete, stringResource(R.string.preview_trash, f.name), tint = TextSecondary)
                            }
                        },
                    )
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(12.dp))
        }
    }

    toTrash?.let { f ->
        AlertDialog(
            onDismissRequest = { toTrash = null },
            containerColor = SurfaceCard,
            title = { Text(stringResource(R.string.purge_title, formatBytes(f.sizeBytes)), color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(f.name, color = TextPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.purge_file_note), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(
                    onClick = { toTrash = null; viewModel.moveToTrash(f) },
                    colors = ButtonDefaults.buttonColors(DestructiveRed, OnDestructive),
                ) { Text(stringResource(R.string.purge_confirm)) }
            },
            dismissButton = { TextButton(onClick = { toTrash = null }) { Text(stringResource(R.string.purge_cancel), color = TextPrimary) } },
        )
    }
}

@Composable
private fun Search(query: String, onQuery: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(stringResource(R.string.lf_search), color = TextSecondary, maxLines = 1) },
        leadingIcon = { Icon(Icons.Outlined.Search, null, tint = TextSecondary) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) {
                Icon(Icons.Outlined.Close, stringResource(R.string.lf_clear), tint = TextSecondary)
            }
        },
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary, cursorColor = EmeraldLight,
            focusedContainerColor = SurfaceCard, unfocusedContainerColor = SurfaceCard,
            focusedBorderColor = EmeraldLight, unfocusedBorderColor = SurfaceStroke,
        ),
    )
}

@Composable
private fun Types(active: FileType, onType: (FileType) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
        items(FileType.entries) { t ->
            val on = t == active
            Text(
                stringResource(t.label),
                style = MaterialTheme.typography.labelLarge,
                color = if (on) OnEmeraldLight else TextPrimary,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (on) EmeraldLight else SurfaceCard)
                    .border(1.dp, if (on) EmeraldLight else SurfaceStroke, RoundedCornerShape(50))
                    .clickable { onType(t) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}
