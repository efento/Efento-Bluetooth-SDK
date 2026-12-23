package pl.efento.mobile.bluetooth.example

import pl.efento.mobile.bluetooth.EfentoBluetooth
import pl.efento.mobile.bluetooth.log.AndroidLogger

internal actual fun initEfentoBluetooth() {
    // Optional: prints the library's log messages to the platform log.
    EfentoBluetooth.logListener = AndroidLogger()
}
