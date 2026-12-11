package com.metrolist.android.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

internal enum class AliceHandoffPhase {
    IDLE,
    TO_ALICE,
    ON_ALICE,
    TO_PHONE,
}

internal enum class AliceErrorKind {
    NO_MEDIA,
    UNREACHABLE,
    TIMEOUT,
    CONFLICT,
    UNKNOWN,
}

internal data class AliceHandoffState(
    val phase: AliceHandoffPhase = AliceHandoffPhase.IDLE,
    val videoId: String? = null,
    val error: AliceErrorKind? = null,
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
                    if (current.phase == AliceHandoffPhase.TO_PHONE) {
                        AliceHandoffPhase.ON_ALICE
                    } else {
                        AliceHandoffPhase.IDLE
                    },
                error = kind,
            )
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    fun isCurrent(candidateGeneration: Int): Boolean = generation.get() == candidateGeneration
}
