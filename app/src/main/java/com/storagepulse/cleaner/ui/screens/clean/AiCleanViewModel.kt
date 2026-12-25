package com.storagepulse.cleaner.ui.screens.clean

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.storagepulse.cleaner.data.dedup.AiDeduplicatorEngine
import com.storagepulse.cleaner.data.dedup.ClusterType
import com.storagepulse.cleaner.data.dedup.DedupState
import com.storagepulse.cleaner.data.dedup.MediaCluster
import com.storagepulse.cleaner.data.storage.StorageAccess
import com.storagepulse.cleaner.data.storage.StorageScannerRepository
import com.storagepulse.cleaner.data.trash.SafeTrashRepository
import com.storagepulse.cleaner.data.trash.TrashMoveResult
import com.storagepulse.cleaner.ads.AdMobManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

enum class DedupFilter { ALL, EXACT, SIMILAR, BLURRY, SCREENSHOTS }

sealed interface CleanMessage {
    data class Moved(val files: Int, val bytes: Long, val trashIds: List<Long>) : CleanMessage
    data object KeepOne : CleanMessage
    data object NeedsFullAccess : CleanMessage
    data class Restored(val files: Int) : CleanMessage
    data object Failed : CleanMessage
    data object AdNotFinished : CleanMessage
}

data class AiCleanUiState(
    val engine: DedupState = DedupState.Idle,
    val filter: DedupFilter = DedupFilter.ALL,
    val smartKeeper: Boolean = true,
    val selected: Set<String> = emptySet(),
    val clusters: List<MediaCluster> = emptyList(),
    val counts: Map<DedupFilter, Int> = emptyMap(),
    val busy: Boolean = false,
) {
    private val all: List<MediaCluster> get() = (engine as? DedupState.Ready)?.result?.clusters.orEmpty()
    /** Selection inside the groups the current filter shows: the only files the main button moves. */
    private val shownSelection: List<com.storagepulse.cleaner.data.dedup.MediaItem> by lazy {
        clusters.flatMap { it.items }.filter { it.path in selected }.distinctBy { it.path }
    }
    val selectedCount: Int get() = shownSelection.size
    val selectedPaths: List<String> get() = shownSelection.map { it.path }
    val selectedBytes: Long get() = shownSelection.sumOf { it.sizeBytes }
    val flaggedFiles: Int get() = all.sumOf { it.suggested.size }
    val flaggedClusters: Int get() = all.count { it.suggested.isNotEmpty() }
}

@HiltViewModel
class AiCleanViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: AiDeduplicatorEngine,
    private val safeTrash: SafeTrashRepository,
    private val scanner: StorageScannerRepository,
    private val ads: AdMobManager,
) : ViewModel() {

    /** Free users unlock bulk clean-up (more than [BULK_AD_THRESHOLD] files) with one rewarded video. */
    val adsEnabled: StateFlow<Boolean> = ads.adsEnabled

    /**
     * "Move to Safe Trash" for the selection. Above [BULK_AD_THRESHOLD] files a free user first watches
     * a rewarded video; Pro, offline or no-fill never block. Closing the ad early cancels the move.
     */
    fun trashSelectedGated(activity: android.app.Activity) {
        if (busy.value) return
        // Never ask for an ad when the move cannot happen.
        if (!StorageAccess.hasAllFilesAccess(context)) {
            _message.value = CleanMessage.NeedsFullAccess
            return
        }
        if (uiState.value.selectedCount <= BULK_AD_THRESHOLD || !ads.adsEnabled.value) {
            trashSelected()
            return
        }
        busy.value = true
        viewModelScope.launch {
            val result = try { ads.showRewarded(activity) } finally { busy.value = false }
            when (result) {
                com.storagepulse.cleaner.ads.AdGateResult.DISMISSED -> _message.value = CleanMessage.AdNotFinished
                else -> trashSelected()
            }
        }
    }

    private val filter = MutableStateFlow(DedupFilter.ALL)
    private val smartKeeper = MutableStateFlow(true)
    private val selected = MutableStateFlow<Set<String>>(emptySet())
    private val busy = MutableStateFlow(false)
    private val _message = MutableStateFlow<CleanMessage?>(null)
    val message: StateFlow<CleanMessage?> = _message

    /** Analysis run whose suggestions were last applied (so removals don't re-seed). */
    private var seededFor: Any? = null

    val uiState: StateFlow<AiCleanUiState> = combine(engine.state, filter, smartKeeper, selected, busy) { st, f, keeper, sel, b ->
        val all = (st as? DedupState.Ready)?.result?.clusters.orEmpty()
        AiCleanUiState(
            engine = st,
            filter = f,
            smartKeeper = keeper,
            selected = sel,
            clusters = all.filter { it.matches(f) },
            counts = DedupFilter.entries.associateWith { fl -> all.filter { it.matches(fl) }.sumOf { it.items.size } },
            busy = b,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AiCleanUiState())

    init {
        engine.analyze()
        ads.preloadRewarded()
        viewModelScope.launch {
            engine.state.collect { st ->
                if (st !is DedupState.Ready) return@collect
                val live = st.result.clusters.flatMap { c -> c.items.map { it.path } }.toSet()
                // A new analysis (not just a removal) re-applies Smart Keeper suggestions.
                val runKey = st.result.durationMs to st.result.analyzedImages
                if (seededFor != runKey) {
                    seededFor = runKey
                    selected.value = if (smartKeeper.value) st.result.clusters.flatMap { it.suggested }.toSet() else emptySet()
                } else {
                    selected.value = selected.value intersect live
                }
            }
        }
    }

    fun setFilter(f: DedupFilter) { filter.value = f }

    fun setSmartKeeper(on: Boolean) {
        smartKeeper.value = on
        val all = (engine.state.value as? DedupState.Ready)?.result?.clusters.orEmpty()
        selected.value = if (on) all.flatMap { it.suggested }.toSet() else emptySet()
    }

    fun toggle(path: String) {
        val current = selected.value
        if (path in current) {
            selected.value = current - path
            return
        }
        val cluster = clusterOf(path)
        if (cluster != null && cluster.needsSurvivor() && cluster.items.all { it.path == path || it.path in current }) {
            _message.value = CleanMessage.KeepOne
            return
        }
        selected.value = current + path
    }

    fun deselectCluster(cluster: MediaCluster) {
        selected.value = selected.value - cluster.items.map { it.path }.toSet()
    }

    fun selectSuggested(cluster: MediaCluster) {
        selected.value = selected.value + cluster.suggested
    }

    fun selectedIn(cluster: MediaCluster): List<String> =
        cluster.items.map { it.path }.filter { it in uiState.value.selected }

    /** Trash one file from its tile (still never the last copy of a group). */
    fun trashOne(path: String) {
        val cluster = clusterOf(path)
        if (cluster != null && cluster.needsSurvivor()) {
            val remaining = cluster.items.count { it.path != path }
            if (remaining < 1) {
                _message.value = CleanMessage.KeepOne
                return
            }
        }
        moveToTrash(listOf(path))
    }

    fun trashCluster(cluster: MediaCluster) = moveToTrash(selectedIn(cluster))

    fun trashSelected() = moveToTrash(uiState.value.selectedPaths)

    private fun moveToTrash(paths: List<String>) {
        if (paths.isEmpty() || busy.value) return
        if (!StorageAccess.hasAllFilesAccess(context)) {
            _message.value = CleanMessage.NeedsFullAccess
            return
        }
        // While a new analysis runs there are no groups to check against: move nothing.
        val all = (engine.state.value as? DedupState.Ready)?.result?.clusters ?: return
        busy.value = true
        viewModelScope.launch {
            val safe = withContext(Dispatchers.IO) { keepSurvivors(paths, all) }
            if (safe.isEmpty()) {
                _message.value = CleanMessage.KeepOne
                busy.value = false
                return@launch
            }
            val results = safeTrash.moveToSafeTrash(safe.map(::File))
            val moved = results.filterIsInstance<TrashMoveResult.Moved>()
            val movedPaths = moved.map { it.item.originalPath }.toSet()
            selected.value = selected.value - movedPaths
            _message.value = if (moved.isEmpty()) {
                CleanMessage.Failed
            } else {
                CleanMessage.Moved(moved.size, moved.sumOf { it.item.sizeBytes }, moved.map { it.item.id })
            }
            busy.value = false
        }
    }

    /**
     * Final guard, checked on disk: every exact/similar group must keep one photo that still exists.
     * Where the selection covers a whole group, one photo is taken out instead of refusing everything.
     */
    private fun keepSurvivors(paths: List<String>, clusters: List<MediaCluster>): List<String> {
        val chosen = paths.toHashSet()
        clusters.filter { c -> c.needsSurvivor() && c.items.any { it.path in chosen } }.forEach { c ->
            val present = c.items.filter { File(it.path).let { f -> f.isFile && f.length() == it.sizeBytes } }
            if (present.none { it.path !in chosen }) {
                val keep = present.firstOrNull { it.path == c.keeper?.path } ?: present.firstOrNull()
                keep?.let { chosen -= it.path }
            }
        }
        return paths.filter { it in chosen }
    }

    /** Undo the last move: restore every file, then refresh analysis + storage map. */
    fun undo(trashIds: List<Long>) {
        viewModelScope.launch {
            busy.value = true
            var restored = 0
            trashIds.forEach { id ->
                if (safeTrash.restoreFromTrash(id) is com.storagepulse.cleaner.data.trash.TrashRestoreResult.Restored) restored++
            }
            busy.value = false
            _message.value = CleanMessage.Restored(restored)
            engine.analyze(force = true)
            scanner.startScan(force = true)
        }
    }

    fun reanalyze() = engine.analyze(force = true)

    fun consumeMessage() { _message.value = null }

    private fun clusterOf(path: String): MediaCluster? =
        (engine.state.value as? DedupState.Ready)?.result?.clusters?.firstOrNull { c -> c.items.any { it.path == path } }

    private fun MediaCluster.needsSurvivor() =
        type == ClusterType.EXACT_DUPLICATES || type == ClusterType.SIMILAR_BURST

    private fun MediaCluster.matches(f: DedupFilter) = when (f) {
        DedupFilter.ALL -> true
        DedupFilter.EXACT -> type == ClusterType.EXACT_DUPLICATES
        DedupFilter.SIMILAR -> type == ClusterType.SIMILAR_BURST
        DedupFilter.BLURRY -> type == ClusterType.BLURRY
        DedupFilter.SCREENSHOTS -> type == ClusterType.OLD_SCREENSHOTS
    }

    companion object {
        /** Bulk clean-ups larger than this need one rewarded video for free users. */
        const val BULK_AD_THRESHOLD = 50
    }
}
