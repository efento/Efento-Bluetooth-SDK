package pl.efento.mobile.bluetooth.example.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import pl.efento.mobile.bluetooth.EfentoBluetooth
import pl.efento.mobile.bluetooth.example.service.navigation.Destination
import pl.efento.mobile.bluetooth.example.service.navigation.NavigationService
import pl.efento.mobile.bluetooth.model.Sensor

internal class ListViewModel(
    private val key: Destination.List,
    private val navigationService: NavigationService,
) : ViewModel() {

    data class State(
        val error: String?,
        val devices: List<ScannedSensor>,
        val onDeviceClick: (ScannedSensor) -> Unit,
    )

    private val initialState = State(
        devices = listOf(),
        onDeviceClick = ::onDeviceClick,
        error = null
    )
    private val _state = MutableStateFlow(initialState)
    internal val state: StateFlow<State> = _state.asStateFlow()

    private var sensorFlowJob: Job? = null

    init {
        _state.update { initialState }
        sensorFlowJob = scanForDevices()
    }

    internal fun onAttached() {
        if (sensorFlowJob == null) {
            sensorFlowJob = scanForDevices()
        }
    }

    private fun scanForDevices() = viewModelScope.launch {
        EfentoBluetooth.scanner().deviceFlow()
            .catch { onScanError(it) }
            .filterIsInstance(Sensor::class) // this example shows sensors only
            .collect { sensor ->
                if (_state.value.devices.any { it.id == sensor.id }) {
                    return@collect
                }

                _state.update { state ->
                    state.copy(
                        devices = state.devices + ScannedSensor(sensor.id, sensor.bluetoothMacAddress, sensor.isLegacy)
                    )
                }
            }
    }

    private fun onDeviceClick(sensor: ScannedSensor) {
        val scanJob = sensorFlowJob ?: return
        sensorFlowJob = null

        viewModelScope.launch {
            // Only one scan can run at a time: wait until this one has stopped, so the next one can start.
            scanJob.cancelAndJoin()
            navigationService.navigate(Destination.Device(sensor.id, sensor.address, sensor.isLegacy))
        }
    }

    //---

    private fun onScanError(throwable: Throwable) {
        _state.update { state ->
            state.copy(
                error = "Error: ${throwable.message}"
            )
        }
    }
}
