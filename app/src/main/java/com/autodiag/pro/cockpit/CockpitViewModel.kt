package com.autodiag.pro.cockpit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

enum class DriveMode { Check, Telemetry, Tech }
data class DtcAlert(val code: String, val title: String, val detail: String, val critical: Boolean)
data class CockpitUiState(
    val demoMode: Boolean = true, val riskMode: Boolean = false, val connected: Boolean = false,
    val protocol: String = "DEMO / ISO 15765-4", val mode: DriveMode = DriveMode.Check,
    val selectedSystem: String? = null, val sample: TelemetrySample = TelemetrySample(850, 0, 86, 14.1, 8, 1.2, 48),
    val alerts: List<DtcAlert> = emptyList()
)

class CockpitViewModel : ViewModel() {
    private val stream = MockObdStream()
    private val _state = MutableStateFlow(CockpitUiState())
    val state: StateFlow<CockpitUiState> = _state.asStateFlow()

    private var demoJob: Job? = null
    init { startDemo() }

    fun toggleRisk() {
        val next = !_state.value.riskMode
        _state.value = _state.value.copy(riskMode = next)
        startDemo()
    }
    fun setMode(mode: DriveMode) { _state.value = _state.value.copy(mode = mode) }
    fun selectSystem(system: String?) { _state.value = _state.value.copy(selectedSystem = system) }
    fun connectDemo() { _state.value = _state.value.copy(connected = !_state.value.connected) }

    private fun startDemo() {
        demoJob?.cancel()
        demoJob = viewModelScope.launch {
            stream.samples(_state.value.riskMode).collect { sample ->
                val risk = _state.value.riskMode
                _state.value = _state.value.copy(
                    sample = sample,
                    alerts = if (risk) listOf(
                        DtcAlert("P0300", "تقطّع/اختلال احتراق عشوائي", "افحص الإشعال والوقود وتسرب الهواء.", true),
                        DtcAlert("P0171", "خليط الوقود فقير", "تحقق من MAF وتسربات السحب وضغط الوقود.", false)
                    ) else emptyList()
                )
            }
        }
    }
}