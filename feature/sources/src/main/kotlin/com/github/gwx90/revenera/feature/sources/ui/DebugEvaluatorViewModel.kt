package com.github.gwx90.revenera.feature.sources.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.JsValues
import com.github.gwx90.revenera.feature.sources.domain.formatDebugResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DebugEvaluatorUiState(
    val script: String = "",
    val result: String? = null,
    val error: String? = null,
    val running: Boolean = false,
    val elapsedMs: Long? = null,
)

@HiltViewModel
class DebugEvaluatorViewModel @Inject constructor(
    private val manager: ComicSourceManager,
) : ViewModel() {
    private val _state = MutableStateFlow(DebugEvaluatorUiState())
    val state: StateFlow<DebugEvaluatorUiState> = _state.asStateFlow()

    fun updateScript(script: String) = _state.update { it.copy(script = script) }

    /** Evaluates the script in the shared QuickJS runtime and keeps the formatted value. */
    fun run() {
        if (_state.value.running) return
        _state.update { it.copy(running = true, result = null, error = null, elapsedMs = null) }
        viewModelScope.launch {
            val started = System.nanoTime()
            var value: Any? = null
            try {
                manager.initialize()
                value = manager.evaluateDebugJs(_state.value.script)
                _state.update { it.copy(result = formatDebugResult(value)) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(error = error.message ?: error.toString()) }
            } finally {
                withContext(NonCancellable) { JsValues.releaseAll(value) }
                _state.update {
                    it.copy(running = false, elapsedMs = (System.nanoTime() - started) / 1_000_000)
                }
            }
        }
    }
}
