package com.billiard.assist.data

import com.billiard.assist.engine.Ball
import com.billiard.assist.engine.ShotSolution
import com.billiard.assist.engine.TableBounds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Общее состояние между сервисом захвата экрана (OpenCV) и сервисом оверлея.
 */
data class FrameAnalysis(
    val tableBounds: TableBounds? = null,
    val cueBall: Ball? = null,
    val targetBalls: List<Ball> = emptyList(),
    val bestShot: ShotSolution? = null,
    val fps: Int = 0,
    val statusText: String = "Ожидание захвата..."
)

object AnalysisState {
    private val _state = MutableStateFlow(FrameAnalysis())
    val state: StateFlow<FrameAnalysis> = _state.asStateFlow()

    fun update(newState: FrameAnalysis) {
        _state.value = newState
    }

    fun reset() {
        _state.value = FrameAnalysis()
    }
}
