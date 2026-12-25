package com.storagepulse.cleaner.ui.screens.review

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.storagepulse.cleaner.R
import com.storagepulse.cleaner.data.clean.CleanResult
import com.storagepulse.cleaner.data.clean.ClutterCleaner
import com.storagepulse.cleaner.data.storage.StorageAccess
import com.storagepulse.cleaner.data.storage.StorageScannerRepository
import com.storagepulse.cleaner.data.storage.model.ClutterFile
import com.storagepulse.cleaner.data.storage.model.ClutterKind
import com.storagepulse.cleaner.data.storage.model.ScanState
import com.storagepulse.cleaner.ui.components.AutoSizeText
import com.storagepulse.cleaner.ui.components.FileRow
import com.storagepulse.cleaner.ui.components.ScreenHeader
import com.storagepulse.cleaner.ui.components.obsidianCard
import com.storagepulse.cleaner.ui.screens.treemap.FileOpener
import com.storagepulse.cleaner.ui.theme.DestructiveRed
import com.storagepulse.cleaner.ui.theme.Emerald
import com.storagepulse.cleaner.ui.theme.EmeraldLight
import com.storagepulse.cleaner.ui.theme.ObsidianCanvas
import com.storagepulse.cleaner.ui.theme.OnDestructive
import com.storagepulse.cleaner.ui.theme.OnEmeraldLight
import com.storagepulse.cleaner.ui.theme.SurfaceCard
import com.storagepulse.cleaner.ui.theme.SurfaceRaised
import com.storagepulse.cleaner.ui.theme.SurfaceStroke
import com.storagepulse.cleaner.ui.theme.Telemetry
import com.storagepulse.cleaner.ui.theme.TextMuted
import com.storagepulse.cleaner.ui.theme.TextPrimary
import com.storagepulse.cleaner.ui.theme.TextSecondary
import com.storagepulse.cleaner.ui.util.formatBytes
import com.storagepulse.cleaner.ui.util.formatCount
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class ClutterReviewState(
    val scan: ScanState = ScanState.Idle,
    val groups: List<Pair<ClutterKind, List<ClutterFile>>> = emptyList(),
    val selected: List<ClutterFile> = emptyList(),
    val selectedPaths: Set<String> = emptySet(),
    val working: Pair<Int, Int>? = null,
    val result: CleanResult? = null,
)

@HiltViewModel
class ClutterReviewViewModel @Inject constructor(
    private val scanner: StorageScannerRepository,
    private val cleaner: ClutterCleaner,
) : ViewModel() {

    /** Files whose tick differs from the default of their kind. */
    private val flipped = MutableStateFlow<Set<String>>(emptySet())
    private val working = MutableStateFlow<Pair<Int, Int>?>(null)
    private val result = MutableStateFlow<CleanResult?>(null)

    val state: StateFlow<ClutterReviewState> = combine(scanner.state, flipped, working, result) { scan, f, w, r ->
        val clutter = (scan as? ScanState.Done)?.snapshot?.clutter.orEmpty()
        val selected = clutter.filter { (it.kind in PRESELECTED) != (it.path in f) }
        ClutterReviewState(
            scan = scan,
            groups = ClutterKind.entries
                .map { kind -> kind to clutter.filter { it.kind == kind }.sortedByDescending { it.sizeBytes } }
                .filter { it.second.isNotEmpty() },
            selected = selected,
            selectedPaths = selected.mapTo(HashSet()) { it.path },
            working = w,
            result = r,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ClutterReviewState(scanner.state.value))

    init { scanner.startScan() }

    fun rescan() = scanner.startScan(force = true)

    fun toggle(path: String) = flipped.update { if (path in it) it - path else it + path }

    fun setKind(kind: ClutterKind, on: Boolean) {
        val paths = state.value.groups.firstOrNull { it.first == kind }?.second.orEmpty().map { it.path }
        flipped.update { if (on == (kind in PRESELECTED)) it - paths.toSet() else it + paths }
    }

    fun clean() {
        val items = state.value.selected
        if (items.isEmpty() || working.value != null) return
        working.value = 0 to items.size
        viewModelScope.launch {
            try {
                result.value = cleaner.moveToSafeTrash(items) { done, total -> working.value = done to total }
            } finally {
                working.value = null
            }
        }
    }

    fun consumeResult() { result.value = null }

    private companion object {
        /**
         * Ticked at first: verified copies and thumbnails that apps rebuild. A sent copy may be the
         * only one left and an installer may be hard to find again, so the user ticks those.
         */
        val PRESELECTED = setOf(ClutterKind.DUPLICATE, ClutterKind.THUMBNAIL)
    }
}

/** "Review & clean": every file the scan thinks is clutter, grouped, tickable and openable. */
@Composable
fun ClutterReviewScreen(
    onBack: () -> Unit,
    onOpenSafeTrash: () -> Unit,
    viewModel: ClutterReviewViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf<ClutterKind?>(null) }

    val open = stringResource(R.string.tm_open_trash)
    val message = state.result?.let { r ->
        if (r.movedFiles == 0) stringResource(R.string.purge_failed)
        else pluralStringResource(R.plurals.purge_done, r.movedFiles, formatCount(r.movedFiles), formatBytes(r.movedBytes)) +
            (if (r.skippedFiles > 0) " " + pluralStringResource(R.plurals.purge_skipped, r.skippedFiles, r.skippedFiles) else "") +
            (if (r.failedFiles > 0) " " + stringResource(R.string.rv_failed, r.failedFiles) else "")
    }
    LaunchedEffect(state.result) {
        val r = state.result ?: return@LaunchedEffect
        val answer = snackbar.showSnackbar(message.orEmpty(), open.takeIf { r.movedFiles > 0 }, duration = SnackbarDuration.Long)
        viewModel.consumeResult()
        if (answer == SnackbarResult.ActionPerformed) onOpenSafeTrash()
    }

    Column(Modifier.fillMaxSize().background(ObsidianCanvas).windowInsetsPadding(WindowInsets.safeDrawing)) {
        ScreenHeader(stringResource(R.string.rv_title), stringResource(R.string.rv_subtitle), onBack)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (val scan = state.scan) {
                    is ScanState.Failed -> item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.tm_failed), color = TextPrimary)
                            Button(onClick = viewModel::rescan, colors = ButtonDefaults.buttonColors(EmeraldLight, OnEmeraldLight)) {
                                Text(stringResource(R.string.dash_rescan))
                            }
                        }
                    }
                    is ScanState.Done -> if (state.groups.isEmpty()) item { Text(stringResource(R.string.rv_empty), color = TextSecondary) }
                    else -> item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.tm_scanning, formatCount((scan as? ScanState.Scanning)?.filesSeen ?: 0)), color = TextPrimary)
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Emerald, trackColor = SurfaceStroke)
                        }
                    }
                }
                state.groups.forEach { (kind, files) ->
                    item(key = kind.name) {
                        KindCard(
                            kind = kind,
                            files = files,
                            selected = files.count { it.path in state.selectedPaths },
                            expanded = expanded == kind,
                            onSelect = { viewModel.setKind(kind, it) },
                            onExpand = { expanded = if (expanded == kind) null else kind },
                        )
                    }
                    if (expanded == kind) items(files, key = { it.path }) { f ->
                        FileRow(
                            path = f.path,
                            sizeBytes = f.sizeBytes,
                            onOpen = { FileOpener.open(context, File(f.path)) },
                            leading = { Checkbox(f.path in state.selectedPaths, { viewModel.toggle(f.path) }, colors = checkColors()) },
                        )
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(12.dp))
        }
        val bytes = state.selected.sumOf { it.sizeBytes }
        Column(Modifier.fillMaxWidth().background(SurfaceCard).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.working?.let { (done, total) ->
                LinearProgressIndicator({ if (total > 0) done.toFloat() / total else 0f }, Modifier.fillMaxWidth(), color = Emerald, trackColor = SurfaceStroke)
            }
            Button(
                onClick = { confirm = true },
                enabled = state.selected.isNotEmpty() && state.working == null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(DestructiveRed, OnDestructive, SurfaceRaised, TextMuted),
            ) {
                val working = state.working
                Text(
                    when {
                        working != null -> stringResource(R.string.purge_working, working.first, working.second)
                        state.selected.isEmpty() -> stringResource(R.string.ai_trash_none)
                        else -> stringResource(R.string.rv_move, formatBytes(bytes))
                    },
                    maxLines = 1,
                )
            }
            Text(stringResource(R.string.rv_note), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
    }

    if (confirm) {
        val n = state.selected.size
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = SurfaceCard,
            title = { Text(stringResource(R.string.purge_title, formatBytes(state.selected.sumOf { it.sizeBytes })), color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pluralStringResource(R.plurals.so_items, n, formatCount(n)), color = TextPrimary)
                    if (state.selected.any { it.kind == ClutterKind.WHATSAPP_SENT }) Text(stringResource(R.string.rv_sent_body), color = TextPrimary)
                    Text(stringResource(R.string.purge_note), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = false
                        if (StorageAccess.hasAllFilesAccess(context)) viewModel.clean()
                        else StorageAccess.allFilesAccessIntents(context).any { runCatching { context.startActivity(it) }.isSuccess }
                    },
                    colors = ButtonDefaults.buttonColors(DestructiveRed, OnDestructive),
                ) { Text(stringResource(R.string.purge_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.purge_cancel), color = TextPrimary) } },
        )
    }
}

@Composable
private fun checkColors() = CheckboxDefaults.colors(checkedColor = EmeraldLight, checkmarkColor = OnEmeraldLight, uncheckedColor = TextSecondary)

@Composable
private fun KindCard(
    kind: ClutterKind,
    files: List<ClutterFile>,
    selected: Int,
    expanded: Boolean,
    onSelect: (Boolean) -> Unit,
    onExpand: () -> Unit,
) {
    val (title, body) = when (kind) {
        ClutterKind.DUPLICATE -> R.string.rv_dup to R.string.rv_dup_body
        ClutterKind.WHATSAPP_SENT -> R.string.rv_sent to R.string.rv_sent_body
        ClutterKind.APK_INSTALLER -> R.string.rv_apk to R.string.rv_apk_body
        ClutterKind.THUMBNAIL -> R.string.rv_thumb to R.string.rv_thumb_body
    }
    Column(Modifier.fillMaxWidth().obsidianCard().padding(end = 14.dp, top = 6.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TriStateCheckbox(
                state = when (selected) {
                    0 -> ToggleableState.Off
                    files.size -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                },
                onClick = { onSelect(selected != files.size) },
                colors = checkColors(),
            )
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = TextPrimary, modifier = Modifier.weight(1f))
            AutoSizeText(formatBytes(files.sumOf { it.sizeBytes }), Telemetry.md, EmeraldLight)
        }
        Column(Modifier.padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            Text(
                if (expanded) stringResource(R.string.rv_hide)
                else pluralStringResource(R.plurals.rv_show, files.size, formatCount(files.size)),
                style = MaterialTheme.typography.labelLarge,
                color = EmeraldLight,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onExpand).padding(vertical = 10.dp),
            )
        }
    }
}
