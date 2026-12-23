# Efento Bluetooth Library
![Android Badge](https://img.shields.io/badge/platform-Android-green) ![iOS Badge](https://img.shields.io/badge/platform-iOS-blue) [![Kotlin](https://img.shields.io/badge/kotlin-2.4.21-indigo)](https://kotlinlang.org) [![kotlinx-coroutines](https://img.shields.io/badge/kotlinx--coroutines-1.11.0-indigo)](https://github.com/Kotlin/kotlinx.coroutines)

Efento Bluetooth library allows scanning for and connecting to Efento Bluetooth Low Energy (BLE) devices: sensors that take measurements and gateways that forward them.

It is a Kotlin Multiplatform library for Android and iOS, and it uses [Kotlin coroutines](https://kotlinlang.org/docs/coroutines-guide.html).

**Upgrading from 2.x?** See the [3.0.0 migration guide](docs/MIGRATION-3.0.0.md).

## Setup

Requirements: Android 6.0 (API 23) or newer, iOS / iPadOS 15.0 or newer. The library is built with Kotlin 2.4, so use Kotlin 2.4 or newer.

Add the Efento Maven repository to your project

```kotlin
dependencyResolutionManagement {
    repositories {
        maven("https://maven.efento.io/releases")
    }
}
```

Include the library dependency

```kotlin
commonMain.dependencies {
    implementation("pl.efento.mobile:bluetooth:3.0.0")
}
```

On iOS the library is used from Kotlin Multiplatform code. Version 3.0.0 has no Swift package: the last version available through Swift Package Manager is 2.4.0.

### Android permissions

The library's manifest declares the Bluetooth permissions, and they merge into your app. Your app has to ask the user for them at runtime, before the first scan or connection:

- Android 12 and newer: `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT`
- Android 11 and older: `ACCESS_FINE_LOCATION`. Location must also be turned on in the phone's settings.

Two attributes from the library's manifest merge into your app as well:

- `BLUETOOTH_SCAN` has `usesPermissionFlags="neverForLocation"`. If your app derives location from scan results, remove it:
  ```xml
  <uses-permission
      android:name="android.permission.BLUETOOTH_SCAN"
      tools:remove="android:usesPermissionFlags" />
  ```
- `ACCESS_FINE_LOCATION` has `maxSdkVersion="30"`. If your app uses location on Android 12 or newer, remove the limit:
  ```xml
  <uses-permission
      android:name="android.permission.ACCESS_FINE_LOCATION"
      tools:remove="android:maxSdkVersion" />
  ```

### iOS permissions

Add `NSBluetoothAlwaysUsageDescription` to your `Info.plist`. The system asks the user when the library is first used.

## Quick start

There is no initialization call: the library sets itself up when it is first used.

Find a sensor, connect to it and run a command:

```kotlin
val scanner = EfentoBluetooth.scanner()
val sensor = scanner.deviceFlow().filterIsInstance<Sensor>().first { !it.isLegacy }

val connection = EfentoBluetooth.sensorConnection(sensor.id, sensor.bluetoothMacAddress)
try {
    connection.connect()
    val version = connection.commands.getSoftwareVersion()
} finally {
    connection.disconnect()
}
```

## Scanning for devices

Create a scanner and collect its `deviceFlow()`. The scan runs as long as the [flow](https://kotlinlang.org/docs/flow.html#flows) is collected.

```kotlin
val scanJob = scope.launch {
    EfentoBluetooth.scanner().deviceFlow()
        .catch { exception ->
            // handle exception here
        }
        .collect { device ->
            when (device) {
                is Sensor              -> println("${device.name}: ${device.measurements}")
                is Gateway             -> println("${device.name}: ${device.connectivity}")
                is SensorInHibernation -> println("${device.name} hibernates")
                is DeviceInBootloader  -> println("${device.name} waits for a firmware update")
            }
        }
}

// stop the scan
scanJob.cancelAndJoin()
```

- **A scan already gives you the current measurements.** You need a connection only to read stored measurements or diagnostics, or to change settings.
- **Check a measurement before you use its value.** The value means something only when `Measurement.isValid` is `true`; otherwise `Measurement.status` says what is wrong.
- **Only one scan can run at a time.** A second one fails with `BluetoothScanException`. Stop the first with `cancelAndJoin()`, as a plain `cancel()` returns before the scan has stopped.
- **Encrypted sensors need a key.** Pass it in the `encryptionKeys` or `defaultEncryptionKeys` parameter of `scanner()`. Without a valid key, the encrypted fields, such as `measurements`, are `null`, and `Sensor.encryptionStatus` says why.
- **On iOS, sensors with software older than 6.0** are found only if you pass their MAC addresses in the `legacyDevices` parameter of `scanner()`.

## Connecting to a device

Each kind of device has its own connection. Choose it by the scan result:

| Scan result                                  | Connection                 |
|----------------------------------------------|----------------------------|
| `Sensor`, `isLegacy = false`                 | `sensorConnection()`       |
| `Sensor`, `isLegacy = true` (software older than 7.0) | `sensorLegacyConnection()` |
| `Gateway`, `isLegacy = false`                | `gatewayConnection()`      |
| `Gateway`, `isLegacy = true`                 | `gatewayLegacyConnection()` |
| `SensorInHibernation`, mode `FORCED`         | `hibernationConnection()`  |
| `DeviceInBootloader`                         | `bootloaderConnection()`   |

```kotlin
val connection = EfentoBluetooth.sensorConnection(
    deviceID = sensor.id,
    bluetoothMacAddress = sensor.bluetoothMacAddress,
    pin = 1111,          // printed on the sticker on the device
    encryptionKey = null // the key of an encrypted sensor
)

try {
    connection.connect()

    val measurements = connection.commands.downloadMeasurements { progress ->
        // show progress here
    }
} catch (exception: BluetoothException) {
    // handle exception here
} finally {
    connection.disconnect()
}
```

- **`connect()` does not check the PIN, key or password.** Call `verifyPin()`, `verifyEncryptionKey()` or, for a gateway, `verifyPassword()` to check them. Repeated wrong PINs block the sensor for some time.
- **Only one connection to a device can be active at a time.** You can connect to several devices at once.
- **Commands on one connection run one at a time.** Calls made at the same time wait in a queue, so never start a command from the progress callback of another one.
- **Commands have no time limit.** They wait until the device replies or the connection drops. Wrap them in `withTimeout` if you need a limit.

## Errors

Everything the library throws extends `BluetoothException`. These are the ones an app usually handles:

| Exception | Meaning |
|-----------|---------|
| `MissingRequiredPermissionsException`, `BluetoothDisabledException` | Ask the user for the permissions or to turn Bluetooth on |
| `LocationDisabledException` | Scanning on Android 11 and older needs location turned on |
| `DeviceDisconnectedException` | There is no connection, or it was lost: connect again |
| `InvalidPinException`, `InvalidEncryptionKeyException`, `InvalidGatewayPasswordException` | The PIN, key or password is wrong |
| `InvalidInputException` | A value you passed is not valid. It is also the parent of the three above |
| `DeviceBusyException`, `DeviceBlockedException` | Try again later. Both extend `CommandFailedException` |
| `CommandFailedException` | The device refused the command or failed to carry it out |
| `UnsupportedCommandException` | The device does not support the command, for example because its software is too old |

`DeviceDisconnectedException.reason` says why the connection ended:

```kotlin
when (val reason = exception.reason) {
    DisconnectReason.Requested    -> println("Your app ended the connection")
    DisconnectReason.LinkLoss     -> println("The device is out of range or turned off")
    DisconnectReason.BluetoothOff -> println("Bluetooth was turned off")
    is DisconnectReason.Unknown   -> println("Platform status: ${reason.status}")
}
```

If you catch `Exception` or use `runCatching` around the library's calls, rethrow `CancellationException`, or your coroutine cannot be cancelled.

## Logging

Set a log listener before the first use of the library. `AndroidLogger` and `NSLogger` (iOS) print to the platform log:

```kotlin
EfentoBluetooth.logListener = AndroidLogger()
```

To send the messages to your own logging, implement `BluetoothLogListener`:

```kotlin
EfentoBluetooth.logListener = BluetoothLogListener { level, tag, message, throwable ->
    println("$level $tag: $message ${throwable ?: ""}")
}
```

## Example app

This repository contains an example app for Android and iOS (`shared`, `androidApp`, `iosApp`). It asks for permissions, scans for sensors and downloads the measurements of the one you select. Before you run it, put the PIN of your sensor, and its encryption key if it has one, in [DetailsViewModel](shared/src/commonMain/kotlin/pl/efento/mobile/bluetooth/example/ui/details/DetailsViewModel.kt).

## Documentation

- [API reference](https://efento.github.io/Efento-Bluetooth-SDK/)
- [Migration guide from 2.x to 3.0.0](docs/MIGRATION-3.0.0.md)
