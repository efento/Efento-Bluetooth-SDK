package pl.efento.mobile.bluetooth.example.ui.list

import pl.efento.mobile.bluetooth.model.BluetoothMacAddress
import pl.efento.mobile.bluetooth.model.DeviceID

/**
 * What the details screen needs from a scan result: the connection factory is chosen by [isLegacy].
 */
data class ScannedSensor(
    val id: DeviceID,
    val address: BluetoothMacAddress,
    val isLegacy: Boolean,
)
