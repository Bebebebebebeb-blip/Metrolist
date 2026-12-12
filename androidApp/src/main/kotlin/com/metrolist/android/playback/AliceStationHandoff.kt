package com.metrolist.android.playback

import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

enum class AliceHandoffPhase {
    IDLE,
    TO_ALICE,
    ON_ALICE,
    TO_PHONE,
}

enum class AliceErrorKind {
    NO_MEDIA,
    UNREACHABLE,
    TIMEOUT,
    CONFLICT,
    UNKNOWN,
}

data class AliceHandoffState(
    val phase: AliceHandoffPhase = AliceHandoffPhase.IDLE,
    val videoId: String? = null,
    val error: AliceErrorKind? = null,
    val title: String? = null,
    val artists: String? = null,
    val thumbnail: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Boolean = false,
    val queueIndex: Int = 0,
) {
    val isTransferring: Boolean
        get() = phase == AliceHandoffPhase.TO_ALICE || phase == AliceHandoffPhase.TO_PHONE

    val isOnAlice: Boolean
        get() = phase == AliceHandoffPhase.ON_ALICE
}

internal class AliceStationSession {
    val generation = AtomicInteger(0)

    private val _state = MutableStateFlow(AliceHandoffState())
    val state: StateFlow<AliceHandoffState> = _state.asStateFlow()

    fun setState(newState: AliceHandoffState) {
        _state.value = newState
    }

    fun setError(kind: AliceErrorKind) {
        val current = _state.value
        _state.value =
            current.copy(
                phase =
                    when (current.phase) {
                        AliceHandoffPhase.TO_PHONE, AliceHandoffPhase.ON_ALICE -> AliceHandoffPhase.ON_ALICE
                        else -> AliceHandoffPhase.IDLE
                    },
                error = kind,
            )
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    fun applyStatus(status: AliceStationStatus) {
        val current = _state.value
        if (current.phase == AliceHandoffPhase.IDLE) return
        _state.value =
            current.copy(
                videoId = status.videoId ?: current.videoId,
                title = status.title ?: current.title,
                artists = status.artists ?: current.artists,
                thumbnail = status.thumbnailUrl ?: current.thumbnail,
                positionMs = status.positionMs.coerceAtLeast(0L),
                durationMs = status.durationMs.coerceAtLeast(0L),
                isPlaying = status.state == "playing",
                isBuffering = status.state == "buffering" || status.state == "searching",
                shuffle = status.shuffle,
                repeat = status.repeat,
                queueIndex = status.index,
            )
    }

    fun isCurrent(candidateGeneration: Int): Boolean = generation.get() == candidateGeneration
}

/**
 * A SongItem for the track the station is playing. The station's own queue (radio
 * and station-side navigation) holds tracks the phone queue has never seen, so the
 * player card has to be built from the station metadata instead of the local queue.
 */
internal fun AliceHandoffState.toStationSong(): SongItem? {
    val videoId = videoId ?: return null
    val title = title ?: return null
    return SongItem(
        id = videoId,
        title = title,
        thumbnail = thumbnail,
        artists =
            artists
                .orEmpty()
                .split(',')
                .map(String::trim)
                .filter(String::isNotEmpty)
                .map { ArtistTiny(id = null, name = it) },
        album = null,
        duration = durationMs.takeIf { it > 0L }?.div(1_000L),
    )
}
