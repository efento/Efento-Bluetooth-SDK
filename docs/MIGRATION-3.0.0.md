# Migrating from 2.x to 3.0.0

3.0.0 cleans up the API and fixes how the library talks to the devices. The compiler finds most of the changes: renamed
and removed names, and new parameter types. What it cannot find are calls that compile unchanged but behave differently:

- the key change and `connect()` in [section 2](#2-connections)
- the errors in [section 3](#3-errors)
- the configuration writes in [section 7](#7-configuration-writes-that-do-something-different)
- the values in [section 8](#8-values-that-changed)

This guide starts from 2.6.0. If you use an older version, read [Coming from 2.4.0 or 2.5.0](#coming-from-240-or-250)
too.

## 1. Setup

The library is built with Kotlin 2.4.21 and kotlinx-coroutines 1.11.0. Use Kotlin 2.4 or newer in your project.

There is no `init` call anymore: the library sets itself up when it is first used (on Android through
`androidx.startup`). Remove the call and set the log listener instead:

```kotlin
// 2.x
EfentoBluetooth.init(application, AndroidLogger())

// 3.0.0
EfentoBluetooth.logListener = AndroidLogger()
```

`ApplicationContext` and `IosNoOpApplicationContext` are gone with it.

`BluetoothLogListener` has one `log` method instead of two. The error comes as `throwable: Throwable?`, `null` when
there is none, so merge your two overrides into one:

```kotlin
// 2.x
override fun log(level: Level, tag: String, message: String) { ... }
override fun log(level: Level, tag: String, message: String, throwable: Throwable) { ... }

// 3.0.0
override fun log(level: Level, tag: String, message: String, throwable: Throwable?) { ... }
```

It is a `fun interface`, so a lambda works too: `BluetoothLogListener { level, tag, message, throwable -> ... }`.

The Swift package and the XCFramework are no longer published: on iOS the library is used from Kotlin Multiplatform
code. Swift apps can stay on 2.4.0, the last version available through Swift Package Manager.

On Android, if your build removes `androidx.startup.InitializationProvider` from the merged manifest, restore it: the
library needs it.

On iOS, `init` no longer triggers the system's Bluetooth permission prompt. The prompt appears when you first create a
scanner or a connection.

## 2. Connections

- `null` now means "not set" for the PIN and the encryption key, instead of `-1` and `""`. `resetCode` is renamed to
  `pin` everywhere:
  ```kotlin
  // 2.x
  EfentoBluetooth.sensorConnection(id, mac, resetCode = 1234, encryptionKey = "")
  // 3.0.0
  EfentoBluetooth.sensorConnection(id, mac, pin = 1234, encryptionKey = null)
  ```
- `gatewayConnection()` and `gatewayLegacyConnection()` require the password: every gateway has one.
- `connect()` fails with `BluetoothConnectionException` when the device is not the kind the connection opens, for
  example a v6 sensor opened with `sensorConnection()`. The message names the factory to use.
- `connect()` does not check the PIN, key or password. To check them, call the new `verifyPin()`,
  `verifyEncryptionKey()` or `verifyPassword()`.
- Changing the key no longer switches the connection to it. After `enableEncryption`, `disableEncryption` or a v7
  `setConfiguration` with `changeEncryptionKeyRequest`, the connection keeps the old key, which the sensor uses until
  it reconnects. Set `encryptionKey` to the new key before you connect again. Otherwise the reconnect works, but the
  first encrypted command fails with `InvalidEncryptionKeyException`.
- A timeout or cancellation around `connect()`, such as your own `withTimeout`, now ends the call with
  `CancellationException`; the 2.x retry loop swallowed it. Code that wraps `connect()` in `runCatching` or
  `catch (e: Exception)` must rethrow `CancellationException`, or a retry loop around it never stops.
- On iOS, a second connection to a device that is already connected fails with `BluetoothConnectionException`, as on
  Android. It used to take over the first connection, whose commands then hung.
- On iOS, a scan or a connection started right after the app launch waits until the system reports the Bluetooth state.
  Delays added to work around this can go.
- `notificationFlow()` is no longer a `suspend` function; collecting the flow still suspends.
- `Event.eventCode` is renamed to `eventId` and `Event.eventData` to `payload`, the names the device specs use.
  `payload` no longer ends with the 2 bytes of the frame's CRC: drop code that cut them off.
- Commands on one connection now queue inside the library. Locks the app keeps around them can go.
  Never start a command from the progress callback of another one: it would wait for itself.
- On sensors older than 6.0, a `downloadMeasurements` call that fails or is cancelled once it has asked for the data
  now ends the connection (`DisconnectReason.Requested`). The sensor keeps sending the rest of the data, so the
  connection could not be used anyway. Connect again before the next command.

## 3. Errors

| 2.x                                    | 3.0.0                                     |
|----------------------------------------|-------------------------------------------|
| `InvalidResetCodeException`            | `InvalidPinException`                     |
| `InvalidResponseException`             | `ErrorResponseException` (see below)      |
| `InvalidCrcException`                  | `ErrorResponseException` (see below)      |
| `PlatformVersionNotSupportedException` | removed (nothing threw it)                |

- `ErrorResponseException` now means only a reply that cannot be read: too short, an unknown status, or a wrong CRC
  ("Invalid CRC"). The device statuses that 2.x also reported as `InvalidResponseException` have their own exceptions:
  Request Rejected, No Data, Invalid Configuration and Execution Failed throw `CommandFailedException`, Invalid Name
  throws `InvalidInputException`, and an Encryption Counter Error is retried once.
- A request whose CRC the device rejects (2.x `InvalidCrcException`) still throws `InvalidEncryptionKeyException` on
  an encrypted connection. On a plain connection it is now a plain `BluetoothException`: the `bluetoothMacAddress`
  given to the connection is wrong.
- `DeviceBusyException` and `DeviceBlockedException` are now subclasses of `CommandFailedException`. In a `when` or a
  chain of `catch` blocks, put them before `CommandFailedException`, or its branch takes them.
- `updateFirmware` throws `CommandFailedException` for every failure the bootloader reports, not only an invalid
  firmware signature: also a bootloader stuck in an invalid state or a flash write failure. The message names the
  cause. Code that reads any `CommandFailedException` as "invalid signature" shows the wrong error.
- `DeviceDisconnectedException` has a `reason`: `Requested`, `LinkLoss`, `BluetoothOff`, or `Unknown` with the
  platform's status code. There is no need to parse the message anymore. Its constructor takes a message and a reason,
  so code that builds one (tests, stand-in errors) must pass both.
- `DeviceDisconnectedException` now means that the call found no link, or lost it while it ran, so reconnect.
  Every call made without a link throws it, also one made before the first `connect()` or while a connect runs; its
  `reason` is then `Unknown(null)` unless an earlier link ended with a known one.
- `disconnect()` now ends the connection even when the calling coroutine is already cancelled, so it is safe in a
  `finally` block.
- `enterBootloader` (EG1 gateways, v4 to v6 sensors) and v6 `setModemControl` throw `DeviceDisconnectedException` when
  the link is already down before the write: the command was not sent. A write that fails because the device is
  restarting still counts as done. Code that ignored `DeviceDisconnectedException` from these calls as "sent anyway"
  must now treat it as "not sent".
- `setConfiguration` and `setExtendedConfiguration` report the groups the device rejected as
  `SensorConfigurationRejectedException` or `GatewayConfigurationRejectedException` (both `CommandFailedException`s)
  with the reason for each in `errors`. The other groups of the same call may already be applied: read the
  configuration back.
- Only one scan runs at a time. A second scan started while one runs fails with `BluetoothScanException`; in 2.x it was a
  generic `BluetoothException`. Stop the first scan with `cancelAndJoin()`: a plain `cancel()` returns before the scan has
  stopped.

## 4. Time

Points in time are `kotlin.time.Instant` instead of `Long` epoch seconds: every timestamp in the models, and the time
parameters of `downloadMeasurements`, `setTime`, `setCalibrationDate` and `resetBatteryStatus`.

```kotlin
// 2.x
commands.downloadMeasurements(startDate = 1_767_225_600L, endDate = null) { }
// 3.0.0
commands.downloadMeasurements(startDate = Instant.fromEpochSeconds(1_767_225_600))
```

- Calibration dates are the day as midnight UTC: format them in UTC.
- A timestamp the device has not set yet is `null` instead of `0` (1970) or `4294967295`.
- Durations stay numbers. A duration not in seconds has its unit in the name, for example `blinkTimeInMilliseconds`
  and `heartbeatSendingIntervalInMinutes` (see the renames below).

## 5. Values that can be null

- Scanned `Sensor`: `measurementPeriod`, `measurements`, `batteryStatus` and `operatingStatuses` are `null` when
  encryption hides them (see `encryptionStatus`) or the device generation does not report them.
- `Sensor.encryptionKey` is removed. To find which of your default keys a sensor uses, set the connection's
  `encryptionKey` to each in turn and call `verifyEncryptionKey()`.
- Scanned `Gateway.ipAddress` is `null` until the gateway has an address. It used to read `0.0.0.0`.
- Gateway device info fields the gateway does not report yet are `null`: modem and ethernet addresses, signal values,
  IMEI, ICCID and modem version. They used to read `""` or `0`.
- A code this library version does not know reads as `null` and is logged at WARN, instead of failing the whole read:
  protobuf enum values (v7 sensors, EG1 gateways), the group and error of `SensorConfigurationError` and
  `GatewayConfigurationError`, v7 `Rule.condition` and `RuleCalendar.type`, and v7 `SensorConfiguration.modemBands`.
  `Rule.action` is `null` for a slot without an action.
- v6 `getCalibrationData` returns `parameters = null` for a sensor model without calibration parameters. It used to
  fail with `UnsupportedCommandException`.

## 6. Types instead of special numbers

| 2.x                                                  | 3.0.0                                                     |
|------------------------------------------------------|-----------------------------------------------------------|
| LED turn-off time `-1` (always on)                   | `LedTurnOff.AlwaysOn`, `LedTurnOff.AfterTime(minutes)`    |
| `returnDelay: Int?`, `actionDelay: Int?`             | `ReturnDelay` (`NoReturnAction`, `AfterTime(seconds)`), `actionDelay: Int`; both default to no delay |
| supervision period `-1` (disabled)                   | `SupervisionPeriod.Disabled`, `Custom(timeInSeconds)`     |
| transfer limit and timer `0` (disabled)              | `TransferLimit` and `TransferLimitTimer` (`Disabled`)     |
| DNS `255.255.255.255` (from the network)             | `DnsServer.Automatic`, `DnsServer.Custom(ipAddress)`      |
| pulse timeout and debounce time `0` (disabled)       | `PulseTimeout` and `DebounceTime` (`Disabled`, `Custom`)  |
| cloud token, `tokenSource`, CoAP option types        | `CloudTokenConfiguration`, `CloudTokenCoapOption`, `PayloadSignatureCoapOption` |
| BC66/BC660 `opMode`, `plmnState` numbers             | `ModemParameters.OperationMode`, `ModemParameters.PlmnState` |
| `SelfTestData.ButtonState` class                     | enum: `PRESSED`, `NOT_PRESSED`                            |
| `Sensor.BatteryStatus`, `BatteryStatistics.BatteryStatus` | `BatteryStatus` (`LOW`, `OK`); `DISCHARGED` is `LOW` |
| `MeasurementsPacket.period` and `periodFactor`       | `measurementPeriod: MeasurementPeriod`                    |
| `SelfTestData.batteryVoltage` in volts               | `Int` in mV, like every other battery voltage             |
| v6 `cellId`, `trackingAreaCode`, BC66/BC660 `scCellId` as hex strings | `Int?`: format them as hex yourself if you show them |
| v6 `registrationRejectCause: String`                 | `Int`                                                     |

## 7. Configuration writes that do something different

These calls compile unchanged, but what they write has changed:

- v7 `setConfiguration` writes `rules` and `ruleCalendars` as the whole table: every slot the list does not hold is
  cleared, and an empty list clears them all; `null` keeps them. To change one rule, read the list, change it and
  write it back.
- `SensorConfiguration.nvmStatus` is only what the sensor reports. To clear an NVM error, set
  `clearNvmStatusRequest = true`.
- `SensorConfiguration.encryptionKey` and `networkKey` are split into read-only fingerprints
  (`encryptionKeyFingerprint`, `networkKeyFingerprint`) and write-only requests (`changeEncryptionKeyRequest`,
  `changeNetworkKeyRequest`; `""` disables). Writing back a configuration that was read no longer re-keys the sensor.
- `Apn.Custom`: a `null` or empty username or password means "none" on every device. On EG1 gateways a `null` used to
  keep the previous APN's value, on v7 sensors an empty string did, and v6 sensors (06.11 and newer) got an empty
  field.
- An empty string is rejected with `InvalidInputException` for a field the device cannot clear (for example v7
  `sensorName` and server addresses, EG1 `dataServerAddress` and `newPassword`). It used to do nothing. Leave a field
  `null` to keep its value.
- `GatewayEndpoint.path` (was `value`) is `null` for "no custom endpoint": `setCustomEndpoint` with `path = null`
  deletes the custom endpoint. `""` is rejected.
- A cellular band this library version does not know makes v6 `getCellularBands` fail and reads v7 `modemBands` as
  `null`, so writing the bands back no longer switches the unknown band off.
- v7 `changeEncryptionKeyRequest` and `changeNetworkKeyRequest` with characters outside ASCII are rejected with
  `InvalidInputException`. They used to be sent changed, so the app could no longer connect with the key it set.
- Encryption keys and passwords longer than 16 bytes in UTF-8 (16 ASCII characters) are rejected with
  `InvalidInputException` on every write, before anything is sent. Legacy `enableEncryption` and EG0 `setNewPassword`
  used to cut them to 16 bytes silently, and gateway keys counted characters instead of bytes.
  Connecting still uses only the first 16 bytes, so a device set up with a longer key or password keeps connecting.
  To give such a sensor key to a gateway, cut it to 16 bytes first.
  A key whose 16th byte falls inside a character (e.g. 15 × `a` followed by `ą`) cannot be given to a gateway any
  more; set a new key on the sensor.

## 8. Values that changed

These read differently with the same code:

- `Measurement.Type.DEW_POINT` `minimum` and `maximum` are -100.0 and 100.0 °C, the range the sensors report. They
  used to be the temperature range. Input limits derived from them change.
- `RuntimeError.SensorSleepFailed` and `SensorSleepReturned` count `channel` from 1, like every `Channel` in the API.
  It used to be the 0-based slot, one lower.
- v6 `getTimeSinceEvent` returns seconds (the KDoc said milliseconds), or `null` when the sensor does not know the
  time. `DEVICE_START` is rejected with `InvalidInputException`; `getTime` gives the time since start.
- v7 `getTime` reports the requested event in `TimeInformation.event`. It always said `DEVICE_START`.
- `SensorModel.IO_CONTROL_AS_OK_ALARM.isCalibrationSupported` is `true`: its calibration data was always read and
  written.
- `Sensor.name` on Android comes from the advertisement, as on iOS, so it no longer needs `BLUETOOTH_CONNECT`. It
  is `null` when the advertisement carries no name.

## 9. Renamed

| 2.x                                                   | 3.0.0                                              |
|-------------------------------------------------------|----------------------------------------------------|
| `resetCode`                                           | `pin`                                              |
| `startCalibration`                                    | `calibrate`                                        |
| `LEAKAGE`, `LEAKAGE_BUNDLE`, `Leakage`, `LeakageBundle` | `FLOODING`, `FLOODING_BUNDLE`, `Flooding`, `FloodingBundle` |
| `CalibrationParameters.Leakage`                       | `CalibrationParameters.Flooding`                   |
| `getCustomPLMNCode`                                   | `getCustomPlmnCode`                                |
| `setModemATLogState`, `getModemATLogState`            | `setModemAtLogState`, `getModemAtLogState`         |
| `setModemLogState`                                    | `setModemLogConfiguration`                         |
| `commands.setBluetoothTurnoff`, `commands.getBluetoothTurnoff` (legacy sensors), `bluetoothTurnoff` | `cellularCommands.setBluetoothTurnOff`, `cellularCommands.getBluetoothTurnOff`, `bluetoothTurnOff` |
| `TimeInformation.timeStamp`                           | `timestamp`                                        |
| `Event.Type` entries, e.g. `TroubleshootingModeStarted` | SCREAMING_CASE, e.g. `TROUBLESHOOTING_MODE_STARTED` |
| `CoapEndpoint.endpoint`, `GatewayEndpoint.value`      | `path`                                             |
| `ConfigurationErrors`                                 | `SensorConfigurationErrorLog`                      |
| `RuntimeError.ServerResponseError.coApCode`           | `coapCode`                                         |
| `CellularNetworkStatusLegacy.signalStrength`          | `signalStrengthLevel`                              |
| `CellularNetworkStatus.rplmn`                         | `registeredPlmn`                                   |
| `SensorConfiguration.dnsIp`; v6 `setDnsServer(dnsServerIp)` | `dnsServer`                                  |
| `laboratoryCalibrationTimestamp`                      | `laboratoryCalibrationDate`                        |
| sensor `RuntimeInfo.upTime`                           | `upTimeInSeconds`                                  |
| `GatewayDeviceInfo.RuntimeInfo.realTimeInSeconds`     | `currentTimestamp`                                 |
| `setTimeSynchronizationPeriod(period)`                | `periodInSeconds`                                  |
| `LedConfiguration.blinkTime`                          | `blinkTimeInMilliseconds`                          |
| `…LedTurnoffTime`                                     | `…LedTurnOff`                                      |
| `GatewayConfiguration.heartbeatSendingInterval`       | `heartbeatSendingIntervalInMinutes`                |
| `RuleCalendar` `timezoneOffset`, `fromTime`, `toTime` | `timezoneOffsetInMinutes`, `fromMinuteOfDay`, `toMinuteOfDay` |
| `SimNonZeroHplmnSearchPeriod.searchPeriod`            | `searchPeriodInHours`                              |
| BC66/BC660 `opMode`                                   | `operationMode`                                    |
| v6 and v7 technology and SIM card enums               | `CellularTechnology`, `SimCardStatus`              |
| `NBIOT`, `NOT_DETECTED_OR_ERROR`                      | `NB_IOT`, `ERROR_OR_NOT_DETECTED`                  |

## 10. Removed

| Removed                                                             | Use instead                                      |
|---------------------------------------------------------------------|--------------------------------------------------|
| `EfentoBluetooth.init`, `ApplicationContext`                        | nothing (see Setup)                              |
| v6 `getServerConfigurations()`                                      | `getDataServer()`, `getUpdateServer()`           |
| the `sensorId` parameter of v6 `setCalibrationData`                 | nothing: the sensor keeps the stored ID          |
| `finishCalibration`, `FinishCalibrationParameters`, `CalibrationProcedureProgress` | `calibrate`                       |
| Alphasense A4 calibration procedures                                | none: Efento sells no sensors with these probes  |
| `UnspecifiedCondition`, `Condition.Type.UNSPECIFIED`                | `DisabledCondition`                              |
| `Action.UNSPECIFIED`                                                | `Rule.action == null`                            |
| `RESERVED` and `UNKNOWN_ID_*` configuration error entries           | `null`                                           |
| `*_COMPLEMENTARY` measurement types, `*_MINOR` sensor models        | nothing: the library merges the minor channel    |
| `Measurement.Type.internalUseOnly`, `Event.Type.code`               | nothing                                          |
| `payloadSplitInfo`, `CellularNetworkStatus.commandVersion`, `UUID`, `BatteryStatistics.parseBatteryStatus` | nothing |
| the raw value of `CoapCode`, `CoapDecodeFailed.Status`, `ModemUpdateResult.UpdateResult` | the entry names           |

## 11. New in 3.0.0

- `verifyPin()`, `verifyEncryptionKey()` and `verifyPassword()` check the PIN, key or password on the device.
- `DeviceDisconnectedException.reason` says why a connection ended.
- `SensorConfigurationRejectedException` and `GatewayConfigurationRejectedException` list what the device rejected.
- `BluetoothLogListener.minLevel` sets the least serious level your listener receives.
- `GatewayCommands.triggerMeasurementsSending()` makes a gateway send its measurements now (gateway software 01.11.00 or
  newer).
- `GatewayEndpoint.Type.CONFIGURATION` is the custom endpoint for the gateway's configuration (gateway software 01.10.00
  or newer).
- `SensorConfiguration.enclosureTamperAlertEnabled` turns the enclosure tamper alert on or off (v7 sensors, software
  07.04.03 or newer).
- New measurement type `DIFFERENTIAL_PRESSURE_PRECISE`, sensor model `SDP8X0_PRECISE`, and INA23x probes `WNK8010_TT_20M`,
  `WNK8010_TT_30M` and `WNK8010_TT_50M`.
- The library ships its own R8 / ProGuard rules, so your app does not need any for it.

## Coming from 2.4.0 or 2.5.0

### Changed in 2.6.0

- `Device` has a new subclass, `SensorInHibernation`: a v7 sensor in hibernation mode. Add a branch for it to a `when`
  that lists all devices.
- `INA23xGeneric.Probe.WNK_8010` is renamed to `WNK8010_TT_1M`.
- A command that the sensor cannot run in its current state fails with `CommandFailedException` instead of
  `InvalidResponseException`.

### Changed in 2.5.0

- The ordinal of `Condition.Type.ON_SENSOR_ERROR` changed from 8 to 11. If your app stores ordinals, convert them.
- `MemoryStatistics.samplesNumber` of v6 sensors counts all physical channels, as on v7 sensors. A counter that uses two
  channels counts as two.
- `probe` and `formula` of `CalibrationParameters.INA23xGeneric` can be `null`, when the library does not know the value.
- The v7 events `NumberOfExtendedConfigurationRequests`, `ExtendedConfigurationRequestCompleted` and
  `ExtendedConfigurationRequestFailed` are renamed to `NumberOfConfigurationRequests`, `ConfigurationRequestCompleted`
  and `ConfigurationRequestFailed`. In 3.0.0 they are `NUMBER_OF_CONFIGURATION_REQUESTS` and so on.
- New measurement types, sensor models and rule conditions were added. Add branches for them to a `when` that lists all
  the values.
