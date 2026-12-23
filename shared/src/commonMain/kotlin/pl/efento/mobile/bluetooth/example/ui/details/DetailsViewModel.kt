package pl.efento.mobile.bluetooth.example.ui.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import pl.efento.mobile.bluetooth.EfentoBluetooth
import pl.efento.mobile.bluetooth.api.Connection
import pl.efento.mobile.bluetooth.api.SensorConnection
import pl.efento.mobile.bluetooth.api.SensorLegacyConnection
import pl.efento.mobile.bluetooth.example.service.navigation.Destination
import pl.efento.mobile.bluetooth.example.service.navigation.NavigationService
import pl.efento.mobile.bluetooth.exception.DeviceDisconnectedException
import pl.efento.mobile.bluetooth.model.Channel
import pl.efento.mobile.bluetooth.model.sensor.MeasurementsPacket

internal class DetailsViewModel(
    private val key: Destination.Device,
    private val navigationService: NavigationService,
) : ViewModel() {

    data class State(
        val error: String?,
        val onBack: () -> Unit,
        val isLoading: Boolean,
        val measurements: List<Pair<String, String>>
    )

    private val initialState = State(
        onBack = ::back,
        error = null,
        isLoading = false,
        measurements = listOf())

    private val _state = MutableStateFlow<State>(initialState)
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            _state.update { initialState }
            downloadMeasurements()
        }
    }

    private fun back() {
        navigationService.back()
    }

    private fun downloadMeasurements(): Job = viewModelScope.launch {
        _state.update { state ->
            state.copy(
                error = null,
                isLoading = true,
            )
        }

        // Sensors older than software version 7 need a different connection: Sensor.isLegacy from the scan tells which.
        val connection: Connection = if (key.isLegacy) {
            EfentoBluetooth.sensorLegacyConnection(
                deviceID = key.deviceId,
                bluetoothMacAddress = key.address,
                pin = 1111, // put your PIN here (printed on the device's sticker)
                encryptionKey = null // put your encryption key here if the sensor is encrypted
            )
        } else {
            EfentoBluetooth.sensorConnection(
                deviceID = key.deviceId,
                bluetoothMacAddress = key.address,
                pin = 1111, // put your PIN here (printed on the device's sticker)
                encryptionKey = null // put your encryption key here if the sensor is encrypted
            )
        }

        try {
            connection.connect()

            val packets: Map<Channel, List<MeasurementsPacket>> = when (connection) {
                is SensorConnection       -> connection.commands.downloadMeasurements()
                is SensorLegacyConnection -> connection.commands.downloadMeasurements()
                else                      -> error("Not a sensor connection: $connection")
            }

            // This example shows the first channel only.
            val measurements = packets.values.firstOrNull().orEmpty().flatMap { packet ->
                packet.measurements.map { (timestamp, measurement) ->
                    // The value means something only when the status is VALID.
                    val text = if (measurement.isValid) measurement.value.toString() else measurement.status.toString()
                    timestamp.toString() to text
                }
            }

            _state.update { state ->
                state.copy(
                    isLoading = false,
                    measurements = measurements,
                )
            }

        } catch (ex: CancellationException) {
            throw ex // the screen was closed
        } catch (ex: DeviceDisconnectedException) {
            // The reason tells Bluetooth being turned off from a device out of range.
            _state.update { state ->
                state.copy(
                    error = "Disconnected (${ex.reason}): ${ex.message}",
                )
            }
        } catch (ex: Exception) {
            _state.update { state ->
                state.copy(
                    error = ex.toString(),
                )
            }
        } finally {
            // Ends the connection also when this coroutine is already cancelled.
            connection.disconnect()
        }
    }
}
